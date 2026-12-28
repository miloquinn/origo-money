"""MCP OAuth 2.1 (PKCE S256 + RFC 9728/8414/7591/7009) backed by agent_keys."""

import base64
import hashlib
import json
import os
import re
import secrets
from pathlib import Path
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import HTMLResponse, JSONResponse
from pydantic import BaseModel, ConfigDict, Field, StrictBool, StrictInt

from accounts import clean, digest, event, local, now

MAX_ID = 2**63 - 1
MONTH_SCOPE_RE = r"^(?:all|[1-9][0-9]{3}(?:-(?:0[1-9]|1[0-2]))?)$"
PKCE_CHALLENGE_RE = re.compile(r"^[A-Za-z0-9_-]{43,128}$")
PKCE_VERIFIER_RE = re.compile(r"^[A-Za-z0-9._~-]{43,128}$")
SCHEME_RE = re.compile(r"^[a-z][a-z0-9+.-]{1,31}$")
HOST_RE = re.compile(r"^(?:[A-Za-z0-9.-]+|\[[0-9a-fA-F:]+\])(?::[0-9]{1,5})?$")
CTRL_RE = re.compile(r"[\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069]")
FORBIDDEN_SCHEMES = frozenset(
    {"javascript", "data", "vbscript", "file", "blob", "about", "ftp"}
)
LOOPBACK_HOSTS = frozenset({"127.0.0.1", "localhost", "::1"})
CODE_TTL = 300
MAX_CLIENTS = 500
MAX_BODY = 16384
WEB_DIR = Path(__file__).resolve().parent / "web"


def initialize(c):
    c.execute("""CREATE TABLE IF NOT EXISTS oauth_clients(
        client_id TEXT PRIMARY KEY,
        client_name TEXT NOT NULL,
        redirect_uris TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        last_used_at INTEGER NOT NULL DEFAULT 0)""")
    cols = {r[1] for r in c.execute("pragma table_info(oauth_clients)")}
    if "last_used_at" not in cols:
        c.execute(
            "ALTER TABLE oauth_clients ADD COLUMN last_used_at INTEGER NOT NULL DEFAULT 0"
        )
    c.execute("""CREATE TABLE IF NOT EXISTS oauth_codes(
        digest TEXT PRIMARY KEY,
        user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
        client_id TEXT NOT NULL,
        client_name TEXT NOT NULL,
        redirect_uri TEXT NOT NULL,
        code_challenge TEXT NOT NULL,
        resource TEXT NOT NULL,
        book_id INTEGER NOT NULL,
        all_books INTEGER NOT NULL,
        month TEXT NOT NULL,
        can_create INTEGER NOT NULL,
        can_categorize INTEGER NOT NULL,
        can_edit INTEGER NOT NULL,
        can_delete INTEGER NOT NULL,
        can_read_notes INTEGER NOT NULL,
        hours INTEGER NOT NULL,
        expires_at INTEGER NOT NULL)""")
    c.execute(
        "CREATE INDEX IF NOT EXISTS oauth_codes_exp ON oauth_codes(expires_at)"
    )
    c.execute("""CREATE TRIGGER IF NOT EXISTS revoke_oauth_codes
      AFTER UPDATE OF password_hash,disabled ON users
      WHEN NEW.disabled=1 OR NEW.password_hash IS NOT OLD.password_hash
      BEGIN DELETE FROM oauth_codes WHERE user_id=NEW.id; END""")


def request_origin(request: Request) -> str:
    configured = os.getenv("MONEY_PUBLIC_ORIGIN", "").strip().rstrip("/")
    if configured.startswith(("https://", "http://")):
        return configured
    host = request.headers.get("host", "").strip()
    if host and HOST_RE.fullmatch(host):
        scheme = "http" if local(request) else "https"
        return f"{scheme}://{host}"
    return str(request.base_url).rstrip("/")


def www_authenticate(request: Request) -> dict[str, str]:
    origin = request_origin(request)
    return {
        "WWW-Authenticate": (
            f'Bearer resource_metadata="{origin}/.well-known/oauth-protected-resource"'
        )
    }


def _valid_redirect_uri(uri: str) -> bool:
    if not isinstance(uri, str) or not 1 <= len(uri) <= 512:
        return False
    if "#" in uri or "\\" in uri:
        return False
    if any(ord(ch) < 33 or ord(ch) == 127 for ch in uri):
        return False
    try:
        parsed = urlsplit(uri)
        port = parsed.port
    except ValueError:
        return False
    scheme = parsed.scheme.lower()
    if not SCHEME_RE.fullmatch(scheme) or scheme in FORBIDDEN_SCHEMES:
        return False
    if port is not None and not 1 <= port <= 65535:
        return False
    if scheme in ("http", "https"):
        if parsed.username is not None or parsed.password is not None or "@" in parsed.netloc:
            return False
        if not parsed.hostname:
            return False
        return scheme == "https" or parsed.hostname.lower() in LOOPBACK_HOSTS
    # Custom desktop/mobile schemes (e.g. kettu://callback, cursor://...)
    return bool(parsed.netloc or parsed.path)


def _redirect_matches(registered: list[str], candidate: str) -> bool:
    if not _valid_redirect_uri(candidate):
        return False
    if candidate in registered:
        return True
    try:
        cp = urlsplit(candidate)
        _ = cp.port
    except ValueError:
        return False
    if cp.scheme.lower() != "http" or (cp.hostname or "").lower() not in LOOPBACK_HOSTS:
        return False
    # RFC 8252 §7.3: ignore port differences for loopback redirect URIs.
    for reg in registered:
        if not _valid_redirect_uri(reg):
            continue
        rp = urlsplit(reg)
        if (
            rp.scheme.lower() == "http"
            and (rp.hostname or "").lower() == (cp.hostname or "").lower()
            and rp.path == cp.path
            and rp.query == cp.query
        ):
            return True
    return False


def _norm_resource(value) -> str:
    if not isinstance(value, str):
        return ""
    return value.strip().rstrip("/")


def _resource_allowed(request: Request, resource: str) -> bool:
    if not resource:
        return True
    origin = request_origin(request).rstrip("/")
    allowed = {origin, f"{origin}/api/agent/v1/mcp"}
    return resource in allowed


def _append_query(uri: str, extra: dict[str, str]) -> str:
    parts = urlsplit(uri)
    q = urlencode(extra)
    combined = f"{parts.query}&{q}" if parts.query else q
    return urlunsplit((parts.scheme, parts.netloc, parts.path, combined, ""))


def _client_ip(request: Request) -> str:
    ip = request.client.host if request.client else "local"
    if ip in ("127.0.0.1", "::1"):
        ip = request.headers.get("x-forwarded-for", ip).split(",")[-1].strip()
    return ip


def _oauth_error(code: str, description: str, status: int = 400) -> JSONResponse:
    return JSONResponse(
        {"error": code, "error_description": description},
        status_code=status,
        headers={"Cache-Control": "no-store", "Pragma": "no-cache"},
    )


async def _read_limited(request: Request, limit: int = MAX_BODY) -> bytes:
    buf = bytearray()
    async for chunk in request.stream():
        if len(buf) + len(chunk) > limit:
            raise HTTPException(413, "请求过大")
        buf.extend(chunk)
    return bytes(buf)


async def _read_form_or_json(request: Request) -> dict | None:
    raw = await _read_limited(request)
    if not raw:
        return {}
    ctype = request.headers.get("content-type", "").split(";")[0].strip().lower()
    if ctype == "application/json":
        try:
            data = json.loads(raw)
        except (ValueError, UnicodeDecodeError):
            return None
        return data if isinstance(data, dict) else None
    if ctype in ("", "application/x-www-form-urlencoded"):
        try:
            text = raw.decode("utf-8")
        except UnicodeDecodeError:
            return None
        return dict(parse_qsl(text, keep_blank_values=True))
    return None


def _clean_client_name(raw) -> str:
    if not isinstance(raw, str):
        return "MCP 客户端"
    stripped = clean(CTRL_RE.sub("", raw))[:40]
    return stripped or "MCP 客户端"


class ApproveBody(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    client_id: str = Field(min_length=4, max_length=128)
    redirect_uri: str = Field(min_length=4, max_length=512)
    code_challenge: str = Field(min_length=43, max_length=128)
    code_challenge_method: str = Field(pattern=r"^S256$")
    state: str | None = Field(default=None, max_length=2048)
    resource: str | None = Field(default=None, max_length=512)
    book_id: StrictInt = Field(default=0, ge=0, le=MAX_ID)
    all_books: StrictBool = False
    month: str = Field(pattern=MONTH_SCOPE_RE)
    can_create: StrictBool = False
    can_categorize: StrictBool = False
    can_edit: StrictBool = False
    can_delete: StrictBool = False
    can_read_notes: StrictBool = False
    hours: StrictInt = Field(default=8760, ge=1, le=8760)


def attach(app, accounts):
    pub = APIRouter(include_in_schema=False)

    def protected_resource(request: Request):
        origin = request_origin(request)
        return JSONResponse(
            {
                "resource": f"{origin}/api/agent/v1/mcp",
                "authorization_servers": [origin],
                "bearer_methods_supported": ["header"],
                "scopes_supported": ["mcp"],
            },
            headers={"Cache-Control": "no-store"},
        )

    @pub.get("/.well-known/oauth-protected-resource")
    def prm_root(request: Request):
        return protected_resource(request)

    @pub.get("/.well-known/oauth-protected-resource/api/agent/v1/mcp")
    def prm_mcp(request: Request):
        return protected_resource(request)

    def auth_server_metadata(request: Request):
        origin = request_origin(request)
        return JSONResponse(
            {
                "issuer": origin,
                "authorization_endpoint": f"{origin}/oauth/authorize",
                "token_endpoint": f"{origin}/oauth/token",
                "registration_endpoint": f"{origin}/oauth/register",
                "revocation_endpoint": f"{origin}/oauth/revoke",
                "response_types_supported": ["code"],
                "response_modes_supported": ["query"],
                "grant_types_supported": ["authorization_code"],
                "token_endpoint_auth_methods_supported": ["none"],
                "code_challenge_methods_supported": ["S256"],
                "scopes_supported": ["mcp"],
            },
            headers={"Cache-Control": "no-store"},
        )

    @pub.get("/.well-known/oauth-authorization-server")
    def as_meta(request: Request):
        return auth_server_metadata(request)

    @pub.get("/.well-known/openid-configuration")
    def oidc_fallback(request: Request):
        return auth_server_metadata(request)

    @pub.post("/oauth/register")
    async def register_client(request: Request):
        accounts.limits.take(("oauth-reg", _client_ip(request)), 20, 300)
        try:
            raw = await _read_limited(request)
            data = json.loads(raw)
        except HTTPException as exc:
            return _oauth_error("invalid_client_metadata", str(exc.detail), exc.status_code)
        except (ValueError, UnicodeDecodeError):
            return _oauth_error("invalid_client_metadata", "请求体须为合法 JSON")
        if not isinstance(data, dict):
            return _oauth_error("invalid_client_metadata", "请求体格式无效")

        uris = data.get("redirect_uris")
        if (
            not isinstance(uris, list)
            or not 1 <= len(uris) <= 5
            or not all(_valid_redirect_uri(u) for u in uris)
        ):
            return _oauth_error(
                "invalid_redirect_uri", "redirect_uris 须为 1 至 5 个合法回调地址"
            )
        uris = list(dict.fromkeys(uris))
        name = _clean_client_name(data.get("client_name"))
        cid = "money_client_" + secrets.token_urlsafe(18)
        ts = now()
        with accounts.db(True) as c:
            c.execute(
                "INSERT INTO oauth_clients(client_id,client_name,redirect_uris,created_at,last_used_at) VALUES(?,?,?,?,0)",
                (cid, name, json.dumps(uris, ensure_ascii=False), ts),
            )
            c.execute(
                f"""DELETE FROM oauth_clients WHERE client_id NOT IN (
                    SELECT client_id FROM oauth_clients
                    ORDER BY last_used_at DESC, created_at DESC LIMIT {MAX_CLIENTS}
                )"""
            )
        return JSONResponse(
            {
                "client_id": cid,
                "client_id_issued_at": ts,
                "client_name": name,
                "redirect_uris": uris,
                "grant_types": ["authorization_code"],
                "response_types": ["code"],
                "token_endpoint_auth_method": "none",
            },
            status_code=201,
            headers={"Cache-Control": "no-store"},
        )

    @pub.get("/oauth/authorize")
    def authorize_page(
        request: Request,
        response_type: str = "",
        client_id: str = "",
        redirect_uri: str = "",
        code_challenge: str = "",
        code_challenge_method: str = "",
        resource: str = "",
    ):
        def bad(msg: str):
            body = (
                "<!doctype html><html lang='zh-CN'><meta charset='utf-8'>"
                "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                "<title>授权请求无效 · 记元</title>"
                "<link rel='stylesheet' href='/styles.css'>"
                "<body class='oauth-page'><main class='oauth-wrap'><section class='oauth-card'>"
                f"<div class='oauth-body'><h1>无法完成授权</h1><p class='field-error'>{msg}</p></div>"
                "</section></main></body></html>"
            )
            return HTMLResponse(body, status_code=400)

        if not client_id or not redirect_uri:
            return bad("缺少必要的客户端标识或回调地址。")
        with accounts.db() as c:
            row = c.execute(
                "SELECT client_id,client_name,redirect_uris FROM oauth_clients WHERE client_id=?",
                (client_id,),
            ).fetchone()
        if not row:
            return bad("客户端未注册或已过期，请在智能体里重新发起连接。")
        registered = json.loads(row["redirect_uris"])
        if not _redirect_matches(registered, redirect_uri):
            return bad("回调地址与注册信息不一致，已拒绝本次授权。")
        if response_type != "code":
            return bad("仅支持 response_type=code 授权码模式。")
        if code_challenge_method != "S256" or not PKCE_CHALLENGE_RE.fullmatch(
            code_challenge
        ):
            return bad("缺少有效的 PKCE S256 校验参数。")
        if not _resource_allowed(request, _norm_resource(resource)):
            return bad("请求的资源地址与当前记元服务不匹配。")

        html_path = WEB_DIR / "oauth.html"
        return HTMLResponse(
            html_path.read_text(encoding="utf-8"),
            headers={"Cache-Control": "no-store"},
        )

    @app.get("/api/oauth/context", include_in_schema=False)
    def oauth_context(request: Request, client_id: str, redirect_uri: str):
        with accounts.ledger(request) as (c, _uid):
            row = c.execute(
                "SELECT client_id,client_name,redirect_uris FROM oauth_clients WHERE client_id=?",
                (client_id,),
            ).fetchone()
            if not row:
                raise HTTPException(404, "客户端未注册或已过期，请重新发起连接")
            registered = json.loads(row["redirect_uris"])
            if not _redirect_matches(registered, redirect_uri):
                raise HTTPException(400, "回调地址与注册信息不一致")
            return {"client_id": row["client_id"], "client_name": row["client_name"]}

    @app.post("/api/oauth/approve", include_in_schema=False)
    def oauth_approve(request: Request, body: ApproveBody):
        if not PKCE_CHALLENGE_RE.fullmatch(body.code_challenge):
            raise HTTPException(422, "PKCE 校验参数无效")
        res_norm = _norm_resource(body.resource)
        if not _resource_allowed(request, res_norm):
            raise HTTPException(422, "资源地址不匹配")
        stored_book = 0 if body.all_books else body.book_id
        with accounts.ledger(request, True) as (c, uid):
            accounts.limits.take(("oauth-app", uid), 30, 300)
            user = c.execute("SELECT * FROM users WHERE id=?", (uid,)).fetchone()
            if not user or user["username"] is None:
                raise HTTPException(403, "请先完成账号设置")
            row = c.execute(
                "SELECT client_id,client_name,redirect_uris FROM oauth_clients WHERE client_id=?",
                (body.client_id,),
            ).fetchone()
            if not row:
                raise HTTPException(404, "客户端未注册或已过期，请重新发起连接")
            registered = json.loads(row["redirect_uris"])
            if not _redirect_matches(registered, body.redirect_uri):
                raise HTTPException(400, "回调地址与注册信息不一致")
            if (
                not body.all_books
                and stored_book
                and not c.execute(
                    "SELECT 1 FROM books WHERE user_id=? AND id=?", (uid, stored_book)
                ).fetchone()
            ):
                raise HTTPException(404, "账本不存在")
            t = now()
            c.execute("DELETE FROM oauth_codes WHERE expires_at<=?", (t,))
            c.execute(
                "DELETE FROM agent_keys WHERE user_id=? AND expires_at<=?", (uid, t)
            )
            if (
                c.execute(
                    "SELECT count(*) FROM agent_keys WHERE user_id=?", (uid,)
                ).fetchone()[0]
                >= 12
            ):
                raise HTTPException(409, "有效授权已达上限（12 个），请先在设置里撤销旧授权")
            c.execute(
                """DELETE FROM oauth_codes WHERE user_id=? AND digest NOT IN (
                    SELECT digest FROM oauth_codes WHERE user_id=? ORDER BY expires_at DESC LIMIT 9
                )""",
                (uid, uid),
            )
            c.execute(
                "UPDATE oauth_clients SET last_used_at=? WHERE client_id=?",
                (t, row["client_id"]),
            )
            raw_code = secrets.token_urlsafe(32)
            can_cat = bool(body.can_categorize or body.can_edit)
            c.execute(
                """INSERT INTO oauth_codes(
                    digest,user_id,client_id,client_name,redirect_uri,code_challenge,resource,
                    book_id,all_books,month,can_create,can_categorize,can_edit,can_delete,can_read_notes,
                    hours,expires_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                (
                    digest(raw_code),
                    uid,
                    row["client_id"],
                    row["client_name"],
                    body.redirect_uri,
                    body.code_challenge,
                    res_norm,
                    stored_book,
                    int(body.all_books),
                    body.month,
                    int(body.can_create),
                    int(can_cat),
                    int(body.can_edit),
                    int(body.can_delete),
                    int(body.can_read_notes),
                    body.hours,
                    t + CODE_TTL,
                ),
            )
            params = {"code": raw_code}
            if body.state is not None:
                params["state"] = body.state
            return {"redirect_url": _append_query(body.redirect_uri, params)}

    @pub.post("/oauth/token")
    async def exchange_token(request: Request):
        accounts.limits.take(("oauth-tok", _client_ip(request)), 60, 300)
        try:
            data = await _read_form_or_json(request)
        except HTTPException as exc:
            return _oauth_error("invalid_request", str(exc.detail), exc.status_code)
        if data is None:
            return _oauth_error("invalid_request", "请求体格式或类型无效")

        if data.get("grant_type") != "authorization_code":
            return _oauth_error("unsupported_grant_type", "仅支持 authorization_code")
        code = data.get("code")
        client_id = data.get("client_id")
        redirect_uri = data.get("redirect_uri")
        verifier = data.get("code_verifier")
        raw_resource = data.get("resource")
        if raw_resource is not None and not isinstance(raw_resource, str):
            return _oauth_error("invalid_target", "资源地址格式无效")
        resource = _norm_resource(raw_resource)

        if (
            not isinstance(code, str)
            or not isinstance(client_id, str)
            or not isinstance(redirect_uri, str)
            or not isinstance(verifier, str)
            or not code
            or not client_id
            or not redirect_uri
            or not PKCE_VERIFIER_RE.fullmatch(verifier)
        ):
            return _oauth_error("invalid_request", "缺少或无效的授权码 / PKCE 参数")

        computed = (
            base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii")).digest())
            .rstrip(b"=")
            .decode("ascii")
        )
        t = now()
        with accounts.db(True) as c:
            c.execute("DELETE FROM oauth_codes WHERE expires_at<=?", (t,))
            row = c.execute(
                "SELECT * FROM oauth_codes WHERE digest=?", (digest(code),)
            ).fetchone()
            if not row:
                return _oauth_error("invalid_grant", "授权码无效或已过期")
            # Single-use: consume immediately regardless of subsequent validation outcome.
            c.execute("DELETE FROM oauth_codes WHERE digest=?", (digest(code),))
            if (
                row["expires_at"] <= t
                or row["client_id"] != client_id
                or row["redirect_uri"] != redirect_uri
                or not secrets.compare_digest(computed, row["code_challenge"])
            ):
                return _oauth_error("invalid_grant", "授权码校验失败")
            if row["resource"] and resource and resource != row["resource"]:
                return _oauth_error("invalid_target", "资源地址与授权时不一致")
            if resource and not _resource_allowed(request, resource):
                return _oauth_error("invalid_target", "资源地址无效")
            user = c.execute(
                "SELECT id,disabled FROM users WHERE id=?", (row["user_id"],)
            ).fetchone()
            if not user or user["disabled"]:
                return _oauth_error("invalid_grant", "账号不可用")
            uid = user["id"]
            c.execute(
                "DELETE FROM agent_keys WHERE user_id=? AND expires_at<=?", (uid, t)
            )
            if (
                c.execute(
                    "SELECT count(*) FROM agent_keys WHERE user_id=?", (uid,)
                ).fetchone()[0]
                >= 12
            ):
                return _oauth_error("invalid_grant", "有效授权数量已达上限")

            c.execute(
                "UPDATE oauth_clients SET last_used_at=? WHERE client_id=?",
                (t, row["client_id"]),
            )
            raw = "money_agent_" + secrets.token_urlsafe(32)
            expires_in = int(row["hours"]) * 3600
            expiry = t + expires_in
            kid = c.execute(
                """INSERT INTO agent_keys(
                    user_id,book_id,all_books,name,month,
                    can_create,can_categorize,can_edit,can_delete,can_read_notes,
                    digest,expires_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                (
                    uid,
                    row["book_id"],
                    row["all_books"],
                    row["client_name"],
                    row["month"],
                    row["can_create"],
                    row["can_categorize"],
                    row["can_edit"],
                    row["can_delete"],
                    row["can_read_notes"],
                    digest(raw),
                    expiry,
                ),
            ).lastrowid
            tags = []
            if row["can_create"]:
                tags.append("记账")
            if row["can_edit"]:
                tags.append("改账")
            elif row["can_categorize"]:
                tags.append("改分类")
            if row["can_delete"]:
                tags.append("删除")
            if row["can_read_notes"]:
                tags.append("备注")
            scope_txt = "、".join(tags) if tags else "只读"
            book_desc = "全部账本" if row["all_books"] else f"账本 {row['book_id']}"
            event(
                c,
                uid,
                f"OAuth 授权{book_desc} · {row['month']} {scope_txt} #{kid}",
                row["client_name"],
            )
        return JSONResponse(
            {
                "access_token": raw,
                "token_type": "Bearer",
                "expires_in": expires_in,
                "scope": "mcp",
            },
            headers={"Cache-Control": "no-store", "Pragma": "no-cache"},
        )

    @pub.post("/oauth/revoke")
    async def revoke_token(request: Request):
        accounts.limits.take(("oauth-rev", _client_ip(request)), 60, 300)
        try:
            data = await _read_form_or_json(request)
        except HTTPException as exc:
            return _oauth_error("invalid_request", str(exc.detail), exc.status_code)
        raw = data.get("token") if isinstance(data, dict) else None
        if isinstance(raw, str) and raw.startswith("money_agent_"):
            with accounts.db(True) as c:
                row = c.execute(
                    "SELECT id,user_id,name FROM agent_keys WHERE digest=?",
                    (digest(raw),),
                ).fetchone()
                if row:
                    c.execute("DELETE FROM agent_keys WHERE id=?", (row["id"],))
                    event(c, row["user_id"], f"OAuth 撤销授权 #{row['id']}", row["name"])
        return JSONResponse({}, headers={"Cache-Control": "no-store"})

    app.include_router(pub)
