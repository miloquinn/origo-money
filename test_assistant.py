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
    assert len(call(bot, "tools/list")["result"]["tools"]) == 2
    assert "error" in tool(
        bot, "update_entry", id=sale["id"], version=1, cents=19, commit=True
    )
    assert "error" in tool(bot, "list_entries", book_id=0)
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
