"""APNs push-to-start adapter for the payment Live Activity.

Synchronous and best effort: failures return False and never reach the ledger.
False can also mean "unknown" (for example a timeout), so callers must not retry it.
Logs carry only fixed text, HTTP status and Apple's reason, never tokens or amounts.
"""

import base64
import hashlib
import json
import logging
import os
import re
import threading
import time
from collections import OrderedDict
from importlib.util import find_spec
from pathlib import Path

import httpx
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature

BUNDLE = "xin.origo.money"
TOPIC = BUNDLE + ".push-type.liveactivity"
ORIGINS = {
    "sandbox": "https://api.sandbox.push.apple.com",
    "production": "https://api.push.apple.com",
}
EXPIRES = 12  # APNs drops an undelivered start after this many seconds.
STALE = 24
BUDGET = 2.0  # Hard limit for the caller, including DNS and every address tried.
TIMEOUT = httpx.Timeout(3.0, connect=2.0, pool=1.0).as_dict()
JWT_AGE = 50 * 60  # Apple requires a refresh every 20 to 60 minutes.
MAX_PAYLOAD = 4096
MAX_CENTS = 999_999_999_999  # Same limits as ledger.Entry.
MAX_MERCHANT = 120
MAX_CATEGORY = 32
MAX_SEEN = 2048

log = logging.getLogger(__name__)
# hpack logs raw headers at DEBUG, which hold the device token and provider JWT.
logging.getLogger("hpack").setLevel(logging.INFO)

_lock = threading.Lock()
_slots = threading.BoundedSemaphore(4)
_transports: dict[str, httpx.BaseTransport] = {}
_jwt: tuple[bytes, float, str] | None = None
_seen: OrderedDict[bytes, bool] = OrderedDict()


def _b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _json(value: dict) -> bytes:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode()


def _credentials(
    environment: str,
) -> tuple[str, str, bytes, ec.EllipticCurvePrivateKey]:
    if environment not in ORIGINS:
        raise ValueError("invalid environment")
    allowed = os.environ.get("MONEY_APNS_ENVIRONMENTS", "").strip()
    if allowed and environment not in [x.strip() for x in allowed.split(",")]:
        raise ValueError("environment not allowed")
    team = os.environ.get("MONEY_APNS_TEAM_ID", "").strip()
    key_id = os.environ.get("MONEY_APNS_KEY_ID", "").strip()
    if not all(re.fullmatch(r"[A-Z0-9]{10}", x) for x in (team, key_id)):
        raise ValueError("invalid key identifiers")
    path = Path(os.environ.get("MONEY_APNS_KEY_FILE", "").strip())
    if not path.is_file() or path.stat().st_size > 16_384:
        raise ValueError("invalid key file")
    pem = path.read_bytes()
    key = serialization.load_pem_private_key(pem, password=None)
    if not isinstance(key, ec.EllipticCurvePrivateKey) or not isinstance(
        key.curve, ec.SECP256R1
    ):
        raise ValueError("key must be EC P-256")  # noqa: TRY004
    return team, key_id, pem, key


def configured(environment: str) -> bool:
    """Whether this environment is allowed and has a usable key. No network."""
    try:
        _credentials(environment)
        return find_spec("h2") is not None
    except Exception:  # noqa: BLE001 - never raise or log request details
        return False


def _bearer(environment: str) -> str:
    global _jwt
    team, key_id, pem, key = _credentials(environment)
    identity = hashlib.sha256(f"{team}:{key_id}:".encode() + pem).digest()
    now = time.time()
    with _lock:
        if _jwt and _jwt[0] == identity and 0 <= now - _jwt[1] < JWT_AGE:
            return _jwt[2]
        head = _b64(_json({"alg": "ES256", "kid": key_id}))
        claims = _b64(_json({"iss": team, "iat": int(now)}))
        signed = f"{head}.{claims}"
        r, s = decode_dss_signature(
            key.sign(signed.encode(), ec.ECDSA(hashes.SHA256()))
        )
        token = f"{signed}.{_b64(r.to_bytes(32, 'big') + s.to_bytes(32, 'big'))}"
        _jwt = (identity, now, token)
        return token


def _clean(value: str, limit: int) -> str:
    if not isinstance(value, str):
        raise ValueError("invalid text")  # noqa: TRY004
    text = " ".join(re.sub(r"[\x00-\x1f\x7f-\x9f]", " ", value).split())
    if not text:
        raise ValueError("invalid text")
    return text[:limit]


def start_payload(
    *,
    route: str,
    entry_id: int,
    cents: int,
    merchant: str,
    category: str,
    now: int,
) -> dict:
    """Build the push-to-start body. Pure. Raises ValueError on invalid input."""
    if not isinstance(route, str) or not re.fullmatch(r"[0-9a-f]{32}", route):
        raise ValueError("invalid route")
    if type(entry_id) is not int or not 0 < entry_id < 2**63:
        raise ValueError("invalid entry id")
    if type(cents) is not int or not 0 < cents <= MAX_CENTS:
        raise ValueError("invalid cents")
    return {
        "aps": {
            "timestamp": now,
            "event": "start",
            "stale-date": now + STALE,
            "input-push-token": 1,
            "attributes-type": "PaymentActivity",
            "attributes": {"route": route, "entryID": entry_id},
            "content-state": {
                "phase": "recorded",
                "cents": cents,
                "merchant": _clean(merchant, MAX_MERCHANT),
                "category": _clean(category, MAX_CATEGORY),
            },
            # Apple requires an alert on start. Keep amount and merchant out of it.
            "alert": {"title": "记元", "body": "已记录一笔账目"},
        }
    }


def end_payload(*, now: int) -> dict:
    """End an activity and remove it at once. Pure."""
    return {"aps": {"timestamp": now, "event": "end", "dismissal-date": now - 60}}


def _new_transport() -> httpx.BaseTransport:
    # A bare transport skips httpx.Client's INFO log of the URL, proxies and redirects.
    return httpx.HTTPTransport(
        http1=False,
        http2=True,
        trust_env=False,
        retries=0,
        limits=httpx.Limits(max_connections=4, keepalive_expiry=30.0),
    )


def _transport(environment: str) -> httpx.BaseTransport:
    with _lock:
        if environment not in _transports:
            _transports[environment] = _new_transport()
        return _transports[environment]


def _reason(response: httpx.Response) -> str:
    try:
        body = b""
        for chunk in response.iter_bytes():
            body += chunk
            if len(body) > 4096:
                return "unknown"
        reason = json.loads(body)["reason"]
        return reason if re.fullmatch(r"[A-Za-z]{1,40}", reason) else "unknown"
    except Exception:  # noqa: BLE001 - never raise or log request details
        return "unknown"


def _send(token: str, environment: str, payload: dict, now: int) -> bool | None:
    """Send once. True: accepted. False: certainly not sent. None: unknown."""
    try:
        body = _json(payload)
        if len(body) > MAX_PAYLOAD:
            raise ValueError("payload too large")
        request = httpx.Request(
            "POST",
            f"{ORIGINS[environment]}/3/device/{token}",
            headers={
                "authorization": "bearer " + _bearer(environment),
                "apns-topic": TOPIC,
                "apns-push-type": "liveactivity",
                "apns-priority": "10",
                "apns-expiration": str(now + EXPIRES),
                "content-type": "application/json",
            },
            content=body,
            extensions={"timeout": TIMEOUT},
        )
        transport = _transport(environment)
    except Exception:  # noqa: BLE001 - never raise or log request details
        log.warning("APNs request could not be prepared")
        return False
    try:
        response = transport.handle_request(request)
    except (httpx.ConnectError, httpx.ConnectTimeout, httpx.PoolTimeout):
        log.warning("APNs connection failed")
        return False
    except Exception:  # noqa: BLE001 - never raise or log request details
        log.warning("APNs result unknown")
        return None
    try:
        status = response.status_code
        if status == 200:
            return True
        log.warning("APNs rejected status=%d reason=%s", status, _reason(response))
        return False if 400 <= status < 500 else None
    finally:
        try:
            response.close()
        except Exception:  # noqa: BLE001 - never raise or log request details
            log.warning("APNs response could not be closed")


def _deliver(
    token: str, environment: str, payload: dict, now: int, key: bytes | None = None
) -> bool:
    """Run one bounded send. A late result still settles the duplicate record."""
    if not _slots.acquire(blocking=False):
        log.warning("APNs sender busy")
        if key:
            _forget(key)
        return False
    result: list[bool | None] = []

    def work():
        try:
            result.append(_send(token, environment, payload, now))
            if key and result[0] is False:
                _forget(key)
            elif key and result[0]:
                with _lock:
                    if key in _seen:
                        _seen[key] = True
        finally:
            _slots.release()

    worker = threading.Thread(target=work, name="apns", daemon=True)
    try:
        worker.start()
    except RuntimeError:
        _slots.release()
        if key:
            _forget(key)
        return False
    worker.join(BUDGET)
    return bool(result and result[0])


def _claim(key: bytes) -> bool | None:
    """None when newly claimed, otherwise the outcome already known for it."""
    with _lock:
        if key in _seen:
            return _seen[key]
        _seen[key] = False
        if len(_seen) > MAX_SEEN:
            _seen.popitem(last=False)
        return None


def _forget(key: bytes) -> None:
    with _lock:
        _seen.pop(key, None)


def _ready(token: str, environment: str) -> bool:
    return (
        isinstance(token, str)
        and re.fullmatch(r"(?:[0-9a-fA-F]{2}){16,256}", token) is not None
        and configured(environment)
    )


def start(
    *,
    token: str,
    environment: str,
    route: str,
    entry_id: int,
    cents: int,
    merchant: str,
    category: str,
) -> bool:
    """Start one activity with a push-to-start token. True once APNs accepts it.

    A repeat for the same device and entry returns the first outcome without sending.
    That record is per process. Callers with several processes need their own.
    """
    try:
        if not _ready(token, environment):
            return False
        now = int(time.time())
        payload = start_payload(
            route=route,
            entry_id=entry_id,
            cents=cents,
            merchant=merchant,
            category=category,
            now=now,
        )
        key = hashlib.sha256(
            f"{environment}:{token.lower()}:{route}:{entry_id}".encode()
        ).digest()
        known = _claim(key)
        if known is not None:
            return known
        return _deliver(token, environment, payload, now, key)
    except Exception:  # noqa: BLE001 - never raise or log request details
        log.warning("APNs start failed")
        return False


def end(*, token: str, environment: str) -> bool:
    """End one activity. Needs that activity's update token, not push-to-start."""
    try:
        if not _ready(token, environment):
            return False
        now = int(time.time())
        return _deliver(token, environment, end_payload(now=now), now)
    except Exception:  # noqa: BLE001 - never raise or log request details
        log.warning("APNs end failed")
        return False
