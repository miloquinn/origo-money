"""Only synthetic accounts. No outbound notifications, no production databases."""

from concurrent.futures import ThreadPoolExecutor

import pytest

import payment_push
import quick_capture
from test_accounts import AUTH, ENTRIES, client, post

pytest_plugins = ("test_accounts",)

SETTINGS = "/api/account/quick"
EXCHANGE = "/api/quick/exchange"
CONFIRM = "/api/quick/confirm"
RECORD = "/api/quick/record"
SAMPLE = {
    "text": "支付成功\n商户：虚构咖啡店\n实付金额：¥18.50\n支付时间：2026-12-22 09:10:11",
    "request_id": "fake_123456",
}


def connect(app):
    guest = client(app.app)
    ticket = post(app, SETTINGS + "/pair", {})
    key = post(guest, EXCHANGE, ticket)["key"]
    assert guest.post(EXCHANGE, json=ticket).status_code == 401
    writer = client(app.app, key)
    assert writer.post(RECORD, json=SAMPLE).status_code == 401
    post(writer, CONFIRM, {})
    post(writer, CONFIRM, {})
    return writer


def test_pair_isolation_and_revoke(pair):
    a, b = pair
    w = connect(a)
    assert not b.get(SETTINGS).json()["route"]
    assert w.get(SETTINGS).status_code == w.get(ENTRIES).status_code == 401
    assert w.post("/api/shortcut", json=SAMPLE).status_code == 401
    assert a.post(RECORD, json=SAMPLE).status_code == 401
    for headers in (
        {"x-money-book": "1"},
        {"x-money-web": "1"},
        {"origin": "https://example.org"},
    ):
        assert w.post(RECORD, json=SAMPLE, headers=headers).status_code == 403
    assert w.post(RECORD, json=dict(SAMPLE, device_id="8")).status_code == 422
    assert "已记" in post(w, RECORD, SAMPLE)["message"]
    (row,) = a.get(ENTRIES).json()
    assert row["source"] == "shortcut" and row["cents"] == 1850 and row["device"]
    state = a.get(SETTINGS).json()
    assert state["latest"] == row["id"]
    data = {"route": state["route"], "entry_id": str(row["id"])}
    assert post(a, SETTINGS + "/open", data) == {"id": row["id"]}
    assert b.post(SETTINGS + "/open", json=data).status_code == 404
    assert (
        a.post(SETTINGS + "/open", json=dict(data, entry_id=99999)).status_code == 404
    )
    assert not b.get(ENTRIES).json()
    assert a.delete(SETTINGS).status_code == 200
    assert w.post(RECORD, json=SAMPLE).status_code == 401


def test_expiration_and_replacement(account, monkeypatch):
    app, a, _ = account
    w = connect(a)
    ticket = post(a, SETTINGS + "/pair", {})
    before = quick_capture.now()
    with monkeypatch.context() as m:
        m.setattr(quick_capture, "now", lambda: before + 181)
        assert client(app).post(EXCHANGE, json=ticket).status_code == 401
    assert w.post(CONFIRM, json={}).status_code == 200
    new = connect(a)
    assert w.post(RECORD, json=SAMPLE).status_code == 401
    assert a.post(AUTH + "logout", json={}).status_code == 200
    assert new.post(RECORD, json=SAMPLE).status_code == 401


def test_hot_path_is_idempotent_and_exactly_one_push(account, monkeypatch):
    _, a, _ = account
    w = connect(a)
    route = a.get(SETTINGS).json()["route"]
    push = {"route": route, "environment": "sandbox", "push_token": "fa" * 70}
    monkeypatch.setattr(payment_push, "configured", lambda env: True)
    assert post(a, SETTINGS + "/push", push)["live"]
    calls = []

    def notify(**kw):
        assert len(a.get(ENTRIES).json()) == 1
        calls.append(kw)
        return True

    monkeypatch.setattr(payment_push, "start", notify)
    with ThreadPoolExecutor(max_workers=4) as pool:
        results = list(pool.map(lambda _: post(w, RECORD, SAMPLE)["message"], range(4)))
    assert results.count("") == 1
    (item,) = a.get(ENTRIES).json()
    assert (
        len(calls) == 1
        and calls[0]["entry_id"] == item["id"]
        and calls[0]["route"] == route
    )
    assert (
        w.post(RECORD, json=dict(SAMPLE, request_id="fake_654321")).status_code == 409
    )
    assert len(calls) == 1


def test_provider_error_after_commit(account, monkeypatch):
    _, a, _ = account
    w = connect(a)
    route = a.get(SETTINGS).json()["route"]
    post(
        a,
        SETTINGS + "/push",
        {"route": route, "environment": "sandbox", "push_token": "ab" * 80},
    )

    def fail(**kwargs):
        raise TimeoutError

    monkeypatch.setattr(payment_push, "start", fail)
    assert "18.50" in post(w, RECORD, SAMPLE)["message"]
    assert "未重复" in post(w, RECORD, SAMPLE)["message"]
    assert len(a.get(ENTRIES).json()) == 1


@pytest.mark.parametrize(
    "bad",
    [
        "退款记录",
        "已退0.57",
        "支付失败",
        "支付成功",
        "交易处理中",
        "聊天记录",
        "取消支付",
    ],
)
def test_uncertain_never_writes(account, bad):
    _, a, _ = account
    w = connect(a)
    r = w.post(RECORD, json=dict(SAMPLE, text=SAMPLE["text"] + "\n" + bad))
    assert r.status_code == 422 and not a.get(ENTRIES).json()


def test_partial_refund_and_untrusted_success_text(account):
    _, a, _ = account
    w = connect(a)
    text = (
        "示例设备\n−2.00\n退款记录\n已退款￥0.57\n2026年3月8日 02:33:55\n"
        "当前状态 已退款(¥0.57)\n支付时间 2026年3月7日 19:36:20"
    )
    refund = w.post(RECORD, json=dict(SAMPLE, text=text))
    assert refund.status_code == 422
    assert "付款 ¥2.00，已退 ¥0.57，净支出 ¥1.43" in refund.json()["message"]
    for raw in ("对方说已" + SAMPLE["text"], SAMPLE["text"] + "\n按住说话"):
        assert w.post(RECORD, json=dict(SAMPLE, text=raw)).status_code == 422
    assert not a.get(ENTRIES).json()
    assert (
        "18.50"
        in post(w, RECORD, dict(SAMPLE, text="当前状态：" + SAMPLE["text"]))["message"]
    )


@pytest.mark.parametrize(
    "text",
    [
        "交易成功\n交易对方：虚构店\n收支类型：收入\n+¥88.00",
        "交易成功\n交易对方：虚构店\n＋￥88.00",
        "付款成功\n商户：虚构店\n实付金额：¥1 280.00",
        "支付成功\n商户：虚构店\n实付金额：1\u202f280.00",
        "支付成功\n商户：虚构店\n¥1 280.00",
        "付款成功\n商户：虚构店\n实付金额：¥18.50\n交易单号 123456789\n交易单号 223456789",
    ],
)
def test_income_and_split_amounts(account, text):
    _, a, _ = account
    w = connect(a)
    assert w.post(RECORD, json=dict(SAMPLE, text=text)).status_code == 422
    assert not a.get(ENTRIES).json()


def test_order_number_is_scoped_and_idempotent_across_connections(pair):
    a, b = pair
    original = dict(SAMPLE, text=SAMPLE["text"] + "\n交易单号 23456789987654321")
    writer = connect(a)
    assert "已记" in post(writer, RECORD, original)["message"]
    assert "未重复" in post(writer, RECORD, original)["message"]
    other = dict(
        original, request_id="fake_2nd", text=original["text"].replace("09:10", "13:17")
    )
    assert connect(a).post(RECORD, json=other).status_code == 409
    assert "已记" in post(connect(b), RECORD, other)["message"]
    assert len(a.get(ENTRIES).json()) == 1


def test_takeaway_preview_is_expiring_and_bound(account, monkeypatch):
    _, a, _ = account
    w = connect(a)
    row = dict(
        SAMPLE, text="外卖 示例店 进店\n商品总价 ¥16\n合计 ¥11.50", takeaway="preview"
    )
    reply = post(w, RECORD, row)
    assert "¥11.50" in reply["message"] and not a.get(ENTRIES).json()
    change = dict(row, takeaway=reply["approval"])
    for edited in (
        dict(change, request_id="other_001"),
        dict(change, text=row["text"].replace("11.50", "15.00")),
    ):
        assert w.post(RECORD, json=edited).status_code == 409
    t = quick_capture.now()
    with monkeypatch.context() as m:
        m.setattr(quick_capture, "now", lambda: t + 125)
        assert w.post(RECORD, json=change).status_code == 409
    assert not a.get(ENTRIES).json()
    assert "已记" in post(w, RECORD, change)["message"]
    assert "未重复" in post(w, RECORD, change)["message"]
    assert len(a.get(ENTRIES).json()) == 1
