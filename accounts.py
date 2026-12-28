"""Single-site accounts. Only opaque, revocable sessions cross the API boundary."""

import hashlib
import json
import re
import secrets
import threading
import time
from collections import OrderedDict, deque
from contextlib import contextmanager

from argon2 import PasswordHasher
from argon2.exceptions import VerifyMismatchError
from cryptography.fernet import Fernet
from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field, StrictBool

DAY = 86400
LIFETIME = 30 * DAY
COOKIE = "__Host-money"
LOCAL_COOKIE = "money_dev"
PUBLIC = frozenset(
    "/api/auth/" + k for k in ("login", "legacy", "register", "recover", "origo")
)
HASHER = PasswordHasher(time_cost=3, memory_cost=24576, parallelism=1)
FAKE = HASHER.hash(secrets.token_urlsafe(32))
COLUMNS = "id,version,time,kind,cents,merchant,category,note,source,receipt,deleted"

# Never reopen a migrated database with the old unscoped application.
DDL = """
CREATE TABLE users(
 id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT UNIQUE COLLATE NOCASE,
 display_name TEXT NOT NULL, role TEXT NOT NULL CHECK(role IN ('owner','member')),
 password_hash TEXT, recovery_hash TEXT, shortcut_hash TEXT UNIQUE,
 disabled INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL);
CREATE UNIQUE INDEX one_owner ON users(role) WHERE role='owner';
CREATE TABLE sessions(
 id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 digest TEXT NOT NULL UNIQUE, device TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL);
CREATE INDEX sessions_by_user ON sessions(user_id);
CREATE TABLE events(
 id INTEGER PRIMARY KEY, user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 action TEXT NOT NULL, device TEXT NOT NULL, created_at INTEGER NOT NULL);
CREATE INDEX events_by_user ON events(user_id,id);
CREATE TABLE invites(
 id INTEGER PRIMARY KEY AUTOINCREMENT, digest TEXT NOT NULL UNIQUE, expires_at INTEGER NOT NULL,
 used INTEGER NOT NULL DEFAULT 0, revoked INTEGER NOT NULL DEFAULT 0);
CREATE TABLE entries(
 id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 version INTEGER NOT NULL DEFAULT 1, time TEXT NOT NULL, kind TEXT NOT NULL,
 cents INTEGER NOT NULL, merchant TEXT NOT NULL, category TEXT NOT NULL, note TEXT NOT NULL,
 source TEXT NOT NULL, receipt TEXT, deleted INTEGER NOT NULL DEFAULT 0,
 UNIQUE(user_id,receipt));
CREATE INDEX ledger_date ON entries(user_id,time);
CREATE INDEX ledger_match ON entries(user_id,kind,cents,time);
"""


def now():
    return int(time.time())


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def migrate(con, shortcut):
    _migrate_ledger(con, shortcut)
    init_devices(con)


def _migrate_ledger(con, shortcut):
    version = con.execute("PRAGMA user_version").fetchone()[0]
    if version in (2, 3):
        if not con.execute(
            "SELECT 1 FROM users WHERE id=1 AND role='owner'"
        ).fetchone():
            raise RuntimeError("账本所有者缺失")
        for table in ("sessions", "events", "entries"):
            con.execute(f"SELECT user_id FROM {table} LIMIT 0")
        con.execute("SELECT digest FROM invites LIMIT 0")
        if con.execute("PRAGMA foreign_key_check").fetchone():
            raise RuntimeError("账号关联校验未通过")
        return
    if version != 0:
        raise RuntimeError("不兼容的账本版本")
    old = con.execute(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='entries'"
    ).fetchone()
    if old:
        con.execute("ALTER TABLE entries RENAME TO old_entries")
    for stmt in DDL.split(";"):
        if stmt.strip():
            con.execute(stmt)
    con.execute(
        "INSERT INTO users(id,display_name,role,shortcut_hash,created_at) VALUES(1,'账本所有者','owner',?,?)",
        (digest(shortcut), now()),
    )
    if old:
        con.execute(
            f"INSERT INTO entries(user_id,{COLUMNS}) SELECT 1,{COLUMNS} FROM old_entries"
        )
        if con.execute(
            f"SELECT {COLUMNS} FROM old_entries EXCEPT SELECT {COLUMNS} FROM entries"
        ).fetchone():
            raise RuntimeError("旧账校验未通过")
        con.execute("DROP TABLE old_entries")
    if con.execute("PRAGMA foreign_key_check").fetchone():
        raise RuntimeError("账号关联校验未通过")
    con.execute("PRAGMA user_version=2")


class Limits:
    """Bounded sliding windows for this deployment's single worker."""

    def __init__(self):
        self.buckets = OrderedDict()
        self.lock = threading.Lock()

    def take(self, key, count, seconds=300):
        with self.lock:
            t = time.monotonic()
            q = self.buckets.setdefault(key, deque())
            self.buckets.move_to_end(key)
            while q and q[0] <= t - seconds:
                q.popleft()
            if len(q) >= count:
                raise HTTPException(429, "操作太频繁，请稍后再试")
            q.append(t)
            if len(self.buckets) > 4096:
                self.buckets.popitem(last=False)


class Body(BaseModel):
    model_config = ConfigDict(extra="forbid", str_max_length=256)


class Device(Body):
    device: str = Field(default="当前设备", max_length=48)


class DeviceName(Body):
    device: str = Field(min_length=1, max_length=32)


def init_profiles(c):
    c.execute("""CREATE TABLE IF NOT EXISTS origo_links(
        user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
        origo_id TEXT NOT NULL UNIQUE, created_at INTEGER NOT NULL)""")
    c.execute("""CREATE TABLE IF NOT EXISTS core_profiles(
        user_id INTEGER PRIMARY KEY REFERENCES origo_links(user_id) ON DELETE CASCADE,
        email TEXT NOT NULL)""")
    c.execute("""CREATE TABLE IF NOT EXISTS core_local_names(
        user_id INTEGER PRIMARY KEY REFERENCES core_profiles(user_id) ON DELETE CASCADE)""")
    c.execute("""CREATE TABLE IF NOT EXISTS core_sessions(
        sid INTEGER PRIMARY KEY REFERENCES sessions(id) ON DELETE CASCADE,
        sealed BLOB NOT NULL, checked INTEGER NOT NULL)""")


def init_devices(c):
    # Missing ids deliberately stay NULL. Model names are not unique identifiers.
    c.execute("""CREATE TABLE IF NOT EXISTS device_names(
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        installation TEXT NOT NULL, name TEXT NOT NULL, renamed INTEGER NOT NULL DEFAULT 0,
        UNIQUE(user_id, installation))""")
    for table in ("sessions", "entries", "events"):
        if not any(
            row[1] == "device_id" for row in c.execute(f"PRAGMA table_info({table})")
        ):
            c.execute(f"ALTER TABLE {table} ADD COLUMN device_id INTEGER")
    for row in c.execute(
        "SELECT user_id,id FROM sessions WHERE device_id IS NULL"
    ).fetchall():
        bind_installation(c, row["user_id"], row["id"], "")


def installation(r, uid):
    value = r.headers.get("x-money-install", "").lower()
    if not re.fullmatch(
        r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}", value
    ):
        return ""
    return digest(f"{uid}/{value}")


def bind_installation(c, uid, sid, key):
    # Install ids select labels only. Older clients get a per-session fallback.
    session = c.execute(
        """SELECT s.device,s.device_id,d.installation,d.renamed FROM sessions s
        LEFT JOIN device_names d ON d.id=s.device_id AND d.user_id=s.user_id
        WHERE s.id=? AND s.user_id=?""",
        (sid, uid),
    ).fetchone()
    if not session:
        return None
    old = session["device_id"]
    if old and (not key or session["installation"] != f"session:{sid}"):
        return old
    key = key or f"session:{sid}"
    existing = c.execute(
        "SELECT id,renamed FROM device_names WHERE user_id=? AND installation=?",
        (uid, key),
    ).fetchone()
    if old and not existing:
        c.execute(
            "UPDATE device_names SET installation=? WHERE user_id=? AND id=?",
            (key, uid, old),
        )
        return old
    target = (
        existing[0]
        if existing
        else c.execute(
            "INSERT INTO device_names(user_id,installation,name) VALUES(?,?,?)",
            (uid, key, session["device"]),
        ).lastrowid
    )
    if old:
        # Latest explicit rename wins when a legacy session acquires an install id.
        if session["renamed"] > existing["renamed"]:
            c.execute(
                "UPDATE device_names SET name=?,renamed=? WHERE user_id=? AND id=?",
                (session["device"], session["renamed"], uid, target),
            )
            c.execute(
                "UPDATE sessions SET device=? WHERE user_id=? AND device_id=?",
                (session["device"], uid, target),
            )
        # This same session first wrote through a pre-upgrade client.
        for table in ("entries", "events"):
            c.execute(
                f"UPDATE {table} SET device_id=? WHERE user_id=? AND device_id=?",
                (target, uid, old),
            )
        c.execute("DELETE FROM device_names WHERE user_id=? AND id=?", (uid, old))
    c.execute(
        """UPDATE sessions SET device_id=?,device=(SELECT name FROM device_names WHERE id=? AND user_id=?)
        WHERE id=? AND user_id=?""",
        (target, target, uid, sid, uid),
    )
    return target


class Legacy(Device):
    code: str


class Password(Body):
    password: str = Field(max_length=128)


class Login(Password, Device):
    username: str = Field(pattern=r"^[a-zA-Z0-9][a-zA-Z0-9._-]{2,31}$")


class Setup(Login):
    display_name: str = Field(default="", max_length=32)


class Register(Setup):
    invite: str


class Recovery(Login):
    recovery_code: str


class ChangePassword(Password, Device):
    new_password: str = Field(max_length=128)


class Profile(Body):
    display_name: str = Field(min_length=1, max_length=32)


class Remove(Password):
    confirm: str


class Status(Password):
    disabled: StrictBool


def clean(value):
    return " ".join(value.split())


def new_hash(password, username):
    if (
        not 12 <= len(password) <= 128
        or len(password.strip()) < 12
        or password.casefold() == username.casefold()
    ):
        raise HTTPException(422, "请使用 12 至 128 个字符的密码，不能与用户名相同")
    return HASHER.hash(password)


def matches(hashed, password):
    try:
        return HASHER.verify(hashed or FAKE, password) and bool(hashed)
    except VerifyMismatchError:
        return False


def web(r):
    return r.headers.get("x-money-web") == "1"


def local(r):
    return r.url.hostname in {"127.0.0.1", "localhost", "::1", "testserver"}


def cookie(r):
    # Cookies share a host across ports. Avoid overwriting another local instance's session.
    name = LOCAL_COOKIE if local(r) else COOKIE
    port = r.url.port
    return f"{name}_{port}" if port and port not in (80, 443) else name


def token(r):
    if web(r):
        return r.cookies.get(cookie(r), "")
    scheme, _, value = r.headers.get("authorization", "").partition(" ")
    return value if scheme.lower() == "bearer" else ""


def view(u, c, request):
    profile = c.execute(
        """SELECT email, n.user_id AS custom_name FROM core_profiles p
           LEFT JOIN core_local_names n USING(user_id) WHERE p.user_id=?""",
        (u["id"],),
    ).fetchone()
    # Only expose the verified current user's public fields, never the Core payload.
    extra = {}
    name = u["display_name"]
    if profile:
        card = getattr(request.state, "core_card", {})
        extra["origo"] = True
        for field in ("handle", "avatar_path"):
            if card.get(field):
                extra[field] = card[field]
        # Fall back to the Core name for the two legacy bootstrap labels.
        default_name = name == "元知用户" or (
            u["id"] == 1 and name.casefold() == "origo"
        )
        if default_name and profile["custom_name"] is None:
            name = card.get("nickname") or name
    return {
        **extra,
        "id": u["id"],
        "username": profile["email"] if profile else (u["username"] or ""),
        "display_name": name,
        "role": u["role"],
        "needs_setup": u["username"] is None,
    }


def event(c, uid, action, device="", device_id=None):
    c.execute(
        "INSERT INTO events(user_id,action,device,created_at,device_id) VALUES(?,?,?,?,?)",
        (uid, action, device, now(), device_id),
    )
    c.execute(
        "DELETE FROM events WHERE user_id=? AND id NOT IN (SELECT id FROM events WHERE user_id=? ORDER BY id DESC LIMIT 50)",
        (uid, uid),
    )


def require_setup(u):
    if u["username"] is None:
        raise HTTPException(403, "请先设置登录账号")


def owner_only(u):
    require_setup(u)
    if u["role"] != "owner":
        raise HTTPException(403, "仅账本管理员可操作")


def credential(u, password):
    require_setup(u)
    if not matches(u["password_hash"], password):
        raise HTTPException(403, "当前密码不正确")


def revoke(c, uid):
    c.execute("DELETE FROM sessions WHERE user_id=?", (uid,))


def rotate_recovery(c, uid):
    code = secrets.token_urlsafe(24)
    c.execute("UPDATE users SET recovery_hash=? WHERE id=?", (digest(code), uid))
    return code


def clear_cookie(r):
    response = JSONResponse({"ok": True})
    if web(r):
        response.delete_cookie(
            cookie(r), secure=not local(r), httponly=True, samesite="strict"
        )
    return response


def issue(r, c, uid, device, action, recovery=False, *, core=None):
    u = c.execute("SELECT * FROM users WHERE id=?", (uid,)).fetchone()
    lifetime = LIFETIME if u["username"] else 3600
    device = clean(device) or "当前设备"
    raw = Fernet.generate_key().decode() if core else secrets.token_urlsafe(32)
    t = now()
    c.execute("DELETE FROM sessions WHERE expires_at<=?", (t,))
    if web(r) and token(r):
        c.execute("DELETE FROM sessions WHERE digest=?", (digest(token(r)),))
    created = c.execute(
        "INSERT INTO sessions(user_id,digest,device,created_at,expires_at) VALUES(?,?,?,?,?)",
        (uid, digest(raw), device, t, t + lifetime),
    )
    c.execute(
        "DELETE FROM sessions WHERE user_id=? AND id NOT IN (SELECT id FROM sessions WHERE user_id=? ORDER BY id DESC LIMIT 16)",
        (uid, uid),
    )
    device_id = bind_installation(c, uid, created.lastrowid, installation(r, uid))
    device = c.execute(
        "SELECT device FROM sessions WHERE id=?", (created.lastrowid,)
    ).fetchone()[0]
    if core:
        c.execute(
            "INSERT INTO core_sessions(sid,sealed,checked) VALUES(?,?,?)",
            (created.lastrowid, Fernet(raw).encrypt(json.dumps(core).encode()), t),
        )
    event(c, uid, action, device, device_id)
    payload = {"user": view(u, c, r)}
    if recovery:
        payload["recovery_code"] = rotate_recovery(c, uid)
    if not web(r):
        return {**payload, "token": raw}
    response = JSONResponse(payload)
    response.set_cookie(
        cookie(r),
        raw,
        max_age=lifetime,
        httponly=True,
        secure=not local(r),
        samesite="strict",
    )
    return response


class Accounts:
    def __init__(self, db, owner):
        self.db = db
        self.owner_digest = digest(owner)
        self.limits = Limits()
        self.primary = None

    def confirm(self, u, password):
        if self.primary:
            self.primary.confirm(u, password)
        else:
            credential(u, password)

    def guard(self, r):
        path = r.url.path
        # Caddy is the only public entry point. Uvicorn ignores forwarded headers.
        ip = r.client.host if r.client else "local"
        if ip in ("127.0.0.1", "::1"):
            ip = r.headers.get("x-forwarded-for", ip).split(",")[-1].strip()
        origin = r.headers.get("origin")
        if web(r) and origin:
            expected = ("http" if local(r) else "https") + "://" + r.headers["host"]
            if origin != expected and not (
                local(r) and origin == str(r.base_url).rstrip("/")
            ):
                raise HTTPException(403, "请在账本站点操作")
        if (
            path.startswith(("/api/auth/", "/api/account", "/api/admin"))
        ) and r.method != "GET":
            self.limits.take(("ip", ip), 60)
            if int(r.headers.get("content-length", "0")) > 8192:
                raise HTTPException(413, "请求内容过长")
            if path in PUBLIC and not web(r) and origin:
                raise HTTPException(403, "请从账本登录")
        if path == "/api/auth/mode":
            return
        if self.primary:
            if path in PUBLIC or path in {
                "/api/auth/setup",
                "/api/auth/password",
                "/api/account/recovery",
                "/api/account/origo",
            }:
                raise HTTPException(403, "请用元知邮箱登录，密码由元知账号中心管理")
            if path in self.primary.public:
                return
        elif path in PUBLIC:
            return
        with self.db() as c:
            u = self.identity(c, r, shortcut=path == "/api/shortcut")
        if self.primary and path != "/api/shortcut":
            self.primary.session(r, u)
        if (
            u["sid"]
            and u["installation"] == f"session:{u['sid']}"
            and (key := installation(r, u["id"]))
        ):
            # First authenticated request from an already signed-in, upgraded client.
            with self.db(True) as c:
                bind_installation(c, u["id"], u["sid"], key)

    def identity(self, c, r, shortcut=False):
        raw = token(r)
        # Only a shortcut credential can carry a device suffix. Ownership is
        # checked again in the write transaction, just like legacy device_id.
        if shortcut and not web(r) and "." in raw:
            raw, _, device = raw.rpartition(".")
            if not re.fullmatch(r"[1-9][0-9]{0,17}", device):
                raise HTTPException(401, "快捷指令配置码无效")
            r.state.shortcut_device = device
        u = None
        if raw:
            key = digest(raw)
            if shortcut and not web(r):
                u = c.execute(
                    "SELECT *,0 sid FROM users WHERE shortcut_hash=? AND disabled=0",
                    (key,),
                ).fetchone()
            elif not shortcut:
                if not web(r) and secrets.compare_digest(key, self.owner_digest):
                    u = c.execute(
                        "SELECT *,0 sid FROM users WHERE id=1 AND username IS NULL"
                    ).fetchone()
                else:
                    u = c.execute(
                        "SELECT u.*,s.id sid,d.installation FROM sessions s LEFT JOIN device_names d ON d.id=s.device_id AND d.user_id=s.user_id JOIN users u ON s.user_id=u.id WHERE s.digest=? AND s.expires_at>? AND u.disabled=0",
                        (key, now()),
                    ).fetchone()
        if u and web(r):
            supplied = r.headers.get("x-money-user")
            if (
                supplied is not None or r.url.path != "/api/session"
            ) and supplied != str(u["id"]):
                raise HTTPException(401, "账号已切换，请重新打开账本")
        if not u:
            raise HTTPException(401, "登录已失效，请重新登录")
        return u

    @contextmanager
    def ledger(self, r, write=False, shortcut=False):
        with self.db(write) as c:
            user = self.identity(c, r, shortcut)
            if write and user["sid"]:
                r.state.entry_device = c.execute(
                    "SELECT device_id FROM sessions WHERE id=? AND user_id=?",
                    (user["sid"], user["id"]),
                ).fetchone()[0]
            yield c, user["id"]

    def attach(self, app):
        router = APIRouter(prefix="/api")

        @router.get("/session")
        def session(request: Request):
            with self.db() as c:
                return {"ok": True, "user": view(self.identity(c, request), c, request)}

        @router.post("/auth/legacy")
        def legacy(request: Request, body: Legacy):
            with self.db(True) as c:
                if (
                    not secrets.compare_digest(
                        digest(body.code.strip()), self.owner_digest
                    )
                    or not c.execute(
                        "SELECT 1 FROM users WHERE id=1 AND username IS NULL"
                    ).fetchone()
                ):
                    raise HTTPException(400, "访问码无效或已开通账号，请用用户名登录")
                return issue(request, c, 1, body.device, "使用原访问码登录")

        @router.post("/auth/setup")
        def setup(request: Request, body: Setup):
            with self.db(True) as c:
                u = self.identity(c, request)
                if u["id"] != 1 or u["username"]:
                    raise HTTPException(403, "原账本已开通")
                name = body.username.lower()
                hashed = new_hash(body.password, name)
                c.execute(
                    "UPDATE users SET username=?,display_name=?,password_hash=? WHERE id=1",
                    (name, clean(body.display_name) or name, hashed),
                )
                revoke(c, 1)
                return issue(request, c, 1, body.device, "已开通原账本", True)

        @router.post("/auth/register")
        def register(request: Request, body: Register):
            with self.db(True) as c:
                changed = c.execute(
                    "UPDATE invites SET used=1 WHERE digest=? AND used=0 AND revoked=0 AND expires_at>?",
                    (digest(body.invite.strip()), now()),
                )
                if not changed.rowcount:
                    raise HTTPException(400, "邀请码无效、已使用或已过期")
                name = body.username.lower()
                if c.execute(
                    "SELECT 1 FROM users WHERE username=?", (name,)
                ).fetchone():
                    raise HTTPException(409, "这个用户名已被使用")
                uid = c.execute(
                    "INSERT INTO users(username,display_name,role,password_hash,created_at) VALUES(?,?,'member',?,?)",
                    (
                        name,
                        clean(body.display_name) or name,
                        new_hash(body.password, name),
                        now(),
                    ),
                ).lastrowid
                return issue(request, c, uid, body.device, "创建账号", True)

        @router.post("/auth/login")
        def login(request: Request, body: Login):
            name = body.username.lower()
            self.limits.take(("login", name), 15)
            with self.db(True) as c:
                u = c.execute(
                    "SELECT * FROM users WHERE username=?", (name,)
                ).fetchone()
                if (
                    not matches(u["password_hash"] if u else None, body.password)
                    or u["disabled"]
                ):
                    raise HTTPException(400, "用户名或密码不正确，或账号不可用")
                return issue(request, c, u["id"], body.device, "登录")

        @router.post("/auth/recover")
        def recover(request: Request, body: Recovery):
            name = body.username.lower()
            self.limits.take(("recover", name), 8)
            with self.db(True) as c:
                u = c.execute(
                    "SELECT * FROM users WHERE username=? AND disabled=0", (name,)
                ).fetchone()
                if not u or not secrets.compare_digest(
                    u["recovery_hash"], digest(body.recovery_code.strip())
                ):
                    raise HTTPException(400, "用户名或恢复码无效")
                uid = u["id"]
                c.execute(
                    "UPDATE users SET password_hash=?,shortcut_hash=NULL WHERE id=?",
                    (new_hash(body.password, name), uid),
                )
                revoke(c, uid)
                c.execute("DELETE FROM origo_links WHERE user_id=?", (uid,))
                return issue(request, c, uid, body.device, "使用恢复码重置密码", True)

        @router.post("/auth/logout")
        def logout(request: Request):
            with self.db(True) as c:
                u = self.identity(c, request)
                c.execute("DELETE FROM sessions WHERE id=?", (u["sid"],))
                event(c, u["id"], "退出登录")
            if self.primary:
                self.primary.logout(request)
            return clear_cookie(request)

        @router.post("/auth/password")
        def password(request: Request, body: ChangePassword):
            with self.db(True) as c:
                u = self.identity(c, request)
                self.confirm(u, body.password)
                if body.new_password == body.password:
                    raise HTTPException(422, "新密码不能与原密码相同")
                uid = u["id"]
                c.execute(
                    "UPDATE users SET password_hash=? WHERE id=?",
                    (new_hash(body.new_password, u["username"]), uid),
                )
                revoke(c, uid)
                return issue(request, c, uid, body.device, "修改密码")

        @router.get("/account")
        def account(request: Request):
            with self.db() as c:
                u = self.identity(c, request)
                sessions = c.execute(
                    "SELECT id,device_id,device,created_at,expires_at FROM sessions WHERE user_id=? AND expires_at>? ORDER BY id DESC",
                    (u["id"], now()),
                )
                events = c.execute(
                    "SELECT action,created_at,coalesce((SELECT name FROM device_names WHERE id=events.device_id AND user_id=events.user_id),device) device FROM events WHERE user_id=? ORDER BY id DESC LIMIT 20",
                    (u["id"],),
                )
                return {
                    "user": view(u, c, request),
                    "sessions": [
                        dict(s, current=s["id"] == u["sid"]) for s in sessions
                    ],
                    "events": [dict(e) for e in events],
                    "shortcut_enabled": bool(u["shortcut_hash"]),
                }

        @router.post("/account/sessions/{sid}/rename")
        def rename_session(request: Request, sid: int, body: DeviceName):
            name = clean(body.device)
            if not name or not 0 < sid < 2**63:
                raise HTTPException(422, "请核对设备和名称")
            with self.db(True) as c:
                uid = self.identity(c, request)["id"]
                row = c.execute(
                    "SELECT device_id FROM sessions WHERE user_id=? AND id=? AND expires_at>?",
                    (uid, sid, now()),
                ).fetchone()
                if row is None:
                    raise HTTPException(404, "设备已退出，请刷新设备列表")
                device_id = row[0]
                c.execute(
                    "UPDATE device_names SET name=?,renamed=? WHERE user_id=? AND id=?",
                    (name, time.time_ns(), uid, device_id),
                )
                c.execute(
                    "UPDATE sessions SET device=? WHERE user_id=? AND device_id=?",
                    (name, uid, device_id),
                )
                event(c, uid, "重命名设备", name, device_id)
                return {"device": name}

        @router.post("/account/profile")
        def profile(request: Request, body: Profile):
            with self.db(True) as c:
                u = self.identity(c, request)
                require_setup(u)
                name = clean(body.display_name)
                if not name:
                    raise HTTPException(422, "请填写昵称")
                c.execute("UPDATE users SET display_name=? WHERE id=?", (name, u["id"]))
                if self.primary:
                    c.execute(
                        "INSERT OR IGNORE INTO core_local_names(user_id) VALUES(?)",
                        (u["id"],),
                    )
                return {
                    "user": view(
                        c.execute(
                            "SELECT * FROM users WHERE id=?", (u["id"],)
                        ).fetchone(),
                        c,
                        request,
                    )
                }

        @router.delete("/account/sessions/{sid}")
        def revoke_one(request: Request, sid: int):
            with self.db(True) as c:
                u = self.identity(c, request)
                if sid == u["sid"]:
                    raise HTTPException(400, "请使用退出登录")
                c.execute(
                    "DELETE FROM sessions WHERE user_id=? AND id=?", (u["id"], sid)
                )
                event(c, u["id"], "移除登录设备")
                return {"ok": True}

        @router.post("/account/revoke-others")
        def revoke_others(request: Request):
            with self.db(True) as c:
                u = self.identity(c, request)
                c.execute(
                    "DELETE FROM sessions WHERE user_id=? AND id!=?",
                    (u["id"], u["sid"]),
                )
                event(c, u["id"], "退出其他设备")
                return {"ok": True}

        @router.post("/account/recovery")
        def recovery(request: Request, body: Password):
            with self.db(True) as c:
                u = self.identity(c, request)
                self.confirm(u, body.password)
                event(c, u["id"], "更新恢复码")
                return {"recovery_code": rotate_recovery(c, u["id"])}

        @router.post("/account/shortcut")
        @router.post("/account/shortcut/revoke")
        def shortcut(request: Request, body: Password):
            with self.db(True) as c:
                u = self.identity(c, request)
                self.confirm(u, body.password)
                code = (
                    None
                    if request.url.path.endswith("/revoke")
                    else secrets.token_urlsafe(32)
                )
                c.execute(
                    "UPDATE users SET shortcut_hash=? WHERE id=?",
                    (digest(code) if code else None, u["id"]),
                )
                event(c, u["id"], "更新快捷指令" if code else "停用快捷指令")
                return {"code": code} if code else {"ok": True}

        @router.post("/account/delete")
        def remove(request: Request, body: Remove):
            with self.db(True) as c:
                u = self.identity(c, request)
                if u["role"] != "member":
                    raise HTTPException(403, "不能注销账本管理员")
                self.confirm(u, body.password)
                if body.confirm != "注销账号":
                    raise HTTPException(422, "请输入注销账号")
                c.execute("DELETE FROM users WHERE id=?", (u["id"],))
                return clear_cookie(request)

        @router.get("/admin")
        def admin(request: Request):
            with self.db() as c:
                owner_only(self.identity(c, request))
                users = c.execute(
                    "SELECT u.id,CASE WHEN p.email IS NULL THEN u.username WHEN u.role='owner' THEN p.email ELSE substr(p.email,1,1)||'*** · #'||u.id END AS username,u.display_name,u.role,u.disabled,u.created_at FROM users u LEFT JOIN core_profiles p ON p.user_id=u.id ORDER BY u.id DESC"
                )
                invites = c.execute(
                    "SELECT id,expires_at,used,revoked FROM invites WHERE (expires_at>? AND revoked=0 AND used=0) OR id IN (SELECT id FROM invites ORDER BY id DESC LIMIT 200) ORDER BY id DESC",
                    (now(),),
                )
                return {
                    "users": [dict(u, disabled=bool(u["disabled"])) for u in users],
                    "invites": [
                        dict(i, used=bool(i["used"]), revoked=bool(i["revoked"]))
                        for i in invites
                    ],
                }

        @router.post("/admin/invites")
        def invite(request: Request, body: Password):
            with self.db(True) as c:
                u = self.identity(c, request)
                owner_only(u)
                if self.primary and self.primary.open_signup:
                    raise HTTPException(409, "所有元知账号已可直接登录")
                self.confirm(u, body.password)
                code = secrets.token_urlsafe(18)
                expiry = now() + 7 * DAY
                c.execute(
                    "INSERT INTO invites(digest,expires_at) VALUES(?,?)",
                    (digest(code), expiry),
                )
                event(c, u["id"], "生成邀请码")
                return {"invite": code, "expires_at": expiry}

        @router.delete("/admin/invites/{iid}")
        def cancel_invite(request: Request, iid: int):
            with self.db(True) as c:
                owner_only(self.identity(c, request))
                if not c.execute(
                    "UPDATE invites SET revoked=1 WHERE id=? AND used=0 AND revoked=0 AND expires_at>?",
                    (iid, now()),
                ).rowcount:
                    raise HTTPException(409, "邀请码已使用、作废或过期")
                event(c, 1, "作废邀请码")
                return {"ok": True}

        @router.post("/admin/users/{uid}")
        def status(request: Request, uid: int, body: Status):
            with self.db(True) as c:
                u = self.identity(c, request)
                owner_only(u)
                self.confirm(u, body.password)
                if not c.execute(
                    "UPDATE users SET disabled=? WHERE id=? AND role='member'",
                    (body.disabled, uid),
                ).rowcount:
                    raise HTTPException(400, "只能管理普通用户")
                if body.disabled:
                    revoke(c, uid)
                    c.execute("UPDATE users SET shortcut_hash=NULL WHERE id=?", (uid,))
                action = "停用账号" if body.disabled else "启用账号"
                event(c, uid, action)
                event(c, 1, action + " #" + str(uid))
                return {"ok": True}

        app.include_router(router)
