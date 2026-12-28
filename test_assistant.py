import sqlite3

from test_accounts import (
    AUTH,
    ENTRIES,
    GRANT,
    GRANTS,
    USER,
    account,  # noqa: F401
    client,
    post,
)
from test_books import ledgers  # noqa: F401
from test_money import entry

MCP = "/api/agent/v1/mcp"


def call(bot, method, **params):
    return post(
        bot, MCP, {"jsonrpc": "2.0", "id": 42, "method": method, "params": params}
    )


def tool(bot, name, **args):
    return call(bot, "tools/call", name=name, arguments=args)


def test_mcp_grants(ledgers):  # noqa: F811
    owner, a, b, other = ledgers
    book = int(a.headers["X-Money-Book"])
    payload = {**GRANT, "book_id": book}
    assert other.post(GRANTS, json=payload).status_code == 404
    key = post(owner, GRANTS, payload)
    bot = client(owner.app, key["token"])
    for x in [owner, b, other]:
        post(x, ENTRIES, entry)
    sale = post(a, ENTRIES, {**entry, "kind": "income", "cents": 3000})
    post(a, ENTRIES, {**entry, "kind": "sales_return", "cents": 300})
    assert owner.post(MCP, json={}).status_code == 401
    assert bot.get(MCP).status_code == 405
    assert (
        bot.post(MCP, headers={"Origin": "https://other.example"}, json={}).status_code
        == 401
    )
    init = call(bot, "initialize", protocolVersion="2025-06-18")
    assert init["result"]["protocolVersion"] == "2025-06-18"
    assert (
        bot.post(
            MCP, json={"jsonrpc": "2.0", "method": "notifications/initialized"}
        ).status_code
        == 202
    )
    tools = call(bot, "tools/list")["result"]["tools"]
    assert {t["name"] for t in tools} == {
        "get_scope",
        "month_summary",
        "year_summary",
        "list_entries",
        "get_entry",
        "list_categories",
        "list_receivables",
    }
    assert "error" in tool(
        bot, "update_entry", id=sale["id"], version=1, cents=19, commit=True
    )
    cross_book = tool(bot, "list_entries", book_id=0)
    assert "error" in cross_book or cross_book["result"]["isError"]
    assert "error" in tool(bot, "list_entries", limit=101)
    result = tool(bot, "month_summary")["result"]["structuredContent"]
    assert result["count"] == 2 and result["cents"]["income"] == 2700
    assert (
        tool(bot, "list_entries", limit=1)["result"]["structuredContent"]["next_after"]
        == sale["id"]
    )
    assert (
        bot.post(MCP, headers={"X-Money-Book": str(book)}, json={}).status_code == 403
    )
    owner.delete(GRANTS + "/" + str(key["id"]))
    assert bot.post(MCP, json={}).status_code == 401


def test_mcp_edit(ledgers):  # noqa: F811
    owner, a, b, _ = ledgers
    row = post(a, ENTRIES, entry)
    other = post(b, ENTRIES, entry)
    key = post(
        owner,
        GRANTS,
        {**GRANT, "book_id": int(a.headers["X-Money-Book"]), "can_edit": True},
    )
    bot = client(owner.app, key["token"])
    args = {"id": row["id"], "version": 1, "merchant": "合成", "cents": 145}
    assert not tool(bot, "update_entry", **args)["result"]["structuredContent"][
        "committed"
    ]
    for x in (
        {"time": "2027-01-01T00:00"},
        {"note": "不能改"},
        {"cents": 0},
        {"id": other["id"]},
    ):
        res = tool(bot, "update_entry", **{**args, **x}, commit=True)
        assert "error" in res or res["result"]["isError"]
    ok = tool(bot, "update_entry", **args, commit=True)["result"]["structuredContent"]
    assert ok["committed"] and ok["version"] == 2
    assert tool(bot, "update_entry", **args, commit=True)["result"]["isError"]
    assert (
        a.get(ENTRIES).json()[0]["cents"] == 145
        and b.get(ENTRIES).json()[0]["cents"] == entry["cents"]
    )
    assert tool(
        bot,
        "categorize_entries",
        changes=[{"id": row["id"], "version": 2, "category": "工作"}],
        commit=True,
    )["result"]["structuredContent"]["committed"]


def test_preview(ledgers):  # noqa: F811
    owner, a, b, _ = ledgers
    url = "/api/assistant"
    for ocr in [
        "交易关闭 ￥55",
        "付款失败",
        "实付 30.00 实付 45.00",
        "余额 ¥987.00",
        "支付成功 ¥25 ¥25",
    ]:
        assert post(a, url, {"text": "截图识别", "ocr": ocr})["drafts"] == []
    snap = "微信支付\n支付成功\n商家：合成咖啡\n实付金额 ¥19.90\n余额 ¥100.00\n2026年3月2日 13:50"
    draft = post(a, url, {"text": "看一下", "ocr": snap})["drafts"][0]
    assert (
        draft["date"] == "2026-03-02 13:50"
        and draft["amount"] == "19.90"
        and draft["merchant"] == "合成咖啡"
    )
    assert post(a, url, {"text": "昨天午饭 28 元"})["drafts"][0]["category"] == "餐饮"
    assert not a.get(ENTRIES).json()
    post(a, ENTRIES, {**entry, "cents": 1234})
    for c, amount in [(a, "12.34"), (b, "0.00"), (owner, "0.00")]:
        assert "支出 " + amount in post(c, url, {"text": "2026年花了多少"})["text"]


def test_account_recovery_drops_links(account, tmp_path):  # noqa: F811
    app, _, info = account
    with sqlite3.connect(tmp_path / "money.sqlite") as db:
        db.execute("INSERT INTO origo_links VALUES(1, ?, 0)", ("old-link",))
    post(
        client(app),
        AUTH + "recover",
        {
            "username": USER["username"],
            "password": "new local synthetic secret",
            "recovery_code": info["recovery_code"],
        },
    )
    with sqlite3.connect(tmp_path / "money.sqlite") as db:
        assert db.execute("SELECT count(*) FROM origo_links").fetchone()[0] == 0


def test_no_hosted_endpoints_on_self_host(tmp_path, monkeypatch):
    from server import create_app
    from test_accounts import old

    for flag in ("MONEY_ORIGO_PRIMARY", "MONEY_ORIGO_ENABLED", "MONEY_ORIGO_OPEN"):
        monkeypatch.setenv(flag, "1")
    app = create_app(tmp_path)
    user = old(app, tmp_path)
    assert user.get(AUTH + "mode").json() == {"origo": False, "open_signup": False}
    for path in (
        "/api/origo/assistant",
        "/api/assistant/origo",
        "/api/account/origo",
        AUTH + "origo",
        AUTH + "email",
    ):
        assert path not in app.openapi()["paths"]
        assert not user.post(path, json={"text": "测试"}).is_success


def test_cash_timing(ledgers):  # noqa: F811
    owner, a, _, _ = ledgers
    message = "今天买 iPhone 14 花了 3800 元。旧的 iPhone 12 在闲鱼卖了 1500 元，买家还没收到货，我也还没到账。"
    api = "/api/assistant"
    result = post(owner, api, {"text": message})
    purchase, due = result["drafts"]
    assert (purchase["amount"], purchase["merchant"], purchase["kind"]) == (
        "3800.00",
        "iPhone 14",
        "expense",
    )
    assert (due["amount"], due["merchant"], due["kind"]) == (
        "1500.00",
        "闲鱼 · iPhone 12",
        "receivable",
    )
    assert "2300.00" in result["text"]
    assert not owner.get(ENTRIES).json()
    assert (
        post(owner, api, {"text": "买手机花了 5200，旧机卖了 3100 还没到账"})["drafts"][
            1
        ]["kind"]
        == "receivable"
    )
    assert not post(owner, api, {"text": "我打算买手机 5000 元"})["drafts"]
    assert not post(owner, api, {"text": "卖 iPhone 12 还没到账"})["drafts"]
    f = {"role": "user", "text": "闲鱼卖了旧机 1500 元"}
    assert (
        post(owner, api, {"text": "还没到账", "history": [f]})["drafts"][0]["kind"]
        == "receivable"
    )
    assert (
        post(
            owner,
            api,
            {"text": "到账了", "history": [{"role": "user", "text": message}]},
        )["drafts"][0]["kind"]
        == "income"
    )
    post(owner, ENTRIES, {**entry, "cents": 380000})
    unpaid = {**entry, "kind": "transfer", "cents": 150000, "note": "【待收款】闲鱼"}
    row = post(owner, ENTRIES, unpaid)
    summary = "/api/summary?year=2026"
    t = owner.get(summary).json()["total"]
    assert (t["net"], t["income"], t["receivable"], t["transfer"]) == (
        380000,
        0,
        150000,
        0,
    )
    assert a.get(summary).json()["total"]["receivable"] == 0
    bot = client(owner.app, post(owner, GRANTS, {**GRANT, "can_edit": True})["token"])
    assert (
        tool(bot, "month_summary")["result"]["structuredContent"]["cents"]["receivable"]
        == 150000
    )
    assert tool(
        bot, "update_entry", id=row["id"], version=1, kind="income", commit=True
    )["result"]["isError"]
    received = {
        **unpaid,
        "kind": "income",
        "version": 1,
        "note": "已收款",
        "time": "2027-01-02T11:00",
    }
    assert owner.put(ENTRIES + "/" + str(row["id"]), json=received).is_success
    assert owner.put(ENTRIES + "/" + str(row["id"]), json=received).status_code == 409
    assert owner.get(summary).json()["total"]["receivable"] == 0
    assert owner.get("/api/summary?year=2027").json()["total"]["income"] == 150000


def test_mcp_full_tools_and_permissions(ledgers):  # noqa: F811
    owner, a, _, _ = ledgers
    company_id = int(a.headers["X-Money-Book"])
    # Create-only grant exposes 9 tools (7 read + create_entry + create_entries)
    c_key = post(owner, GRANTS, {**GRANT, "can_create": True})
    c_bot = client(owner.app, c_key["token"])
    assert len(call(c_bot, "tools/list")["result"]["tools"]) == 9
    assert "error" in tool(c_bot, "delete_entry", id=1, version=1, commit=True)

    # Full grant with all_books + all time exposes all 13 tools
    f_key = post(
        owner,
        GRANTS,
        {
            **GRANT,
            "name": "全功能MCP",
            "all_books": True,
            "month": "all",
            "hours": 8760,
            "can_create": True,
            "can_categorize": True,
            "can_edit": True,
            "can_delete": True,
            "can_read_notes": True,
        },
    )
    bot = client(owner.app, f_key["token"])
    tool_names = {t["name"] for t in call(bot, "tools/list")["result"]["tools"]}
    assert tool_names == {
        "get_scope",
        "month_summary",
        "year_summary",
        "list_entries",
        "get_entry",
        "list_categories",
        "list_receivables",
        "create_entry",
        "create_entries",
        "categorize_entries",
        "update_entry",
        "settle_receivable",
        "delete_entry",
    }

    # Scope (including null arguments compatibility) & create_entry (preview -> commit -> duplicate -> confirm)
    null_arg_scope = post(
        bot,
        MCP,
        {
            "jsonrpc": "2.0",
            "id": 99,
            "method": "tools/call",
            "params": {"name": "get_scope", "arguments": None},
        },
    )
    assert null_arg_scope["result"]["structuredContent"]["all_books"] is True
    sc = tool(bot, "get_scope")["result"]["structuredContent"]
    assert sc["all_books"] is True and any(b["id"] == company_id for b in sc["books"])
    args = {
        "time": "2026-12-28T18:08",
        "kind": "expense",
        "cents": 3240,
        "merchant": "永和大王",
        "category": "餐饮",
        "note": "支付宝 · 闪购",
    }
    prev = tool(bot, "create_entry", **args)["result"]["structuredContent"]
    assert prev["committed"] is False
    created = tool(bot, "create_entry", **args, commit=True)["result"]["structuredContent"]
    assert created["committed"] is True and created["entry"]["cents"] == 3240
    eid = created["entry"]["id"]

    # Duplicate error via MCP returns isError + confirmation in structuredContent
    dup = tool(bot, "create_entry", **args, commit=True)["result"]
    assert dup["isError"] is True and dup["structuredContent"]["confirmation"]
    dup_ok = tool(
        bot,
        "create_entry",
        **args,
        confirmed_duplicate=dup["structuredContent"]["confirmation"],
        commit=True,
    )["result"]["structuredContent"]
    assert dup_ok["committed"] is True and dup_ok["entry"]["id"] != eid

    # Batch create in company book with receivable + settle_receivable + summaries
    batch = tool(
        bot,
        "create_entries",
        book_id=company_id,
        entries=[
            {"time": "2026-12-28T12:00", "kind": "income", "cents": 10000, "merchant": "客户A", "category": "服务"},
            {"time": "2026-12-28T12:05", "kind": "receivable", "cents": 5000, "merchant": "客户B", "category": "尾款", "note": "待结"},
        ],
        commit=True,
    )["result"]["structuredContent"]
    assert batch["committed"] is True and len(batch["entries"]) == 2
    rec_id = batch["entries"][1]["id"]
    recs = tool(bot, "list_receivables", book_id=company_id)["result"]["structuredContent"]
    assert recs["total_cents"] == 5000
    settled = tool(
        bot,
        "settle_receivable",
        book_id=company_id,
        id=rec_id,
        version=1,
        time="2027-01-03T10:00",
        commit=True,
    )["result"]["structuredContent"]
    assert settled["committed"] is True and settled["after"]["kind"] == "income"
    ys = tool(bot, "year_summary", book_id=company_id, year=2027)["result"]["structuredContent"]
    assert ys["total"]["income"] == 5000

    # get_entry + update_entry (with note) + list_categories + delete_entry
    fetched = tool(bot, "get_entry", id=eid)["result"]["structuredContent"]
    assert fetched["entry"]["note"] == "支付宝 · 闪购"
    upd = tool(bot, "update_entry", id=eid, version=1, note="已报销", commit=True)["result"]["structuredContent"]
    assert upd["committed"] is True and upd["after"]["note"] == "已报销"
    cats = tool(bot, "list_categories")["result"]["structuredContent"]["categories"]
    assert any(c["name"] == "餐饮" for c in cats)
    deleted = tool(bot, "delete_entry", id=eid, version=2, commit=True)["result"]["structuredContent"]
    assert deleted["committed"] is True
    assert tool(bot, "get_entry", id=eid)["result"]["isError"] is True


def test_mcp_oauth_flow_and_security(ledgers):  # noqa: F811
    import base64
    import hashlib
    from urllib.parse import parse_qs, urlsplit

    owner, _, _, _ = ledgers
    anon = client(owner.app)

    # 1. 401 includes RFC 9728 WWW-Authenticate discovery header
    unauth = anon.post(MCP, json={"jsonrpc": "2.0", "id": 1, "method": "initialize"})
    assert unauth.status_code == 401
    www = unauth.headers.get("www-authenticate", "")
    assert 'resource_metadata="http://testserver/.well-known/oauth-protected-resource"' in www

    # 2. Well-known metadata endpoints
    prm = anon.get("/.well-known/oauth-protected-resource").json()
    assert prm["resource"] == "http://testserver/api/agent/v1/mcp"
    assert prm["authorization_servers"] == ["http://testserver"]
    assert anon.get("/.well-known/oauth-protected-resource/api/agent/v1/mcp").json() == prm
    asm = anon.get("/.well-known/oauth-authorization-server").json()
    assert asm["authorization_endpoint"] == "http://testserver/oauth/authorize"
    assert asm["token_endpoint"] == "http://testserver/oauth/token"
    assert asm["registration_endpoint"] == "http://testserver/oauth/register"
    assert "S256" in asm["code_challenge_methods_supported"]

    # 3. Dynamic client registration validation
    for bad_uri in (
        "http://evil.example/cb",
        "javascript:alert(1)",
        "https://good.example/cb#frag",
        "file:///etc/passwd",
    ):
        assert (
            anon.post(
                "/oauth/register",
                json={"client_name": "Bad", "redirect_uris": [bad_uri]},
            ).status_code
            == 400
        )

    reg = anon.post(
        "/oauth/register",
        json={
            "client_name": "Kettu",
            "redirect_uris": ["http://127.0.0.1/callback", "kettu://oauth/callback"],
        },
    )
    assert reg.status_code == 201
    cid = reg.json()["client_id"]

    # 4. PKCE S256 setup + /oauth/authorize checks (including RFC 8252 ephemeral loopback port)
    verifier = "v" * 64
    challenge = (
        base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest())
        .rstrip(b"=")
        .decode()
    )
    ephemeral_cb = "http://127.0.0.1:54321/callback"
    assert (
        anon.get(
            "/oauth/authorize",
            params={
                "response_type": "code",
                "client_id": cid,
                "redirect_uri": "https://attacker.example/cb",
                "code_challenge": challenge,
                "code_challenge_method": "S256",
            },
        ).status_code
        == 400
    )
    page = anon.get(
        "/oauth/authorize",
        params={
            "response_type": "code",
            "client_id": cid,
            "redirect_uri": ephemeral_cb,
            "code_challenge": challenge,
            "code_challenge_method": "S256",
            "resource": "http://testserver/api/agent/v1/mcp",
            "state": "st-123",
        },
    )
    assert page.status_code == 200 and "/oauth.js" in page.text

    # 5. Approve requires authenticated session
    approve_payload = {
        "client_id": cid,
        "redirect_uri": ephemeral_cb,
        "code_challenge": challenge,
        "code_challenge_method": "S256",
        "state": "st-123",
        "resource": "http://testserver/api/agent/v1/mcp",
        "book_id": 0,
        "all_books": True,
        "month": "all",
        "can_create": True,
        "can_categorize": True,
        "can_edit": True,
        "can_delete": False,
        "can_read_notes": True,
        "hours": 8760,
    }
    assert anon.post("/api/oauth/approve", json=approve_payload).status_code == 401
    approved = post(owner, "/api/oauth/approve", approve_payload)
    parsed = urlsplit(approved["redirect_url"])
    q = parse_qs(parsed.query)
    assert parsed.port == 54321 and q["state"] == ["st-123"]
    code1 = q["code"][0]

    # Wrong PKCE verifier consumes the code so replay also fails
    bad_tok = anon.post(
        "/oauth/token",
        data={
            "grant_type": "authorization_code",
            "code": code1,
            "client_id": cid,
            "redirect_uri": ephemeral_cb,
            "code_verifier": "x" * 64,
        },
    )
    assert bad_tok.status_code == 400 and bad_tok.json()["error"] == "invalid_grant"
    replay = anon.post(
        "/oauth/token",
        data={
            "grant_type": "authorization_code",
            "code": code1,
            "client_id": cid,
            "redirect_uri": ephemeral_cb,
            "code_verifier": verifier,
        },
    )
    assert replay.status_code == 400 and replay.json()["error"] == "invalid_grant"

    # 6. Fresh approve + valid token exchange (form-urlencoded)
    code2 = parse_qs(
        urlsplit(post(owner, "/api/oauth/approve", approve_payload)["redirect_url"]).query
    )["code"][0]
    tok_res = anon.post(
        "/oauth/token",
        data={
            "grant_type": "authorization_code",
            "code": code2,
            "client_id": cid,
            "redirect_uri": ephemeral_cb,
            "code_verifier": verifier,
            "resource": "http://testserver/api/agent/v1/mcp",
        },
    )
    assert tok_res.status_code == 200
    tok = tok_res.json()
    assert tok["token_type"] == "Bearer" and tok["access_token"].startswith("money_agent_")
    assert tok["expires_in"] == 8760 * 3600

    # Token works via Bearer AND bare Authorization header, and appears in /api/account/agents
    bot = client(owner.app, tok["access_token"])
    sc = tool(bot, "get_scope")["result"]["structuredContent"]
    assert sc["all_books"] is True and sc["permissions"]["can_create"] is True
    bare = client(owner.app)
    bare.headers["Authorization"] = tok["access_token"]
    assert bare.get("/api/agent/v1/scope").status_code == 200
    assert any(g["name"] == "Kettu" for g in owner.get(GRANTS).json())

    # 7. RFC 7009 revoke invalidates token immediately
    assert anon.post("/oauth/revoke", data={"token": tok["access_token"]}).status_code == 200
    assert bot.get("/api/agent/v1/scope").status_code == 401

    # 8. Reviewer security regressions:
    # 8a. Backslash / userinfo parser-differential redirect_uri & malformed IPv6 rejected cleanly (400, not 500)
    for evil_uri in (
        r"http://evil.com\@127.0.0.1:8080/callback",
        "http://evil.com@127.0.0.1:8080/callback",
        "http://[::1/callback",
        "http://127.0.0.1:abc/callback",
    ):
        assert (
            anon.post(
                "/oauth/register",
                json={"client_name": "Evil", "redirect_uris": [evil_uri]},
            ).status_code
            == 400
        )
        assert (
            anon.get(
                "/oauth/authorize",
                params={
                    "response_type": "code",
                    "client_id": cid,
                    "redirect_uri": evil_uri,
                    "code_challenge": challenge,
                    "code_challenge_method": "S256",
                },
            ).status_code
            == 400
        )

    # 8b. RFC 8252: loopback registered WITH port still matches new ephemeral port on reconnect
    reg_port = anon.post(
        "/oauth/register",
        json={"client_name": "Cursor", "redirect_uris": ["http://127.0.0.1:41111/cb"]},
    )
    assert reg_port.status_code == 201
    cid_port = reg_port.json()["client_id"]
    assert (
        anon.get(
            "/oauth/authorize",
            params={
                "response_type": "code",
                "client_id": cid_port,
                "redirect_uri": "http://127.0.0.1:52222/cb",
                "code_challenge": challenge,
                "code_challenge_method": "S256",
            },
        ).status_code
        == 200
    )

    # 8c. Malformed resource type & bad Content-Length return 400 (never 500)
    assert (
        anon.post(
            "/oauth/token",
            json={
                "grant_type": "authorization_code",
                "code": "abc",
                "client_id": cid,
                "redirect_uri": ephemeral_cb,
                "code_verifier": verifier,
                "resource": 12345,
            },
        ).status_code
        == 400
    )

    # 8d. Password change revokes pending oauth_codes via revoke_oauth_codes trigger
    pending_code = parse_qs(
        urlsplit(post(owner, "/api/oauth/approve", approve_payload)["redirect_url"]).query
    )["code"][0]
    post(owner, AUTH + "password", {"password": USER["password"], "new_password": USER["password"] + "new"})
    assert (
        anon.post(
            "/oauth/token",
            data={
                "grant_type": "authorization_code",
                "code": pending_code,
                "client_id": cid,
                "redirect_uri": ephemeral_cb,
                "code_verifier": verifier,
            },
        ).status_code
        == 400
    )
