"""Functional tests with synthetic identities and disposable databases."""

import sqlite3
from concurrent.futures import ThreadPoolExecutor

import pytest
from fastapi.testclient import TestClient

from server import create_app
from test_money import entry, header, row, send

PW = "local-only test pass 12"
USER = {"username": "LocalOwner", "password": PW, "display_name": "甲"}
MEMBER = {"username": "local_user", "password": PW}
AUTH = "/api/auth/"
ENTRIES = "/api/entries"
INVITES = "/api/admin/invites"
SHORT = "/api/account/shortcut"
CAPTURE = "/api/shortcut"
SECRET = {"password": PW}


def post(c, path, data):
    r = c.post(path, json=data)
    assert r.status_code == 200, (path, r.status_code, r.json().get("detail"))
    return r.json()


def client(app, key=None):
    return TestClient(app, headers={"Authorization": "Bearer " + key} if key else {})


def old(app, p):
    return client(app, (p / "owner.key").read_text().strip())


def invite(c):
    return post(c, INVITES, SECRET)["invite"]


@pytest.fixture
def account(tmp_path, monkeypatch):
    monkeypatch.delenv("MONEY_AI_KEY", raising=False)
    app = create_app(tmp_path)
    c = old(app, tmp_path)
    a = post(c, AUTH + "setup", USER)
    assert a["user"]["role"] == "owner"
    assert c.get(ENTRIES).status_code == 401
    return app, client(app, a["token"]), a


@pytest.fixture
def pair(account):
    app, owner, _ = account
    m = post(client(app), AUTH + "register", {**MEMBER, "invite": invite(owner)})
    assert m["user"]["role"] == "member"
    return owner, client(app, m["token"])


def test_atomic_migration(tmp_path):
    with sqlite3.connect(tmp_path / "money.sqlite") as db:
        db.executescript("""
        CREATE TABLE entries(id integer primary key,version integer,time text,kind text,cents integer,merchant text,category text,note text,source text,receipt text unique,deleted integer);
        CREATE INDEX by_date ON entries(time);
        INSERT INTO entries VALUES(8,4,'2026-12-01T12:00:00','expense',1250,'甲','餐饮','','manual','manual:original',0);
        INSERT INTO entries VALUES(10,2,'2026-12-01T12:00:00','expense',1250,'乙','餐饮','','manual','manual:deleted1',1);
        """)
    app = create_app(tmp_path)
    legacy = old(app, tmp_path)
    before = legacy.get(ENTRIES).json()
    assert len(before) == 1 and before[0]["version"] == 4
    assert legacy.get("/api/admin").status_code == 403
    assert (
        legacy.post(AUTH + "setup", json={**USER, "password": "too-short"}).status_code
        == 422
    )
    logged = post(legacy, AUTH + "setup", USER)
    again = create_app(tmp_path)
    c = client(again, logged["token"])
    assert c.get(ENTRIES).json() == before
    assert c.post(ENTRIES, json={**entry, "request_id": "deleted1"}).status_code == 409
    assert old(again, tmp_path).get(ENTRIES).status_code == 401
    with sqlite3.connect(tmp_path / "money.sqlite") as con:
        assert con.execute(
            "select user_id,id,version,deleted from entries order by id"
        ).fetchall() == [(1, 8, 4, 0), (1, 10, 2, 1)]
        assert con.execute("pragma foreign_key_check").fetchall() == []


def test_distinct_ledgers_even_with_same_receipt(pair):
    a, b = pair
    first = post(a, ENTRIES, {**entry, "request_id": "one-receipt"})
    assert b.get(ENTRIES).json() == []
    assert b.put(ENTRIES + "/1", json={**entry, "version": 1}).status_code == 409
    assert b.delete(ENTRIES + "/1?version=1").status_code == 409
    assert b.post(ENTRIES, json={**entry, "user_id": 1}).status_code == 422
    other = post(b, ENTRIES, {**entry, "request_id": "one-receipt", "cents": 55})
    assert other["id"] != first["id"]
    assert a.get(ENTRIES).json() == [first] and b.get(ENTRIES).json() == [other]


def test_isolated_import_revision_and_dedup(pair):
    a, b = pair
    data = header + row.replace("12.50,餐饮,", "12.50,餐饮,txn101")
    b0 = send(b, data, False).json()
    post(a, ENTRIES, entry)
    assert send(a, data, False).json()["similar"]
    assert send(b, data, False).json() == b0
    assert send(b, data).json()["added"] == 1
    assert send(b, data).json()["added"] == 0
    assert a.delete(ENTRIES + "/1?version=1").is_success
    assert send(a, data).json()["added"] == 1


def test_invite_single_use_and_role(account):
    app, a, _ = account
    assert a.post(INVITES, json={"password": "wrong"}).status_code == 403
    code = invite(a)
    assert (
        client(app).post(AUTH + "register", json={**USER, "invite": code}).status_code
        == 409
    )

    def submit(i):
        return client(app).post(
            AUTH + "register",
            json={**MEMBER, "username": "tester" + str(i), "invite": code},
        )

    with ThreadPoolExecutor(2) as pool:
        rs = list(pool.map(submit, [1, 2]))
    assert sorted(r.status_code for r in rs) == [200, 400]
    m = client(app, next(r for r in rs if r.is_success).json()["token"])
    assert m.get("/api/admin").status_code == 403
    assert m.post(INVITES, json=SECRET).status_code == 403
    code = invite(a)
    iid = a.get("/api/admin").json()["invites"][0]["id"]
    assert a.delete(f"{INVITES}/{iid}").is_success
    assert (
        client(app).post(AUTH + "register", json={**MEMBER, "invite": code}).status_code
        == 400
    )


def test_shortcuts_scope_and_rotation(pair):
    a, b = pair

    def make(c):
        return client(a.app, post(c, SHORT, SECRET)["code"])

    x, y = make(a), make(b)
    body = {"request_id": "ios-12345", "text": "支付成功\n甜品店\n￥15.00"}
    assert x.get(ENTRIES).status_code == 401
    post(x, CAPTURE, body)
    assert b.get(ENTRIES).json() == []
    post(y, CAPTURE, body)
    assert len(b.get(ENTRIES).json()) == 1
    z = make(a)
    assert x.post(CAPTURE, json=body).status_code == 401
    post(a, SHORT + "/revoke", SECRET)
    assert z.post(CAPTURE, json=body).status_code == 401
    assert y.post(CAPTURE, json=body).is_success


def test_recovery_and_change(account):
    app, a, auth = account
    shortcut = client(app, post(a, SHORT, SECRET)["code"])
    old_code = auth["recovery_code"]
    code = post(a, "/api/account/recovery", SECRET)["recovery_code"]
    form = {
        **MEMBER,
        "username": "localowner",
        "password": PW + "2",
        "recovery_code": old_code,
    }
    assert a.post(AUTH + "recover", json=form).status_code == 400
    form["recovery_code"] = code
    recovered = post(client(app), AUTH + "recover", form)
    assert recovered["recovery_code"] != code
    assert client(app).post(AUTH + "recover", json=form).status_code == 400
    assert a.get(ENTRIES).status_code == 401
    assert shortcut.post(CAPTURE, json={}).status_code == 401
    x = client(app, recovered["token"])
    logged = post(
        x, AUTH + "password", {"password": PW + "2", "new_password": PW + "3"}
    )
    assert x.get(ENTRIES).status_code == 401
    assert client(app, logged["token"]).get(ENTRIES).is_success


def test_devices_and_disable(pair):
    a, b = pair
    app = a.app
    login = lambda: client(app).post(AUTH + "login", json=MEMBER)
    second = client(app, login().json()["token"])
    devices = b.get("/api/account").json()["sessions"]
    assert len(devices) == 2
    target = next(s for s in devices if not s["current"])["id"]
    assert a.delete(f"/api/account/sessions/{target}").is_success
    assert second.get(ENTRIES).is_success
    assert b.delete(f"/api/account/sessions/{target}").is_success
    assert second.get(ENTRIES).status_code == 401
    post(a, "/api/admin/users/2", {**SECRET, "disabled": True})
    assert b.get(ENTRIES).status_code == 401 and login().status_code == 400
    post(a, "/api/admin/users/2", {**SECRET, "disabled": False})
    assert login().is_success and b.get(ENTRIES).status_code == 401


def test_delete_cascades_only_member(pair, tmp_path):
    a, b = pair
    for c in pair:
        post(c, ENTRIES, entry)
    form = {**SECRET, "confirm": "注销账号"}
    assert a.post("/api/account/delete", json=form).status_code == 403
    post(b, "/api/account/delete", form)
    assert b.get(ENTRIES).status_code == 401
    assert len(a.get(ENTRIES).json()) == 1
    with sqlite3.connect(tmp_path / "money.sqlite") as con:
        for table in ("events", "entries", "sessions"):
            assert not con.execute(f"select 1 from {table} where user_id=2").fetchone()


def test_web_cookie_and_stale_tab(tmp_path):
    app = create_app(tmp_path)
    c = TestClient(
        app,
        base_url="https://money.origo.xin",
        headers={"X-Money-Web": "1", "Origin": "https://money.origo.xin"},
    )
    code = (tmp_path / "owner.key").read_text().strip()
    r = c.post(AUTH + "legacy", json={"code": code})
    assert r.is_success and "token" not in r.json()
    for flag in ("HttpOnly", "Secure", "SameSite=strict", "Path=/"):
        assert flag in r.headers["set-cookie"]
    assert c.post(AUTH + "setup", json=USER).status_code == 401
    assert c.get(ENTRIES).status_code == 401
    assert c.get("/api/session").is_success
    c.headers["X-Money-User"] = "1"
    assert (
        c.post(
            AUTH + "setup", headers={"Origin": "https://example.invalid"}, json=USER
        ).status_code
        == 403
    )
    assert "token" not in post(c, AUTH + "setup", USER)
    post(c, AUTH + "register", {**MEMBER, "invite": invite(c)})
    assert c.post(ENTRIES, json=entry).status_code == 401
    assert c.get(ENTRIES).status_code == 401
    c.headers["X-Money-User"] = "2"
    assert c.get(ENTRIES).json() == []
    post(c, AUTH + "logout", {})
    assert c.get(ENTRIES).status_code == 401


def test_session_expiry_and_secret_storage(account, tmp_path, monkeypatch):
    _, c, auth = account
    with sqlite3.connect(tmp_path / "money.sqlite") as db:
        assert (
            db.execute("select password_hash from users")
            .fetchone()[0]
            .startswith("$argon2id$")
        )
        for value in (PW, auth["recovery_code"], auth["token"]):
            assert value not in "\n".join(db.iterdump())
    monkeypatch.setattr("accounts.now", lambda: 4_000_000_000)
    assert c.get(ENTRIES).status_code == 401


def test_bad_credentials_and_rate_limits(account):
    app, _, _ = account
    c = client(app)
    data = {**MEMBER, "username": "missing", "password": "fake-entry-only"}
    for _ in range(15):
        assert c.post(AUTH + "login", json=data).status_code == 400
    assert c.post(AUTH + "login", json=data).status_code == 429
    assert c.post(AUTH + "register", json=MEMBER).status_code == 422


def test_revoked_invite_and_expiry(account, monkeypatch):
    app, c, _ = account
    code = invite(c)
    monkeypatch.setattr("accounts.now", lambda: 4_000_000_000)
    assert (
        client(app).post(AUTH + "register", json={**MEMBER, "invite": code}).status_code
        == 400
    )


def test_browser_session_cross_account_guard(account):
    app, _, _ = account
    c = TestClient(
        app,
        base_url="https://money.origo.xin",
        headers={"X-Money-Web": "1", "Origin": "https://money.origo.xin"},
    )
    login = {"username": USER["username"], "password": PW}
    post(c, AUTH + "login", login)
    assert c.get(ENTRIES).status_code == 401
    assert c.get(ENTRIES, headers={"X-Money-User": "1"}).status_code == 200
    assert (
        c.post(AUTH + "logout", headers={"X-Money-User": "2"}, json={}).status_code
        == 401
    )
    assert c.get("/api/session").is_success


GRANTS = "/api/account/agents"
AGENT = "/api/agent/v1/"
GRANT = {**SECRET, "month": "2026-12", "name": "本地分类助手"}


def test_agent_isolation_and_revoke(pair):
    owner, member = pair
    a = post(owner, ENTRIES, {**entry, "note": "不要发给助手"})
    post(member, ENTRIES, entry)
    post(owner, ENTRIES, {**entry, "time": "2027-01-01T00:00"})
    key = post(owner, GRANTS, GRANT)
    bot = client(owner.app, key["token"])
    assert all(
        x not in owner.get(GRANTS).text for x in ("token", "digest", key["token"])
    )
    assert member.delete(f"{GRANTS}/{key['id']}").status_code == 404
    assert member.get(GRANTS).json() == []
    assert owner.get(AGENT + "summary").status_code == 401
    for path in [ENTRIES, GRANTS, "/api/admin", "/api/account", "/api/session"]:
        assert bot.get(path).status_code == 401
    assert bot.post(CAPTURE, json={}).status_code == 401
    rows = bot.get(AGENT + "entries").json()["entries"]
    assert [r["id"] for r in rows] == [a["id"]]
    assert rows[0].keys().isdisjoint({"note", "receipt", "user_id"})
    change = {"changes": [{"id": a["id"], "version": 1, "category": "午饭"}]}
    assert post(bot, AGENT + "categories", change)["committed"] is False
    assert (
        bot.post(AGENT + "categories", json={**change, "commit": True}).status_code
        == 403
    )
    assert owner.delete(f"{GRANTS}/{key['id']}").is_success
    assert bot.get(AGENT + "entries").status_code == 401
    assert owner.get(ENTRIES).is_success


def test_agent_atomic_categories_and_limits(pair):
    owner, member = pair
    a = post(owner, ENTRIES, entry)
    b = post(owner, ENTRIES, {**entry, "kind": "refund", "cents": 200})
    c = post(member, ENTRIES, entry)
    d = post(owner, ENTRIES, {**entry, "time": "2026-11-30T23:59:59"})
    bot = client(
        owner.app, post(owner, GRANTS, {**GRANT, "can_categorize": True})["token"]
    )
    assert bot.get(AGENT + "summary").json()["cents"]["net"] == 1050
    cursor = bot.get(AGENT + "entries?limit=1").json()["next_after"]
    assert cursor == a["id"]
    assert (
        bot.get(AGENT + f"entries?after={cursor}").json()["entries"][0]["id"] == b["id"]
    )

    def edit(r):
        return {"id": r["id"], "version": 1, "category": "早餐"}

    def send(*changes):
        return bot.post(AGENT + "categories", json={"changes": changes, "commit": True})

    assert send(edit(a), edit(c)).status_code == 409
    assert send(edit(a), edit(d)).status_code == 409
    assert send(edit(a), edit(a)).status_code == 422
    assert send({**edit(a), "cents": 1}).status_code == 422
    assert send(edit(a), edit(b)).is_success
    assert send(edit(a)).status_code == 409
    rows = owner.get(ENTRIES).json()
    assert [(r["category"], r["version"]) for r in rows if r["id"] == a["id"]] == [
        ("早餐", 2)
    ]
    assert member.get(ENTRIES).json() == [c]
    assert any(
        "更新 2 笔分类" in e["action"]
        for e in owner.get("/api/account").json()["events"]
    )


def test_agent_lifecycle(pair, monkeypatch):
    import agent_api

    owner, member = pair
    assert owner.post(GRANTS, json={**GRANT, "password": "invalid"}).status_code == 403
    for bad in (
        {"month": "2026-13"},
        {"month": "20260"},
        {"hours": 0},
        {"hours": 8761},
        {"can_categorize": "false"},
        {"can_create": "true"},
        {"all_books": 1},
    ):
        assert owner.post(GRANTS, json={**GRANT, **bad}).status_code == 422
    schema = owner.get(GRANTS + "/schema").json()
    assert set(schema["paths"]) == {
        AGENT + p
        for p in [
            "scope",
            "summary",
            "summary/year",
            "entries",
            "entries/batch",
            "entries/{entry_id}",
            "categories",
            "receivables",
            "receivables/{entry_id}/settle",
        ]
    }
    key = post(member, GRANTS, GRANT)
    bot = client(member.app, key["token"])
    with monkeypatch.context() as m:
        m.setattr(agent_api, "now", lambda: key["expires_at"])
        assert bot.get(AGENT + "summary").status_code == 401
    for disabled in [True, False]:
        post(owner, "/api/admin/users/2", {**SECRET, "disabled": disabled})
    assert bot.get(AGENT + "summary").status_code == 401
    second = client(owner.app, post(owner, GRANTS, GRANT)["token"])
    post(owner, AUTH + "password", {**SECRET, "new_password": PW + "changed"})
    assert second.get(AGENT + "summary").status_code == 401


def test_grant_does_not_leak_note_or_train_future_bills(account):
    app, owner, _ = account
    note = "仅用于备注"
    first = post(owner, ENTRIES, {**entry, "merchant": note, "note": note})
    key = post(owner, GRANTS, {**GRANT, "can_categorize": True})
    agent = client(app, key["token"])
    assert note not in agent.get(AGENT + "entries").text
    post(
        agent,
        AGENT + "categories",
        {
            "commit": True,
            "changes": [{"id": first["id"], "version": 1, "category": "单月分类"}],
        },
    )
    owner.delete(f"{GRANTS}/{key['id']}")
    capture = client(app, post(owner, SHORT, SECRET)["code"])
    post(
        capture,
        CAPTURE,
        {
            "text": f"支付成功\n商户：{note}\n付款时间 2027-01-04 10:11\n实付：16.55",
            "request_id": "later123",
        },
    )
    rows = owner.get(ENTRIES).json()
    assert [r["category"] for r in rows] == ["餐饮", "单月分类"]


def test_agent_full_rest_api_and_scopes(pair):
    owner, _ = pair
    company = post(owner, "/api/books", {"name": "演示公司"})
    cid = company["id"]
    c_headers = {"X-Money-Book": str(cid)}
    e1 = post(
        owner,
        ENTRIES,
        {**entry, "merchant": "永和大王", "category": "餐饮", "cents": 3240, "note": "支付宝"},
    )
    hidden_note = "私密备注商户"
    post(
        owner,
        ENTRIES,
        {**entry, "time": "2026-12-20T12:00", "merchant": hidden_note, "note": hidden_note, "cents": 500},
    )
    post(
        owner,
        ENTRIES,
        {**entry, "time": "2027-01-05T09:00", "merchant": "跨年咖啡", "cents": 1800},
    )
    assert owner.post(
        ENTRIES,
        json={**entry, "merchant": "公司办公", "category": "办公", "cents": 5000},
        headers=c_headers,
    ).is_success

    # 1. Single-month read-only token: filters, privacy guard on q, cross-book/year blocked
    ro = client(owner.app, post(owner, GRANTS, GRANT)["token"])
    scope = ro.get(AGENT + "scope").json()
    assert scope["all_books"] is False and scope["book_id"] == 0 and len(scope["books"]) == 1
    assert ro.get(AGENT + f"entries?book_id={cid}").status_code == 403
    assert ro.get(AGENT + "summary?month=2027-01").status_code == 403
    assert ro.get(AGENT + "summary/year?year=2027").status_code == 403
    # Hidden merchant == note must not be leaked by keyword search when can_read_notes=False
    assert ro.get(AGENT + f"entries?q={hidden_note}").json()["entries"] == []
    filtered = ro.get(AGENT + "entries?q=永和&min_cents=3000&max_cents=4000&category=餐饮").json()["entries"]
    assert [r["id"] for r in filtered] == [e1["id"]]
    assert "note" not in filtered[0]
    msum = ro.get(AGENT + "summary").json()
    assert msum["by_category"][0]["category"] == "餐饮" and msum["by_category"][0]["net"] == 3740
    assert ro.get(AGENT + f"entries/{e1['id']}").json()["entry"]["merchant"] == "永和大王"
    assert ro.post(AGENT + "entries", json={**entry, "commit": True}).status_code == 403
    assert ro.delete(AGENT + f"entries/{e1['id']}?version=1&commit=true").status_code == 403

    # 2. Full-power all-books + all-time token
    full_grant = post(
        owner,
        GRANTS,
        {
            **GRANT,
            "name": "全能助手",
            "all_books": True,
            "month": "all",
            "hours": 2160,
            "can_create": True,
            "can_categorize": True,
            "can_edit": True,
            "can_delete": True,
            "can_read_notes": True,
        },
    )
    bot = client(owner.app, full_grant["token"])
    full_scope = bot.get(AGENT + "scope").json()
    assert full_scope["all_books"] is True and len(full_scope["books"]) == 2
    assert full_scope["permissions"]["can_create"] is True
    assert full_scope["permissions"]["can_delete"] is True
    assert full_scope["permissions"]["can_read_notes"] is True

    # Can see notes & cross-book & cross-year
    assert bot.get(AGENT + f"entries?q={hidden_note}").json()["entries"][0]["note"] == hidden_note
    ysum = bot.get(AGENT + "summary/year?year=2026").json()
    assert ysum["total"]["expense"] == 3740 and "2026-12" in ysum["months"]
    assert bot.get(AGENT + "summary/year?year=2027").json()["total"]["expense"] == 1800
    assert bot.get(AGENT + f"summary?book_id={cid}&month=2026-12").json()["cents"]["net"] == 5000
    cats = bot.get(AGENT + "categories").json()["categories"]
    assert any(c["name"] == "餐饮" and c["count"] >= 2 for c in cats)

    # Create preview -> commit -> idempotent retry -> duplicate 409 -> confirmed_duplicate
    new_item = {
        "time": "2026-12-28T18:08:00",
        "kind": "expense",
        "cents": 3240,
        "merchant": "永和大王",
        "category": "餐饮",
        "note": "支付宝 · 闪购",
        "request_id": "req-agent-001",
    }
    prev = post(bot, AGENT + "entries", new_item)
    assert prev["committed"] is False and prev["entry"]["source"] == "agent"
    created = post(bot, AGENT + "entries", {**new_item, "commit": True})
    assert created["committed"] is True and created["entry"]["note"] == "支付宝 · 闪购"
    eid = created["entry"]["id"]
    retry = post(bot, AGENT + "entries", {**new_item, "commit": True})
    assert retry["idempotent"] is True and retry["entry"]["id"] == eid
    assert bot.post(AGENT + "entries", json={**new_item, "cents": 3300, "commit": True}).status_code == 409

    # 60s duplicate detection without request_id
    dup_resp = bot.post(
        AGENT + "entries",
        json={**{k: v for k, v in new_item.items() if k != "request_id"}, "commit": True},
    )
    assert dup_resp.status_code == 409
    dup_data = dup_resp.json()
    assert dup_data["duplicate"]["id"] == eid and dup_data["confirmation"]
    confirmed = post(
        bot,
        AGENT + "entries",
        {
            **{k: v for k, v in new_item.items() if k != "request_id"},
            "confirmed_duplicate": dup_data["confirmation"],
            "commit": True,
        },
    )
    assert confirmed["committed"] is True and confirmed["entry"]["id"] != eid

    # sales_return forbidden on personal book, allowed on company book
    sr = {**{k: v for k, v in new_item.items() if k != "request_id"}, "kind": "sales_return"}
    assert bot.post(AGENT + "entries", json={**sr, "commit": True}).status_code == 422
    assert post(bot, AGENT + "entries", {**sr, "book_id": cid, "commit": True})["committed"] is True

    # Batch create with receivable + normal expense
    batch_items = [
        {"time": "2026-12-28T10:00", "kind": "expense", "cents": 380000, "merchant": "相机店", "category": "数码"},
        {"time": "2026-12-28T10:00", "kind": "receivable", "cents": 150000, "merchant": "闲鱼买家", "category": "二手", "note": "旧机"},
    ]
    assert post(bot, AGENT + "entries/batch", {"entries": batch_items})["committed"] is False
    batch_ok = post(bot, AGENT + "entries/batch", {"entries": batch_items, "commit": True})
    assert batch_ok["committed"] is True and len(batch_ok["entries"]) == 2
    rec_id = batch_ok["entries"][1]["id"]
    assert batch_ok["entries"][1]["kind"] == "receivable"
    recs = bot.get(AGENT + "receivables").json()
    assert recs["total_cents"] == 150000 and [r["id"] for r in recs["entries"]] == [rec_id]

    # PATCH update note (allowed because can_read_notes=True)
    patched = bot.patch(
        AGENT + f"entries/{eid}",
        json={"version": 1, "note": "支付宝 · 已核对", "commit": True},
    )
    assert patched.is_success and patched.json()["after"]["note"] == "支付宝 · 已核对"

    # Settle receivable (preview -> commit -> version conflict)
    settle_body = {"version": 1, "time": "2027-01-02T11:00", "cents": 148000, "note": "闲鱼到账", "commit": False}
    assert post(bot, AGENT + f"receivables/{rec_id}/settle", settle_body)["committed"] is False
    settled = post(bot, AGENT + f"receivables/{rec_id}/settle", {**settle_body, "commit": True})
    assert settled["committed"] is True and settled["after"]["kind"] == "income" and settled["after"]["cents"] == 148000
    assert bot.post(AGENT + f"receivables/{rec_id}/settle", json={**settle_body, "commit": True}).status_code == 409
    assert bot.get(AGENT + "receivables").json()["total_cents"] == 0
    assert bot.get(AGENT + "summary/year?year=2027").json()["total"]["income"] == 148000

    # Soft delete (preview -> commit -> 404 on get)
    del_prev = bot.delete(AGENT + f"entries/{eid}?version=2")
    assert del_prev.is_success and del_prev.json()["committed"] is False
    del_ok = bot.delete(AGENT + f"entries/{eid}?version=2&commit=true")
    assert del_ok.is_success and del_ok.json()["committed"] is True
    assert bot.get(AGENT + f"entries/{eid}").status_code == 404

    # Agent-created entries must not poison shortcut auto-categorization
    post(
        bot,
        AGENT + "entries",
        {
            "time": "2026-12-28T12:00",
            "kind": "expense",
            "cents": 1900,
            "merchant": "测试专用奶茶店",
            "category": "错分类测试",
            "commit": True,
        },
    )
    capture = client(owner.app, post(owner, SHORT, SECRET)["code"])
    post(
        capture,
        CAPTURE,
        {
            "text": "支付成功\n商户：测试专用奶茶店\n付款时间 2027-01-04 10:11\n实付：19.00",
            "request_id": "agent-no-train-1",
        },
    )
    shortcut_row = next(
        r for r in owner.get(ENTRIES).json() if r["source"] == "shortcut"
    )
    assert shortcut_row["category"] == "其他"


def test_agent_security_edge_cases(pair):
    owner, _ = pair
    # 1. Cross-month duplicate probing must NOT leak out-of-scope entries
    post(
        owner,
        ENTRIES,
        {
            **entry,
            "time": "2026-11-30T23:59:45",
            "cents": 8888,
            "merchant": "上月机密商户",
            "note": "上月机密备注",
        },
    )
    dec_bot = client(
        owner.app,
        post(
            owner,
            GRANTS,
            {**GRANT, "month": "2026-12", "can_create": True, "can_edit": True},
        )["token"],
    )
    probe = post(
        dec_bot,
        AGENT + "entries",
        {
            "time": "2026-12-01T00:00:10",
            "kind": "expense",
            "cents": 8888,
            "merchant": "探测",
            "category": "其他",
            "commit": False,
        },
    )
    assert "duplicate" not in probe

    # 2. settle_receivable rejects note override when can_read_notes=False
    rec = post(
        owner,
        ENTRIES,
        {**entry, "kind": "transfer", "cents": 5000, "note": "【待收款】私密原备注"},
    )
    assert (
        dec_bot.post(
            AGENT + f"receivables/{rec['id']}/settle",
            json={
                "version": 1,
                "time": "2026-12-28T10:00",
                "note": "企图清空备注",
                "commit": True,
            },
        ).status_code
        == 403
    )

    # 3. transfer & receivable at same time/amount are distinct in batch & duplicate checks
    full_bot = client(
        owner.app,
        post(
            owner,
            GRANTS,
            {**GRANT, "month": "all", "can_create": True, "can_read_notes": True},
        )["token"],
    )
    mixed = post(
        full_bot,
        AGENT + "entries/batch",
        {
            "entries": [
                {
                    "time": "2026-12-28T15:00",
                    "kind": "transfer",
                    "cents": 2000,
                    "merchant": "转卡",
                    "category": "转账",
                },
                {
                    "time": "2026-12-28T15:00",
                    "kind": "receivable",
                    "cents": 2000,
                    "merchant": "垫付",
                    "category": "代付",
                },
            ],
            "commit": True,
        },
    )
    assert mixed["committed"] is True and len(mixed["entries"]) == 2

    # 4. Extreme ISO dates in batch do not raise 500
    extreme = post(
        full_bot,
        AGENT + "entries/batch",
        {
            "entries": [
                {
                    "time": "0001-01-01T00:00:00",
                    "kind": "expense",
                    "cents": 100,
                    "merchant": "极早日期",
                    "category": "其他",
                },
                {
                    "time": "9999-12-31T23:59:59",
                    "kind": "expense",
                    "cents": 100,
                    "merchant": "极晚日期",
                    "category": "其他",
                },
            ],
            "commit": False,
        },
    )
    assert extreme["committed"] is False and len(extreme["entries"]) == 2

    # 5. Receivable note + prefix > 500 chars rejected with 422
    assert (
        full_bot.post(
            AGENT + "entries",
            json={
                "time": "2026-12-28T16:00",
                "kind": "receivable",
                "cents": 100,
                "merchant": "长备注测试",
                "category": "其他",
                "note": "x" * 498,
                "commit": False,
            },
        ).status_code
        == 422
    )


def test_install_names_and_origin(pair):
    import uuid

    a, b = pair
    key = {"X-Money-Install": str(uuid.uuid4())}
    a.headers.update(key)
    b.headers.update(key)
    sid = a.get("/api/account").json()["sessions"][0]["id"]
    path = f"/api/account/sessions/{sid}/rename"
    assert b.post(path, json={"device": "别的账号"}).status_code == 404
    for invalid in [" ", "x" * 33]:
        assert a.post(path, json={"device": invalid}).status_code == 422
    assert post(a, path, {"device": "  随身机 "}) == {"device": "随身机"}
    first = post(a, ENTRIES, entry)
    assert first["device"] == "随身机"
    assert b.get("/api/account").json()["sessions"][0]["device"] != "随身机"
    post(a, path, {"device": "工作机"})
    assert post(a, ENTRIES, dict(entry, cents=2))["device"] == "工作机"
    assert a.get(ENTRIES).json()[-1]["device"] == "工作机"
    assert (
        a.put(
            ENTRIES + "/" + str(first["id"]), json=dict(entry, version=1, note="更正")
        ).json()["device"]
        == "工作机"
    )
    other = client(a.app)
    other.headers.update(key)
    result = post(
        other,
        AUTH + "login",
        {"username": USER["username"], "password": PW, "device": "default"},
    )
    again = client(a.app, result["token"])
    assert post(again, ENTRIES, dict(entry, cents=3))["device"] == "工作机"
    assert send(again, header + row.replace("12.50", "12.53")).json()["added"] == 1
    assert (
        next(x for x in again.get(ENTRIES).json() if x["source"] == "xiaobu")["device"]
        == "工作机"
    )
    assert a.post(ENTRIES, json=dict(entry, device="伪造")).status_code == 422


def test_device_rename_shortcut_same_model_and_account_scope(pair):
    import uuid

    a, b = pair
    a.headers.update({"X-Money-Install": str(uuid.uuid4())})
    account = a.get("/api/account").json()["sessions"][0]
    path = f"/api/account/sessions/{account['id']}/rename"
    post(a, path, {"device": "示例机型 A"})
    other = client(a.app)
    other.headers.update({"X-Money-Install": str(uuid.uuid4())})
    result = post(
        other,
        AUTH + "login",
        {"username": USER["username"], "password": PW, "device": "示例机型 A"},
    )
    same_model = client(a.app, result["token"])
    post(same_model, ENTRIES, dict(entry, merchant="设备二"))
    post(a, ENTRIES, dict(entry, cents=752, merchant="设备一"))
    shortcut = client(a.app, post(a, SHORT, SECRET)["code"])
    details = {
        "text": "支付成功\n商户：便利店\n￥7.20",
        "request_id": "example_1",
        "device_id": str(account["device_id"]),
    }
    foreign = b.get("/api/account").json()["sessions"][0]["device_id"]
    assert (
        shortcut.post(CAPTURE, json=dict(details, device_id=str(foreign))).status_code
        == 422
    )
    post(shortcut, CAPTURE, details)
    post(a, path, {"device": "测试手机甲"})
    all_rows = a.get(ENTRIES).json()
    assert {x["merchant"]: x["device"] for x in all_rows} == {
        "设备二": "示例机型 A",
        "设备一": "测试手机甲",
        "便利店": "测试手机甲",
    }
    assert all(x["version"] == 1 for x in all_rows)


def test_upgrade_maps_legacy_name_to_existing_install(account):
    import uuid

    app, old, _ = account
    headers = {"X-Money-Install": str(uuid.uuid4())}
    first = client(app)
    first.headers.update(headers)
    signed = post(first, AUTH + "login", {"username": USER["username"], "password": PW})
    live = client(app, signed["token"])
    sessions = live.get("/api/account").json()["sessions"]
    previous = next(x for x in sessions if not x["current"])
    post(old, ENTRIES, entry)
    post(
        live, f"/api/account/sessions/{previous['id']}/rename", {"device": "测试手机甲"}
    )
    old.headers.update(headers)
    assert old.get(ENTRIES).json()[0]["device"] == "测试手机甲"
    refreshed = live.get("/api/account").json()["sessions"]
    assert len({x["device_id"] for x in refreshed}) == 1
    assert all(x["device"] == "测试手机甲" for x in refreshed)


def test_web_ports_do_not_overwrite_login(tmp_path):
    app = create_app(tmp_path)
    code = (tmp_path / "owner.key").read_text().strip()
    browser = TestClient(app, headers={"X-Money-Web": "1"})
    for port in (4296, 4396):
        root = f"http://127.0.0.1:{port}"
        post(browser, root + AUTH + "legacy", {"code": code})
    assert len(browser.cookies) == 2
    browser.headers["X-Money-User"] = "1"
    post(browser, "http://127.0.0.1:4396" + AUTH + "logout", {})
    assert browser.get("http://127.0.0.1:4296/api/session").is_success
    assert browser.get("http://127.0.0.1:4396/api/session").status_code == 401


def test_paired_shortcut(pair):
    a, b = pair
    device = a.get("/api/account").json()["sessions"][0]["device_id"]
    other = b.get("/api/account").json()["sessions"][0]["device_id"]
    key = post(a, SHORT, SECRET)["code"]
    s = client(a.app, f"{key}.{device}")
    body = {
        "text": "支付成功\n商户：书店\n实付金额：¥21.50\n支付时间：2026年03月05日 09:10:11",
        "request_id": "paired_1",
    }
    assert s.get(ENTRIES).status_code == 401
    assert client(a.app, f"{key}.{other}").post(CAPTURE, json=body).status_code == 422
    assert s.post(CAPTURE, json=dict(body, device_id=str(other))).status_code == 422
    assert client(a.app, f"{key}.bad").post(CAPTURE, json=body).status_code == 401
    post(s, CAPTURE, body)
    assert s.post(CAPTURE, json=dict(body, request_id="paired_2")).status_code == 409
    (row,) = a.get(ENTRIES).json()
    assert row["device"] and row["time"] == "2026-03-05T09:10:11"
    post(a, SHORT, SECRET)
    assert s.post(CAPTURE, json=body).status_code == 401
