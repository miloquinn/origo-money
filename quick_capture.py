"""Restricted iPhone receipt ingestion. No app login token in Apple Shortcuts."""

import hmac
import json
import logging
import re
import secrets
from datetime import datetime
from typing import Literal
from zoneinfo import ZoneInfo

from fastapi import APIRouter, HTTPException, Request
from pydantic import BaseModel, ConfigDict, Field, field_validator

import payment_push
import quick_ai
import quick_takeaway
from accounts import digest, now, token, web
from ledger import Entry

PUBLIC_POSTS = frozenset(
    {
        "/api/quick/exchange",
        "/api/quick/confirm",
        "/api/quick/record",
        "/api/quick/ai",
        "/api/quick/accept",
    }
)
PAIR_SECONDS = 180
RECONNECT = "请到记元的快捷指令设置中重新连接"


def initialize(c):
    # Only the device session can start pairing. Logging out invalidates both keys.
    c.execute("""CREATE TABLE IF NOT EXISTS quick_pending(
        sid INTEGER PRIMARY KEY REFERENCES sessions(id) ON DELETE CASCADE,
        ticket_hash TEXT UNIQUE, pending_hash TEXT UNIQUE, expires INTEGER NOT NULL)""")
    c.execute("""CREATE TABLE IF NOT EXISTS quick_links(
        sid INTEGER PRIMARY KEY REFERENCES sessions(id) ON DELETE CASCADE,
        key_hash TEXT NOT NULL UNIQUE, route TEXT NOT NULL UNIQUE,
        environment TEXT NOT NULL DEFAULT '', push_token TEXT NOT NULL DEFAULT '')""")
    c.execute("""CREATE TABLE IF NOT EXISTS quick_reviews(
        approval_hash TEXT PRIMARY KEY, sid INTEGER NOT NULL REFERENCES quick_links(sid) ON DELETE CASCADE,
        expires INTEGER NOT NULL, receipt TEXT UNIQUE NOT NULL, entry TEXT NOT NULL, orders TEXT NOT NULL)""")
    c.execute("DELETE FROM quick_reviews WHERE expires<=?", (now(),))
    c.execute("""CREATE TABLE IF NOT EXISTS quick_orders(
        order_hash TEXT PRIMARY KEY, entry_id INTEGER NOT NULL
        REFERENCES entries(id) ON DELETE CASCADE)""")


def _orders(text, user):
    # Order IDs never go into a ledger, a log or a push. A second Back Tap
    # may be much later and have a fresh request ID, or be from another phone.
    hashes = []
    for label in (
        "交易单号|交易订单号|支付订单号|交易流水号|订单编号|(?<!商家)订单号",
        "商户单号|商家订单号",
    ):
        found = set(
            re.findall(
                rf"(?:{label})\s*[:：]?\s*([A-Za-z0-9_-]{{8,96}})(?![A-Za-z0-9_-])",
                text,
            )
        )
        if len(found) > 1:
            raise HTTPException(422, "有多个订单，请在记元核对")
        for number in found:
            hashes.append(digest(f"quick-order/{user}/{number}"))
    return set(hashes)


def is_shortcut(r):
    return r.method == "POST" and r.url.path in PUBLIC_POSTS


def guard(accounts, r):
    # Called for these exact native endpoints only, not the management API.
    if web(r) or r.headers.get("origin") or "x-money-book" in r.headers:
        raise HTTPException(403, "请从本机快捷指令运行")
    if int(r.headers.get("content-length", "0")) > 32768:
        raise HTTPException(413, "请只提交付款页文字")
    if r.url.path.endswith("/exchange"):
        ip = r.client.host if r.client else "local"
        if ip in ("127.0.0.1", "::1"):
            ip = r.headers.get("x-forwarded-for", ip).split(",")[-1].strip()
        accounts.limits.take(("quick-issue", ip), 20, 60)
    elif not re.fullmatch(r"jyq_[A-Za-z0-9_-]{43}", token(r)):
        raise HTTPException(401, RECONNECT)
    if not r.headers.get("content-length"):
        raise HTTPException(411, "请提交完整的快记请求")


class Body(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Exchange(Body):
    ticket: str = Field(pattern=r"^JY1\.[A-Za-z0-9_-]{43}$")


class Binding(Body):
    route: str = Field(pattern=r"^[a-f0-9]{32}$")


class Tap(Binding):
    entry_id: int = Field(ge=1, lt=2**63)


class Push(Binding):
    environment: Literal["sandbox", "production"]
    push_token: str = Field(pattern=r"^(?:[a-f0-9]{2}){16,512}$|^$")


class Scan(Body):
    text: str = Field(min_length=2, max_length=4000)
    request_id: str | None = Field(default=None, pattern=r"^[a-zA-Z0-9_-]{6,100}$")

    @field_validator("text", mode="before")
    @classmethod
    def text_lines(cls, value):
        # Shortcuts can coerce the result of a text action to a list.
        if isinstance(value, list) and all(isinstance(t, str) for t in value):
            value = "\n".join(value)
        return value.strip() if isinstance(value, str) else value

    @field_validator("request_id", mode="before")
    @classmethod
    def legacy_id(cls, value):
        # Older templates concatenated six localized random numbers.
        if (
            isinstance(value, str)
            and len(value) <= 128
            and re.fullmatch(r"ios-[\d.,，\s\u202f]*", value)
        ):
            digits = re.sub(r"[^\d]", "", value[4:])
            return "ios-" + digits if re.fullmatch("[0-9]{6,90}", digits) else None
        return value


def invalid_message(request, exc):
    # Do not log error inputs, OCR, user identifiers, receipt ids or credentials.
    fields = {e["loc"][1] for e in exc.errors() if len(e["loc"]) > 1}
    reason = "format"
    message = "快记请求格式不正确，未记账，请更新「记元快记」"
    if "text" in fields:
        reason = "text"
        message = "未收到有效订单文字，未记账。请替换新版「记元快记」"
    elif "request_id" in fields:
        reason = "request_id"
        message = "快记请求编号无效，未记账。请替换新版「记元快记」"
    elif "approval" in fields:
        reason = "approval"
        message = "确认信息不完整，未记账。请重新轻点背面"
    logging.getLogger("uvicorn.error").warning(
        "quick validation failed: %s %s", request.url.path, reason
    )
    return message


class Accept(Body):
    approval: str = Field(pattern=r"^qa_[0-9a-f]{64}$")


class Receipt(Body):
    text: str = Field(min_length=2, max_length=4000)
    request_id: str = Field(pattern=r"^[a-zA-Z0-9_-]{6,100}$")
    takeaway: str = Field(
        default="", pattern=r"^(?:preview|[0-9]{10}[.][0-9a-f]{64})?$"
    )


def _session(c, accounts, r):
    if web(r) or r.headers.get("origin") or "x-money-book" in r.headers:
        raise HTTPException(403, "请在记元 App 内操作")
    u = accounts.identity(c, r)
    if not u["sid"] or not u["username"]:
        raise HTTPException(403, "请先登录记元")
    return u["sid"]


def _linked(c, key):
    row = c.execute(
        """SELECT q.*,s.user_id,s.device_id FROM quick_links q
        JOIN sessions s ON s.id=q.sid JOIN users u ON u.id=s.user_id
        JOIN device_names d ON d.id=s.device_id AND d.user_id=u.id
        WHERE q.key_hash=? AND s.expires_at>? AND u.disabled=0""",
        (key, now()),
    ).fetchone()
    if not row:
        raise HTTPException(401, RECONNECT)
    return row


def _status(c, sid):
    row = c.execute(
        "SELECT q.*,s.user_id FROM quick_links q JOIN sessions s ON s.id=q.sid WHERE q.sid=?",
        (sid,),
    ).fetchone()
    last = (
        c.execute(
            """SELECT id FROM entries WHERE user_id=(SELECT user_id FROM sessions WHERE id=?)
                 AND book_id=0 AND deleted=0 AND receipt GLOB ?
                 ORDER BY id DESC LIMIT 1""",
            (sid, "quick:" + row["route"] + ":*"),
        ).fetchone()
        if row
        else None
    )
    return {
        "ai": bool(row and quick_ai.enabled(row["user_id"])),
        "latest": last["id"] if last else None,
        "route": row["route"] if row else "",
        "live": bool(
            row and row["push_token"] and payment_push.configured(row["environment"])
        ),
    }


def attach(app, accounts, recognize, save):
    router = APIRouter(prefix="/api")
    approval_key = secrets.token_bytes(32)

    def order_confirmation(receipt, text, stamp):
        signed = f"{receipt}\n{stamp}\n{text}".encode()
        return f"{stamp}." + hmac.digest(approval_key, signed, "sha256").hex()

    @router.post("/account/quick/pair")
    def pair(request: Request):
        with accounts.db(True) as c:
            sid = _session(c, accounts, request)
            accounts.limits.take(("quick-pair", sid), 8, 60)
            ticket = "JY1." + secrets.token_urlsafe(32)
            c.execute(
                "DELETE FROM quick_pending WHERE expires<=? OR sid=?", (now(), sid)
            )
            c.execute(
                "INSERT INTO quick_pending(sid,ticket_hash,expires) VALUES(?,?,?)",
                (sid, digest(ticket), now() + PAIR_SECONDS),
            )
            return {"ticket": ticket}

    @router.post("/quick/exchange")
    def exchange(body: Exchange):
        with accounts.db(True) as c:
            key = "jyq_" + secrets.token_urlsafe(32)
            changed = c.execute(
                """UPDATE quick_pending SET ticket_hash=NULL,pending_hash=?
                WHERE ticket_hash=? AND expires>? AND sid IN
                (SELECT s.id FROM sessions s JOIN users u ON s.user_id=u.id
                 WHERE s.expires_at>? AND u.disabled=0)""",
                (digest(key), digest(body.ticket), now(), now()),
            )
            if not changed.rowcount:
                raise HTTPException(401, "连接请求已失效，请在记元重试")
            return {"key": key}

    @router.post("/quick/confirm")
    def confirm(request: Request):
        # Activate only after Shortcuts reads the newly written key back.
        key = digest(token(request))
        with accounts.db(True) as c:
            row = c.execute(
                "SELECT sid FROM quick_pending WHERE pending_hash=? AND expires>?",
                (key, now()),
            ).fetchone()
            if row:
                sid = row["sid"]
                c.execute("DELETE FROM quick_pending WHERE sid=?", (sid,))
                c.execute(
                    """DELETE FROM quick_links WHERE sid IN (
                    SELECT s.id FROM sessions s JOIN sessions current
                      ON s.device_id=current.device_id AND s.user_id=current.user_id
                    WHERE current.id=?)""",
                    (sid,),
                )
                c.execute(
                    "INSERT INTO quick_links(sid,key_hash,route) VALUES(?,?,?)",
                    (sid, key, secrets.token_hex(16)),
                )
            _linked(c, key)
        return {"message": "已连接，请回到记元设置轻点背面"}

    @router.get("/account/quick")
    def status(request: Request):
        with accounts.db() as c:
            return _status(c, _session(c, accounts, request))

    @router.post("/account/quick/open")
    def verify_entry(request: Request, body: Tap):
        # Links are untrusted input. The current session must own this exact receipt.
        with accounts.db() as c:
            sid = _session(c, accounts, request)
            if not c.execute(
                """SELECT 1 FROM quick_links q JOIN sessions s ON s.id=q.sid
                  JOIN entries e ON e.user_id=s.user_id AND e.book_id=0 AND e.deleted=0
                  WHERE q.sid=? AND q.route=? AND e.id=? AND e.receipt GLOB ?""",
                (sid, body.route, body.entry_id, "quick:" + body.route + ":*"),
            ).fetchone():
                raise HTTPException(404, "这笔快记已失效或已删除")
            return {"id": body.entry_id}

    @router.delete("/account/quick")
    def revoke(request: Request):
        with accounts.db(True) as c:
            sid = _session(c, accounts, request)
            c.execute("DELETE FROM quick_pending WHERE sid=?", (sid,))
            c.execute("DELETE FROM quick_links WHERE sid=?", (sid,))
        return {"route": "", "live": False}

    @router.post("/account/quick/push")
    def register(request: Request, body: Push):
        with accounts.db(True) as c:
            sid = _session(c, accounts, request)
            if body.push_token:
                c.execute(
                    "UPDATE quick_links SET push_token='' WHERE push_token=? AND sid<>?",
                    (body.push_token, sid),
                )
            if not c.execute(
                """UPDATE quick_links SET environment=?,push_token=?
                    WHERE sid=? AND route=?""",
                (body.environment, body.push_token, sid, body.route),
            ).rowcount:
                raise HTTPException(409, RECONNECT)
            return _status(c, sid)

    @router.post("/quick/ai")
    def scan(request: Request, body: Scan):
        key = digest(token(request))
        with accounts.db() as c:
            link = _linked(c, key)
            uid = link["user_id"]
            # Same device + exact OCR in this minute is a retry. The ledger
            # still checks adjacent minutes and different captures by amount.
            request_id = body.request_id or "tap-" + digest(
                f"{key}/{now() // 60}/{body.text}"
            )
            receipt = "quick:" + link["route"] + ":" + request_id
            if c.execute(
                "SELECT 1 FROM entries WHERE user_id=? AND receipt=?", (uid, receipt)
            ).fetchone():
                return {"message": "这次请求已处理，未重复记账"}
            use_ai = quick_ai.enabled(uid)
        if not use_ai:
            if quick_ai.PENDING.search(re.sub(r"\s+", "", body.text)):
                return {"message": "待支付，未记账。付完再轻点背面"}

            # Existing paired accounts without model access retain receipt support.
            return record(request, Receipt(text=body.text, request_id=request_id))
        accounts.limits.take(("quick-ai", uid), 10, 60)
        orders = _orders(body.text, uid)
        text = quick_ai.clean(body.text)
        if not re.search(r"\d", text) or not re.search(
            r"付|交易|订单|商家|商品|合计|外卖|闪购|退款|扣款|消费|支出|收款方|收银|总价",
            text,
        ):
            raise HTTPException(422, "没有付款信息，未记账")
        if "退款" in body.text or "退回" in body.text:
            payment(
                body.text
            )  # Always raises; includes original, refund & net if known.
        log = logging.getLogger("uvicorn.error")
        log.info("quick model start")
        result = quick_ai.extract(text)
        log.info("quick model complete")
        issued = now()
        item, message = quick_ai.decide(text, result, issued, original=body.text)
        if item is None:
            return {"message": message}
        if not message:
            return commit(key, receipt, item, orders)
        code = "qa_" + secrets.token_hex(32)
        with accounts.db(True) as c:
            current = _linked(c, key)
            c.execute("DELETE FROM quick_reviews WHERE expires<=?", (now(),))
            c.execute(
                """INSERT INTO quick_reviews(approval_hash,sid,expires,receipt,entry,orders)
                VALUES(?,?,?,?,?,?) ON CONFLICT(receipt) DO UPDATE SET
                approval_hash=excluded.approval_hash,expires=excluded.expires,entry=excluded.entry,orders=excluded.orders""",
                (
                    digest(code),
                    current["sid"],
                    issued + 120,
                    receipt,
                    item.model_dump_json(),
                    json.dumps(sorted(orders)),
                ),
            )
        return {"message": message, "approval": code}

    @router.post("/quick/accept")
    def accept(request: Request, body: Accept):
        return commit(
            digest(token(request)), None, None, None, approval=digest(body.approval)
        )

    @router.post("/quick/record")
    def record(request: Request, body: Receipt):
        key = digest(token(request))
        with accounts.db() as c:
            link = _linked(c, key)
            accounts.limits.take(("quick-entry", link["sid"]), 20, 60)
            receipt = "quick:" + link["route"] + ":" + body.request_id
            if c.execute(
                "SELECT 1 FROM entries WHERE user_id=? AND receipt=?",
                (link["user_id"], receipt),
            ).fetchone():
                return {"message": "这次请求已处理，未重复记账"}
        text = body.text.replace("\r\n", "\n").replace("\r", "\n")
        if body.takeaway:
            try:
                merchant, cents = quick_takeaway.parse(text)
            except ValueError:
                raise HTTPException(422, "没有看清店名或合计，未记账") from None
            if body.takeaway == "preview":
                return {
                    "message": f"{merchant}\n合计 ¥{cents // 100}.{cents % 100:02d}\n确认已付款后，按当前时间记入餐饮。",
                    "approval": order_confirmation(receipt, text, now()),
                }
            issued = int(body.takeaway.split(".")[0])
            if not 0 <= now() - issued < 120 or not hmac.compare_digest(
                body.takeaway, order_confirmation(receipt, text, issued)
            ):
                raise HTTPException(409, "外卖确认已过期，请重新轻点背面")
            item = Entry(
                time=datetime.fromtimestamp(issued, ZoneInfo("Asia/Shanghai"))
                .replace(tzinfo=None)
                .isoformat(),
                kind="expense",
                cents=cents,
                merchant=merchant,
                category="餐饮",
                note="外卖 · 已手动确认付款",
            )
        else:
            item = payment(text)
        return commit(key, receipt, item, _orders(text, link["user_id"]))

    def payment(text):
        # Never send OCR to a remote model. A chat or contradictory receipt needs review.
        if "退款" in text or "退回" in text:
            # The shared parser reports original, refunded and net amounts.
            # Even a future parser that accepts refunds must never save one here.
            recognize(text, allow_ai=False)
            raise HTTPException(422, "有退款记录，未自动入账，请在记元核对")
        if re.search(
            r"未成功|未完成|处理中|待付款|支付中|失败|已退|撤销|取消|收款到账|发起群聊|发送给朋友|聊天记录|按住说话|转为文字",
            text,
        ):
            if "已退" in text:
                raise HTTPException(422, "有退款记录，未自动入账，请在记元核对")
            raise HTTPException(422, "没有确认付款成功，未入账")
        status = r"支付成功|交易成功|付款成功|已支付"
        if len(re.findall(status, text)) != 1 or not re.search(
            rf"(?m)^[ \t]*(?:(?:当前状态|交易状态|支付状态)[：: \t]*)?(?:{status})[ \t]*[!！✓✔]?[ \t]*$",
            text,
        ):
            raise HTTPException(422, "请停在单笔付款成功页，未入账")
        if re.search(
            r"收入|收款成功|收到款项|已收款|已入账|向你付款|到账成功|收款金额|"
            r"[+＋]\s*[¥￥]?\s*\d|[¥￥]\s*[+＋]|验证码|动态密码|登录密码",
            text,
        ):
            raise HTTPException(422, "无法确认是本人支出，未入账")
        if re.search(
            r"(?:[¥￥]|实付(?:金额)?|支付金额|付款金额)\s*[:：]?\s*[¥￥]?\s*"
            r"[\d.,，]+(?:[^\S\r\n]+[\d.,，]|['’_]\d)",
            text,
        ):
            raise HTTPException(422, "金额有断行或空格，请在记元核对")
        return recognize(text, allow_ai=False)

    def commit(key, receipt, item, orders, *, approval=None):
        with accounts.db(True) as c:
            link = _linked(c, key)
            if approval:
                accounts.limits.take(("quick-entry", link["sid"]), 20, 60)
                draft = c.execute(
                    "SELECT * FROM quick_reviews WHERE approval_hash=? AND sid=? AND expires>?",
                    (approval, link["sid"], now()),
                ).fetchone()
                if not draft or not quick_ai.enabled(link["user_id"]):
                    raise HTTPException(409, "确认已失效，请重新轻点背面")
                receipt = draft["receipt"]
                item = Entry.model_validate_json(draft["entry"])
                orders = json.loads(draft["orders"])
                c.execute(
                    "DELETE FROM quick_reviews WHERE approval_hash=?", (approval,)
                )
            if (
                orders
                and c.execute(
                    "SELECT 1 FROM entries WHERE user_id=? AND receipt=?",
                    (link["user_id"], receipt),
                ).fetchone()
            ):
                return {"message": "这次请求已处理，未重复记账"}
            if any(
                c.execute(
                    "SELECT 1 FROM quick_orders WHERE order_hash=?", (key_hash,)
                ).fetchone()
                for key_hash in orders
            ):
                raise HTTPException(409, "该订单已有记录，未重复记账")
            entry = save(c, link["user_id"], link["device_id"], receipt, item)
            if not entry:
                return {"message": "这次请求已处理，未重复记账"}
            c.executemany(
                "INSERT INTO quick_orders(order_hash,entry_id) VALUES(?,?)",
                ((key_hash, entry["id"]) for key_hash in orders),
            )
        # Never hold a database transaction open for APNs. An unavailable push is not
        # a failed payment, and neither a replay nor a timeout causes a second push.
        pushed = False
        if link["push_token"]:
            try:
                pushed = payment_push.start(
                    token=link["push_token"],
                    environment=link["environment"],
                    route=link["route"],
                    entry_id=entry["id"],
                    cents=entry["cents"],
                    merchant=entry["merchant"],
                    category=entry["category"],
                )
            except Exception:  # noqa: BLE001 - a post-commit notification must never fail the write
                pushed = False
        return {
            "message": ""
            if pushed
            else f"已记 ¥{item.cents // 100}.{item.cents % 100:02d} · {item.merchant} · {item.category}"
        }

    app.include_router(router)
