import base64
import json
import logging
import threading
import time

import httpx
import pytest
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec, rsa
from cryptography.hazmat.primitives.asymmetric.utils import encode_dss_signature

import payment_push as push

TOKEN = "ab" * 80
ROUTE = "0123456789abcdef" * 2
ENTRY = {
    "route": ROUTE,
    "entry_id": 42,
    "cents": 1850,
    "merchant": "测试咖啡馆",
    "category": "餐饮",
}
START = {"token": TOKEN, "environment": "sandbox", **ENTRY}


def pem(key):
    return key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    )


@pytest.fixture
def key(tmp_path, monkeypatch):
    value = ec.generate_private_key(ec.SECP256R1())
    path = tmp_path / "key.p8"
    path.write_bytes(pem(value))
    monkeypatch.setenv("MONEY_APNS_TEAM_ID", "TEAM123456")
    monkeypatch.setenv("MONEY_APNS_KEY_ID", "KEY1234567")
    monkeypatch.setenv("MONEY_APNS_KEY_FILE", str(path))
    monkeypatch.delenv("MONEY_APNS_ENVIRONMENTS", raising=False)
    monkeypatch.setattr(push, "find_spec", lambda name: object())
    return value


@pytest.fixture(autouse=True)
def apns(monkeypatch):
    """Replace the only network exit, so no test can reach Apple."""

    class Apns:
        def __init__(self):
            self.requests = []
            self.reply = lambda request: httpx.Response(200)

        def handle(self, request):
            self.requests.append(request)
            return self.reply(request)

    fake = Apns()
    monkeypatch.setattr(
        push, "_new_transport", lambda: httpx.MockTransport(fake.handle)
    )
    monkeypatch.setattr(push, "_transports", {})
    monkeypatch.setattr(push, "_jwt", None)
    monkeypatch.setattr(push, "_seen", type(push._seen)())
    monkeypatch.setattr(push, "_slots", threading.BoundedSemaphore(4))
    return fake


def decode(part):
    return base64.urlsafe_b64decode(part + "=" * (-len(part) % 4))


def test_start_payload():
    aps = push.start_payload(**ENTRY, now=1000)["aps"]
    assert aps == {
        "timestamp": 1000,
        "event": "start",
        "stale-date": 1024,
        "input-push-token": 1,
        "attributes-type": "PaymentActivity",
        "attributes": {"route": ROUTE, "entryID": 42},
        "content-state": {
            "phase": "recorded",
            "cents": 1850,
            "merchant": "测试咖啡馆",
            "category": "餐饮",
        },
        "alert": {"title": "记元", "body": "已记录一笔账目"},
    }


def test_payload_is_bounded():
    entry = {**ENTRY, "merchant": "\n😀\x00" + '"😀' * 5000, "category": "\\" * 5000}
    payload = push.start_payload(**entry, now=int(time.time()))
    state = payload["aps"]["content-state"]
    assert len(state["merchant"]) == push.MAX_MERCHANT
    assert len(state["category"]) == push.MAX_CATEGORY
    assert state["merchant"].startswith('😀 "')
    assert len(push._json(payload)) < push.MAX_PAYLOAD


@pytest.mark.parametrize(
    "change",
    [
        {"route": ROUTE.upper()},
        {"route": ROUTE + "\n"},
        {"route": None},
        {"entry_id": True},
        {"entry_id": 0},
        {"cents": 18.5},
        {"cents": -1},
        {"cents": push.MAX_CENTS + 1},
        {"merchant": " \n"},
        {"category": None},
    ],
)
def test_invalid_entry(key, apns, change):
    with pytest.raises(ValueError):
        push.start_payload(**{**ENTRY, **change}, now=1)
    assert push.start(**{**START, **change}) is False
    assert not apns.requests


@pytest.mark.parametrize(
    "token", ["", "ab" * 15, "zz" * 32, TOKEN + "/", TOKEN + "\n", None]
)
def test_invalid_token(key, apns, token):
    assert push.start(**{**START, "token": token}) is False
    assert push.end(token=token, environment="sandbox") is False
    assert not apns.requests


@pytest.mark.parametrize(
    "environment,host",
    [
        ("sandbox", "api.sandbox.push.apple.com"),
        ("production", "api.push.apple.com"),
    ],
)
def test_request(key, apns, environment, host):
    before = int(time.time())
    assert push.start(**{**START, "environment": environment}) is True
    (request,) = apns.requests
    assert request.method == "POST"
    assert request.url.host == host
    assert request.url.path == "/3/device/" + TOKEN
    headers = request.headers
    assert headers["apns-topic"] == "xin.origo.money.push-type.liveactivity"
    assert headers["apns-push-type"] == "liveactivity"
    assert headers["apns-priority"] == "10"
    assert before + push.EXPIRES <= int(headers["apns-expiration"]) <= time.time() + push.EXPIRES
    assert request.extensions["timeout"] == push.TIMEOUT
    assert json.loads(request.content)["aps"]["event"] == "start"

    scheme, jwt = headers["authorization"].split()
    head, claims, signature = jwt.split(".")
    assert scheme == "bearer"
    assert json.loads(decode(head)) == {"alg": "ES256", "kid": "KEY1234567"}
    claims_value = json.loads(decode(claims))
    assert claims_value["iss"] == "TEAM123456"
    assert before <= claims_value["iat"] <= time.time()
    raw = decode(signature)
    assert len(raw) == 64
    der = encode_dss_signature(
        int.from_bytes(raw[:32], "big"), int.from_bytes(raw[32:], "big")
    )
    key.public_key().verify(der, f"{head}.{claims}".encode(), ec.ECDSA(hashes.SHA256()))


def test_configured(key, monkeypatch, tmp_path):
    assert push.configured("sandbox") and push.configured("production")
    assert not push.configured("prod") and not push.configured(None)
    monkeypatch.setenv("MONEY_APNS_ENVIRONMENTS", " sandbox ,")
    assert push.configured("sandbox") and not push.configured("production")
    monkeypatch.setenv("MONEY_APNS_ENVIRONMENTS", "prod")
    assert not push.configured("sandbox") and not push.configured("production")
    monkeypatch.setenv("MONEY_APNS_ENVIRONMENTS", "")
    assert push.configured("production")
    monkeypatch.setattr(push, "find_spec", lambda name: None)
    assert not push.configured("production")


@pytest.mark.parametrize("name", ["TEAM_ID", "KEY_ID", "KEY_FILE"])
@pytest.mark.parametrize("value", [None, "", "bad"])
def test_missing_configuration(key, apns, monkeypatch, name, value):
    if value is None:
        monkeypatch.delenv("MONEY_APNS_" + name)
    else:
        monkeypatch.setenv("MONEY_APNS_" + name, value)
    assert not push.configured("sandbox")
    assert push.start(**START) is False
    assert not apns.requests


def test_wrong_keys(key, monkeypatch, tmp_path):
    path = tmp_path / "other.p8"
    monkeypatch.setenv("MONEY_APNS_KEY_FILE", str(path))
    for content in [
        b"not a key",
        pem(ec.generate_private_key(ec.SECP384R1())),
        pem(rsa.generate_private_key(public_exponent=65537, key_size=2048)),
    ]:
        path.write_bytes(content)
        assert not push.configured("sandbox")


def test_disallowed_environment_is_never_sent(key, apns, monkeypatch):
    monkeypatch.setenv("MONEY_APNS_ENVIRONMENTS", "sandbox")
    assert push.start(**{**START, "environment": "production"}) is False
    assert not apns.requests


def test_bad_token_never_tries_other_environment(key, apns):
    apns.reply = lambda request: httpx.Response(400, json={"reason": "BadDeviceToken"})
    assert push.start(**START) is False
    assert [x.url.host for x in apns.requests] == ["api.sandbox.push.apple.com"]


def test_jwt_reuse_and_refresh(key, apns, monkeypatch, tmp_path):
    clock = [1_800_000_000.0]
    monkeypatch.setattr(push.time, "time", lambda: clock[0])
    first = push._bearer("sandbox")
    clock[0] += push.JWT_AGE - 1
    assert push._bearer("production") == first
    clock[0] += 1
    second = push._bearer("sandbox")
    assert second != first
    path = tmp_path / "rotated.p8"
    path.write_bytes(pem(ec.generate_private_key(ec.SECP256R1())))
    monkeypatch.setenv("MONEY_APNS_KEY_FILE", str(path))
    assert push._bearer("sandbox") != second


def test_duplicate_is_sent_once(key, apns):
    assert push.start(**START) is True
    assert push.start(**START) is True
    assert len(apns.requests) == 1
    assert push.start(**{**START, "entry_id": 43}) is True
    assert push.start(**{**START, "token": "cd" * 80}) is True
    assert len(apns.requests) == 3


@pytest.mark.parametrize(
    "failure,sent",
    [
        (httpx.ConnectError("x"), 2),
        (httpx.ConnectTimeout("x"), 2),
        (httpx.ReadTimeout("x"), 1),
        (httpx.RemoteProtocolError("x"), 1),
        (RuntimeError("x"), 1),
        (400, 2),
        (410, 2),
        (302, 1),
        (503, 1),
    ],
)
def test_failure_returns_false(key, apns, failure, sent):
    """Unknown outcomes stay claimed, so a repeated call cannot send twice."""

    def reply(request):
        if isinstance(failure, Exception):
            raise failure
        return httpx.Response(failure, content=b"not json")

    apns.reply = reply
    assert push.start(**START) is False
    assert len(apns.requests) == 1  # No automatic retry.
    assert push.start(**START) is False
    assert len(apns.requests) == sent


def test_slow_network_is_bounded(key, apns, monkeypatch):
    release = threading.Event()

    def reply(request):
        release.wait(5)
        return httpx.Response(200)

    apns.reply = reply
    monkeypatch.setattr(push, "BUDGET", 0.05)
    monkeypatch.setattr(push, "_slots", threading.BoundedSemaphore(1))
    began = time.monotonic()
    assert push.start(**START) is False
    assert push.start(**START) is False
    assert push.start(**{**START, "entry_id": 43}) is False  # Sender is busy.
    assert time.monotonic() - began < 2
    assert len(apns.requests) == 1
    release.set()
    for thread in threading.enumerate():
        if thread.name == "apns":
            thread.join(5)
    assert push.start(**START) is True  # The late success was recorded.
    assert len(apns.requests) == 1


def test_end(key, apns):
    assert push.end(token=TOKEN, environment="sandbox") is True
    (request,) = apns.requests
    aps = json.loads(request.content)["aps"]
    assert aps["event"] == "end"
    assert aps["dismissal-date"] < aps["timestamp"]
    assert set(aps) == {"timestamp", "event", "dismissal-date"}


def test_logs_hold_no_private_data(key, apns, caplog):
    caplog.set_level(logging.DEBUG)

    def leak(request):
        raise httpx.ReadError(f"{request.url} {request.headers} {request.content}")

    replies = [
        lambda request: httpx.Response(200),
        lambda request: httpx.Response(400, json={"reason": "BadDeviceToken"}),
        lambda request: httpx.Response(400, json={"reason": f"{TOKEN} 1850"}),
        leak,
    ]
    for index, reply in enumerate(replies):
        apns.reply = reply
        push.start(**{**START, "entry_id": 9000 + index})
    push.start(**{**START, "merchant": "\ud800"})
    logging.getLogger("hpack.hpack").debug("Adding %s", TOKEN)
    assert "reason=BadDeviceToken" in caplog.text
    jwt = apns.requests[0].headers["authorization"].split()[1]
    for secret in [
        TOKEN,
        ROUTE,
        "1850",
        "测试咖啡馆",
        "餐饮",
        jwt,
        "TEAM123456",
        "PRIVATE",
    ]:
        assert secret not in caplog.text
