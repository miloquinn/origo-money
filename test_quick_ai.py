"""Synthetic account isolation and model/fallback checks. No network or production data."""

import sqlite3
from concurrent.futures import ThreadPoolExecutor

import httpx
import pytest
from fastapi import HTTPException

import quick_ai
import quick_capture
from test_accounts import ENTRIES, post
from test_quick_capture import SAMPLE, SETTINGS, connect

pytest_plugins = ("test_accounts",)
SCAN = "/api/quick/ai"
ACCEPT = "/api/quick/accept"
ORDER = "外卖 虚构咖啡店 进店\n商品到手 ¥13\n配送费 ¥5.50\n合计 ¥18.50"


def proposal(status="paid", amount="18.50", merchant="虚构咖啡店"):
    return quick_ai.Result(
        status=status, amount=amount, merchant=merchant, category="餐饮"
    )


@pytest.fixture
def ai(monkeypatch):
    calls = []

    def fake(text):
        calls.append(text)
        return proposal()

    for name, value in (
        ("USER", "1"),
        ("KEY", "fake"),
        ("URL", "https://example.invalid/chat"),
        ("MODEL", "mock"),
    ):
        monkeypatch.setenv("MONEY_QUICK_AI_" + name, value)
    monkeypatch.setattr(quick_ai, "extract", fake)
    return calls


@pytest.mark.parametrize(
    "line",
    [
        "待支付，剩余14:40",
        "去支付 ¥28.2",
        "未支付",
        "待付款",
        "去付款",
        "立即支付",
        "订单号 123456789 待支付",
        "待 支 付",
    ],
)
def test_pending_never_becomes_expense(account, ai, line):
    _, a, _ = account
    w = connect(a)
    r = post(w, SCAN, dict(SAMPLE, text=line + "\n" + SAMPLE["text"]))
    assert "未记账" in r["message"] and "approval" not in r
    assert len(ai) == 1 and a.get(ENTRIES).json() == []


def test_client_preview_does_not_leak_to_model(account, ai):
    _, a, _ = account
    w = connect(a)
    text = "待支付，剩余14:40\n去支付 ¥28.2\n闪购 虚构咖啡店\n实付 ¥19.8\n打包费¥3.5\n总优惠¥35.1 实付¥28.2\n订单号 123456789\n送至 隔离街道 13311112222\n备注 测试"
    response = post(w, SCAN, dict(SAMPLE, text=text))
    assert "待支付 ¥28.20" in response["message"] and len(ai) == 1
    assert all(t not in ai[0] for t in ("123456789", "隔离街道", "13311112222", "备注"))
    assert not a.get(ENTRIES).json()


def test_ai_scope_and_one_charge(account, pair, ai):
    a, b = pair
    w = connect(a)
    v = connect(b)
    assert a.get(SETTINGS).json()["ai"] and not b.get(SETTINGS).json()["ai"]
    assert a.post(SCAN, json=SAMPLE).status_code == 401
    assert (
        v.post(SCAN, json=dict(SAMPLE, text="待支付\n" + SAMPLE["text"])).status_code
        == 200
    )
    assert not ai and not b.get(ENTRIES).json()
    assert "已记" in post(w, SCAN, SAMPLE)["message"]
    assert "未重复" in post(w, SCAN, SAMPLE)["message"] and len(ai) == 1
    assert w.post(SCAN, json=dict(SAMPLE, request_id="different123")).status_code == 409
    assert len(a.get(ENTRIES).json()) == 1


@pytest.mark.parametrize(
    "extra",
    [
        "已退款",
        "订单号 123456789 已退款",
        "交易失败",
        "收款成功",
        "已取消",
        "订单号 123456789 支付中",
        "验证码",
        "转账",
        "已撤销",
        "交易关闭",
        "收入",
        "已退 ¥10",
        "收款到账",
    ],
)
def test_hard_stops(account, ai, extra):
    _, a, _ = account
    w = connect(a)
    r = w.post(SCAN, json=dict(SAMPLE, text=SAMPLE["text"] + "\n" + extra))
    assert r.status_code == 422 and not a.get(ENTRIES).json()


def test_review_is_scoped_atomic_and_no_second_model_call(account, pair, ai):
    a, b = pair
    w, v = connect(a), connect(b)
    data = post(w, SCAN, dict(SAMPLE, text=ORDER))
    code = {"approval": data["approval"]}
    assert not a.get(ENTRIES).json()
    assert v.post(ACCEPT, json=code).status_code == 409
    assert w.post(ACCEPT, json=dict(code, amount="1")).status_code == 422
    with ThreadPoolExecutor(2) as e:
        statuses = list(
            e.map(lambda _: w.post(ACCEPT, json=code).status_code, range(2))
        )
    assert sorted(statuses) == [200, 409] and len(ai) == 1
    assert len(a.get(ENTRIES).json()) == 1 and not b.get(ENTRIES).json()


def test_expired_and_revoked_review(account, ai, monkeypatch, tmp_path):
    _, a, _ = account
    w = connect(a)
    code = post(w, SCAN, dict(SAMPLE, text=ORDER))["approval"]
    stamp = quick_capture.now()
    monkeypatch.setattr(quick_capture, "now", lambda: stamp + 121)
    assert w.post(ACCEPT, json={"approval": code}).status_code == 409
    a.delete(SETTINGS)
    with sqlite3.connect(tmp_path / "money.sqlite") as c:
        assert not c.execute("select * from quick_reviews").fetchall()
    assert not a.get(ENTRIES).json()


@pytest.mark.parametrize(
    "amount,merchant",
    [
        ("2026", "虚构咖啡店"),
        ("18.51", "虚构咖啡店"),
        ("18.50", "不存在的商户"),
        ("0", "虚构咖啡店"),
    ],
)
def test_unsubstantiated_rejected(amount, merchant):
    text = SAMPLE["text"]
    with pytest.raises(HTTPException):
        quick_ai.decide(
            text, proposal(amount=amount, merchant=merchant), 1234567890, original=text
        )


def test_conflicting_amounts_cannot_autopost():
    text = SAMPLE["text"] + "\n合计 ¥38.00"
    item, message = quick_ai.decide(text, proposal(), 1234567890, original=text)
    assert item and message


def test_upstream_error_is_safe(monkeypatch):
    monkeypatch.setenv("MONEY_QUICK_AI_KEY", "test-only")
    monkeypatch.setenv("MONEY_QUICK_AI_MODEL", "test")
    monkeypatch.setenv("MONEY_QUICK_AI_URL", "https://invalid.invalid/")

    def failed(*args, **kwargs):
        raise httpx.ReadTimeout("private-ocr")

    monkeypatch.setattr(httpx.Client, "post", failed)
    with pytest.raises(HTTPException) as e:
        quick_ai.extract("not a real receipt")
    assert e.value.status_code == 503 and "private" not in e.value.detail


@pytest.mark.parametrize(
    "payload",
    [
        {"text": SAMPLE["text"]},
        {"text": SAMPLE["text"].splitlines(), "request_id": "ios-123,456 000"},
        {"text": SAMPLE["text"], "request_id": "ios-"},
    ],
)
def test_shortcut_text_transport_is_idempotent(account, ai, payload):
    _, app, _ = account
    w = connect(app)
    assert "已记" in post(w, SCAN, payload)["message"]
    assert "未重复" in post(w, SCAN, payload)["message"]
    assert len(ai) == 1 and len(app.get(ENTRIES).json()) == 1


@pytest.mark.parametrize(
    "payload", [{}, {"text": None}, {"text": [""]}, {"text": ""}, {"text": "   "}]
)
def test_missing_ocr_is_not_a_ledger_error(account, ai, payload):
    _, app, _ = account
    r = connect(app).post(SCAN, json=payload)
    assert r.status_code == 422 and "订单文字" in r.json()["message"]
    assert not ai and not app.get(ENTRIES).json()


def test_receipt_errors_are_specific_and_redacted(account, ai, caplog):
    _, app, _ = account
    w = connect(app)
    invalid = "sensitive: synthetic value"
    r = w.post(SCAN, json=dict(SAMPLE, request_id=invalid))
    assert r.status_code == 422 and "编号" in r.json()["message"]
    r = w.post(ACCEPT, json={"approval": invalid})
    assert r.status_code == 422 and "确认信息" in r.json()["message"]
    assert invalid not in caplog.text and not ai
