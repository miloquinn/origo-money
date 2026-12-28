"""Personal data must stay isolated even across retries, imports and older clients."""

import sqlite3

import pytest

from accounts import migrate
from server import create_app
from test_accounts import (
    AUTH,
    MEMBER,
    PW,
    account,  # noqa: F401
    client,
    invite,
    post,
)
from test_money import entry, header, row

E = "/api/entries"
B = "/api/books"


@pytest.fixture
def ledgers(account):  # noqa: F811
    app, owner, info = account
    other = client(
        app,
        post(client(app), AUTH + "register", {**MEMBER, "invite": invite(owner)})[
            "token"
        ],
    )

    def company(name):
        b = post(owner, B, {"name": name})
        c = client(app, info["token"])
        c.headers["X-Money-Book"] = str(b["id"])
        return c

    return owner, company("测试一"), company("测试二"), other


def test_separate(ledgers):
    owner, a, b, other = ledgers
    assert [x["name"] for x in owner.get(B).json()] == ["个人账本", "测试一", "测试二"]
    assert len(other.get(B).json()) == 1
    for name in ("  ", "个人账本", " 测试一 ", "越界" * 17):
        assert owner.post(B, json={"name": name}).status_code in (409, 422)
    for n, c in enumerate([owner, a, b, other]):
        item = dict(entry, cents=100 + n, request_id="same-request")
        result = post(c, E, item)
        assert post(c, E, item) == result
        for x in [owner, a, b, other]:
            if x is c:
                continue
            assert (
                x.put(
                    E + "/" + str(result["id"]), json=dict(entry, version=1)
                ).status_code
                == 409
            )
            assert (
                x.delete(E + "/" + str(result["id"]) + "?version=1").status_code == 409
            )
    assert [c.get(E).json()[0]["cents"] for c in ledgers] == [100, 101, 102, 103]
    other.headers["X-Money-Book"] = a.headers["X-Money-Book"]
    assert other.get(E).status_code == 404
    assert other.post(E, json=entry).status_code == 404
    for invalid in ("abc", "-1", "01", "1,2"):
        assert owner.get(E, headers={"X-Money-Book": invalid}).status_code == 400


def test_category_icons(ledgers):
    owner, a, _, other = ledgers
    url = "/api/categories"

    def put(c, name, icon):
        return c.put(url, json={"name": name, "icon": icon})

    assert owner.get(url).json() == []
    assert put(owner, " 露营 ", "star").json() == [{"name": "露营", "icon": "star"}]
    assert put(owner, "露营", "heart").json() == [{"name": "露营", "icon": "heart"}]
    assert a.get(url).json() == other.get(url).json() == []
    for name, icon in (("", "star"), ("长" * 33, "star"), ("a\nb", "star"), ("a", "A1")):
        assert put(owner, name, icon).status_code == 422
    assert put(owner, "露营", "").json() == []


def test_refund_and_review(ledgers):
    owner, a, b, _ = ledgers
    posted = post(a, E, dict(entry, kind="income", note="【待核对】线索"))
    rev = dict(entry, kind="sales_return", cents=100)
    post(a, E, rev)
    assert owner.post(E, json=rev).status_code == 422
    for kind in ["transfer", "expense", "refund"]:
        post(a, E, dict(entry, kind=kind))
    url = "/api/summary?year=2026"
    val = a.get(url).json()
    assert val["total"] == val["months"]["2026-12"]
    assert (val["total"]["net"], val["total"]["income"], val["total"]["review"]) == (
        0,
        1150,
        1,
    )
    assert b.get(url).json()["months"] == {}
    assert (
        a.put(
            E + "/" + str(posted["id"]),
            json=dict(entry, kind="income", version=1, note="线索"),
        ).status_code
        == 200
    )
    assert a.get(url).json()["total"]["review"] == 0
    assert a.get(E).json()[-1]["note"] == "线索"


def test_import(ledgers):
    owner, a, b, _ = ledgers

    def load(c, rev=None):
        return c.post(
            "/api/import?commit=" + ("true" if rev is not None else "false"),
            files={"file": ("bill.csv", (header + row).encode())},
            data={} if rev is None else {"revision": rev},
        )

    preview = load(a).json()
    assert load(b, preview["revision"]).status_code == 409
    for c in (owner, a, b):
        assert load(c, load(c).json()["revision"]).json()["added"] == 1
        assert load(c).json()["added"] == 0
        assert len(c.get(E).json()) == 1


def test_v2(tmp_path):
    with sqlite3.connect(tmp_path / "money.sqlite") as c:
        migrate(c, "test")
        c.execute(
            "INSERT INTO entries(user_id,time,kind,cents,merchant,category,note,source) VALUES(1,'2025-02-02T00:00:00','expense',151,'a','b','','manual')"
        )
    for _ in range(2):
        create_app(tmp_path)
        with sqlite3.connect(tmp_path / "money.sqlite") as c:
            assert c.execute("pragma user_version").fetchone() == (3,)
            assert c.execute(
                "select book_id,cents,version from entries"
            ).fetchall() == [(0, 151, 1)]
            assert c.execute("pragma foreign_key_check").fetchall() == []


def test_automation(ledgers):
    owner, a, _b, _ = ledgers
    post(a, E, entry)
    issued = post(
        owner,
        "/api/account/agents",
        {"password": PW, "month": "2026-12", "name": "本机测试"},
    )
    r = owner.get(
        "/api/agent/v1/entries", headers={"Authorization": "Bearer " + issued["token"]}
    )
    assert r.status_code == 200 and r.json()["entries"] == []


def test_scoped_preview_and_sales(ledgers):
    owner, a, b, _ = ledgers
    body = header + row.replace("支出", "退款").replace("餐饮,", "销售退款,ret1")

    def check(c, data, commit=False):
        return c.post(
            "/api/import",
            params={"commit": commit},
            files={"file": ("bill.csv", data.encode())},
        )

    assert check(a, body).json()["rows"][0]["kind"] == "sales_return"
    assert check(owner, body).status_code == 422
    for c in (a, b, owner):
        assert check(c, header + row, True).status_code == 409
    assert (
        check(
            a, body + body.splitlines(keepends=True)[1].replace("12.50", "3.15")
        ).status_code
        == 422
    )
    assert a.get("/api/account/agents").status_code == 403
