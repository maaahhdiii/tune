"""Authentication and authorization for every sync-api route.

Identity comes from Navidrome: a user proves who they are with their Navidrome credentials
(Subsonic token u/t/s from the app, or username + password on the web login page), and
"admin" means Navidrome's adminRole. Three ways to call the API:

  * Bearer access token (the app): short-lived (15 min) HMAC-signed token from POST /auth/token,
    renewed with a rotating refresh token (30 days). A refresh token presented twice means it
    was copied: the whole session is revoked.
  * Web session cookie (the dashboard): HttpOnly, SameSite=Lax, 12 h; every state-changing
    request must carry the session's CSRF token and come from our own origin.
  * Legacy u/t/s query parameters (Tune app 1.x): still accepted, checked against Navidrome.

Secrets never appear in logs: tokens are only stored hashed (refresh/cookie) or encrypted
(the Subsonic token the server needs to act as the user in Navidrome).
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import logging
import secrets
import threading
import time
import uuid
from collections import deque
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone

import httpx
from fastapi import Depends, HTTPException, Request

from . import db
from .config import get_settings
from .crypto import decrypt, encrypt

log = logging.getLogger("auth")

ACCESS_TTL = 15 * 60
REFRESH_TTL = timedelta(days=30)
WEB_TTL = timedelta(hours=12)
COOKIE = "tune_sid"
LEGACY_CACHE_TTL = 300


@dataclass(frozen=True)
class Principal:
    username: str
    admin: bool
    subsonic: dict            # {"u","t","s"}: act as this user in Navidrome
    via: str                  # bearer | cookie | legacy
    session_id: str | None = None
    csrf: str | None = None


class AuthError(HTTPException):
    def __init__(self, detail: str = "Authentication required"):
        super().__init__(401, detail, headers={"WWW-Authenticate": 'Bearer realm="tune"'})


# ---------------------------------------------------------------- signed access tokens

def _b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def _unb64(text: str) -> bytes:
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def _signing_key() -> bytes:
    # Derived from the server's existing secret, so there is no new secret to manage or leak.
    return hmac.new(get_settings().token_key.encode(), b"tune-auth-access-v1", hashlib.sha256).digest()


def sign_access(username: str, session_id: str, admin: bool, ttl: int = ACCESS_TTL, now: float | None = None) -> str:
    now = int(now if now is not None else time.time())
    header = _b64(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
    payload = _b64(json.dumps({"sub": username, "sid": session_id, "adm": admin, "iat": now, "exp": now + ttl,
                               "typ": "access"}, separators=(",", ":")).encode())
    sig = _b64(hmac.new(_signing_key(), f"{header}.{payload}".encode(), hashlib.sha256).digest())
    return f"{header}.{payload}.{sig}"


def verify_access(token: str, now: float | None = None) -> dict:
    """Payload of a valid, unexpired access token; raises AuthError otherwise."""
    try:
        header, payload, sig = token.split(".")
        expected = _b64(hmac.new(_signing_key(), f"{header}.{payload}".encode(), hashlib.sha256).digest())
        if not hmac.compare_digest(sig, expected):
            raise ValueError("bad signature")
        if json.loads(_unb64(header)).get("alg") != "HS256":
            raise ValueError("bad alg")
        data = json.loads(_unb64(payload))
    except (ValueError, json.JSONDecodeError, UnicodeDecodeError):
        raise AuthError("Invalid access token")
    if data.get("typ") != "access" or not data.get("sid") or not data.get("sub"):
        raise AuthError("Invalid access token")
    if int(data.get("exp", 0)) <= int(now if now is not None else time.time()):
        raise AuthError("Access token expired")
    return data


def _hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


# ---------------------------------------------------------------- Navidrome identity

def _navidrome_url() -> str:
    import os
    return os.environ.get("NAVIDROME_URL", "http://navidrome:4533").rstrip("/")


def navidrome_identity(u: str, t: str, s: str) -> bool:
    """Checks Subsonic credentials against Navidrome. Returns adminRole; raises AuthError if invalid."""
    params = {"u": u, "t": t, "s": s, "v": "1.16.1", "c": "tune-sync", "f": "json"}
    try:
        ping = httpx.get(f"{_navidrome_url()}/rest/ping", params=params, timeout=8).json().get("subsonic-response", {})
    except (httpx.HTTPError, ValueError):
        raise HTTPException(503, "Music server unreachable")
    if ping.get("status") != "ok":
        raise AuthError("Invalid credentials")
    try:
        user = httpx.get(f"{_navidrome_url()}/rest/getUser", params=params | {"username": u}, timeout=8) \
            .json().get("subsonic-response", {}).get("user") or {}
    except (httpx.HTTPError, ValueError):
        user = {}
    return bool(user.get("adminRole"))


def subsonic_from_password(username: str, password: str) -> dict:
    salt = secrets.token_hex(8)
    return {"u": username, "t": hashlib.md5((password + salt).encode()).hexdigest(), "s": salt}


# ---------------------------------------------------------------- sessions

def create_session(kind: str, creds: dict, admin: bool, user_agent: str | None = None) -> dict:
    """New session. Returns the secrets to hand to the client (never stored in clear)."""
    sid = str(uuid.uuid4())
    secret = secrets.token_urlsafe(32)
    csrf = secrets.token_urlsafe(24) if kind == "web" else None
    expires = datetime.now(timezone.utc) + (WEB_TTL if kind == "web" else REFRESH_TTL)
    with db.conn() as c:
        c.execute("""INSERT INTO auth_sessions (id, kind, username, is_admin, subsonic, refresh_hash, csrf_token,
                                                expires_at, user_agent)
                     VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
                  (sid, kind, creds["u"], admin, encrypt(json.dumps(creds)), _hash(secret), csrf, expires,
                   (user_agent or "")[:200]))
        # housekeeping: forget long-dead sessions
        c.execute("DELETE FROM auth_sessions WHERE expires_at < now() - interval '7 days'")
    out = {"session_id": sid, "secret": secret, "csrf": csrf, "expires_at": expires}
    if kind == "api":
        out["access"] = sign_access(creds["u"], sid, admin)
    return out


def refresh_session(refresh_token: str) -> dict:
    """Rotates a refresh token. Reuse of an already-rotated token revokes the session."""
    h = _hash(refresh_token)
    stolen = None
    with db.conn() as c:
        row = c.execute("SELECT * FROM auth_sessions WHERE kind = 'api' AND refresh_hash = %s FOR UPDATE", (h,)).fetchone()
        if not row:
            stolen = c.execute("UPDATE auth_sessions SET revoked_at = now() WHERE prev_refresh_hash = %s "
                               "AND revoked_at IS NULL RETURNING id", (h,)).fetchone()
    if not row:
        if stolen:
            forget_cached(str(stolen["id"]))
            log.warning("refresh token reuse detected, session %s revoked", stolen["id"])
        raise AuthError("Invalid refresh token")
    if row["revoked_at"] or row["expires_at"] <= datetime.now(timezone.utc):
        raise AuthError("Session expired, sign in again")
    creds = json.loads(decrypt(row["subsonic"]))
    try:
        admin = navidrome_identity(creds["u"], creds["t"], creds["s"])   # password changed / user removed -> 401
    except AuthError:
        revoke(str(row["id"]))
        raise AuthError("Your Navidrome credentials changed, sign in again")
    new_secret = secrets.token_urlsafe(32)
    with db.conn() as c:
        c.execute("""UPDATE auth_sessions SET prev_refresh_hash = refresh_hash, refresh_hash = %s, is_admin = %s,
                     last_used_at = now(), expires_at = now() + %s WHERE id = %s""",
                  (_hash(new_secret), admin, REFRESH_TTL, row["id"]))
    return {"access": sign_access(creds["u"], str(row["id"]), admin), "secret": new_secret, "admin": admin,
            "username": creds["u"]}


def revoke(session_id: str) -> None:
    with db.conn() as c:
        c.execute("UPDATE auth_sessions SET revoked_at = now() WHERE id = %s AND revoked_at IS NULL", (session_id,))
    forget_cached(session_id)


_session_cache: dict[str, tuple[float, dict]] = {}
_cache_lock = threading.Lock()


def _load_session(session_id: str, kind: str) -> dict:
    now = time.monotonic()
    with _cache_lock:
        hit = _session_cache.get(session_id)
        if hit and hit[0] > now:
            return hit[1]
    with db.conn() as c:
        row = c.execute("SELECT id, kind, username, is_admin, subsonic, csrf_token, expires_at, revoked_at "
                        "FROM auth_sessions WHERE id = %s", (session_id,)).fetchone()
        if row:
            c.execute("UPDATE auth_sessions SET last_used_at = now() WHERE id = %s", (session_id,))
    if not row or row["kind"] != kind or row["revoked_at"] or row["expires_at"] <= datetime.now(timezone.utc):
        raise AuthError("Session ended, sign in again")
    with _cache_lock:
        if len(_session_cache) > 512:
            _session_cache.clear()
        _session_cache[session_id] = (now + 20, row)     # short: revocation takes effect within 20 s
    return row


def forget_cached(session_id: str) -> None:
    with _cache_lock:
        _session_cache.pop(session_id, None)


_legacy_cache: dict[tuple, tuple[float, bool]] = {}


def _legacy(u: str, t: str, s: str) -> Principal:
    key = (u, hashlib.sha256(f"{t}:{s}".encode()).hexdigest())
    now = time.monotonic()
    hit = _legacy_cache.get(key)
    if hit and hit[0] > now:
        admin = hit[1]
    else:
        admin = navidrome_identity(u, t, s)
        if len(_legacy_cache) > 256:
            _legacy_cache.clear()
        _legacy_cache[key] = (now + LEGACY_CACHE_TTL, admin)
    return Principal(u, admin, {"u": u, "t": t, "s": s}, "legacy")


def web_session_for(request: Request) -> dict | None:
    """The dashboard session (or None), without raising."""
    raw = request.cookies.get(COOKIE)
    if not raw:
        return None
    with db.conn() as c:
        row = c.execute("SELECT id FROM auth_sessions WHERE kind = 'web' AND refresh_hash = %s", (_hash(raw),)).fetchone()
    if not row:
        return None
    try:
        return _load_session(str(row["id"]), "web")
    except AuthError:
        return None


_UNSAFE = {"POST", "PUT", "PATCH", "DELETE"}


def _same_origin(request: Request) -> bool:
    origin = request.headers.get("origin") or request.headers.get("referer") or ""
    if not origin:
        return False
    public = get_settings().public_url
    host = request.headers.get("host", "")
    return origin.startswith(public) or (host and (origin.startswith(f"https://{host}") or origin.startswith(f"http://{host}")))


async def current_user(request: Request) -> Principal:
    """Resolves the caller. 401 if not authenticated. Cookie requests that change state need CSRF."""
    authz = request.headers.get("authorization", "")
    if authz.lower().startswith("bearer "):
        data = verify_access(authz[7:].strip())
        row = _load_session(data["sid"], "api")
        return Principal(row["username"], bool(row["is_admin"]), json.loads(decrypt(row["subsonic"])), "bearer",
                         str(row["id"]))
    if request.cookies.get(COOKIE):
        row = web_session_for(request)
        if not row:
            raise AuthError("Session ended, sign in again")
        if request.method in _UNSAFE:
            sent = request.headers.get("x-csrf-token")
            if sent is None and "form" in request.headers.get("content-type", ""):
                sent = (await request.form()).get("csrf")
            if not sent or not hmac.compare_digest(str(sent), row["csrf_token"] or "") or not _same_origin(request):
                raise HTTPException(403, "Request blocked (missing or wrong CSRF token)")
        return Principal(row["username"], bool(row["is_admin"]), json.loads(decrypt(row["subsonic"])), "cookie",
                         str(row["id"]), row["csrf_token"])
    q = request.query_params
    if q.get("u") and q.get("t") and q.get("s"):
        return _legacy(q["u"], q["t"], q["s"])
    raise AuthError()


async def require_admin(user: Principal = Depends(current_user)) -> Principal:
    if not user.admin:
        raise HTTPException(403, "Only a Navidrome administrator can do this")
    return user


# ---------------------------------------------------------------- rate limiting

class RateLimiter:
    """Sliding-window limiter, in memory (single sync-api process)."""

    def __init__(self):
        self._hits: dict[tuple[str, str], deque] = {}
        self._lock = threading.Lock()

    def check(self, bucket: str, key: str, limit: int, window: float, now: float | None = None) -> float | None:
        """None if allowed (and counted), else seconds to wait."""
        now = time.monotonic() if now is None else now
        with self._lock:
            q = self._hits.setdefault((bucket, key), deque())
            while q and q[0] <= now - window:
                q.popleft()
            if len(q) >= limit:
                return max(1.0, q[0] + window - now)
            q.append(now)
            if len(self._hits) > 5000:
                self._hits = {k: v for k, v in self._hits.items() if v}
            return None


limiter = RateLimiter()


def client_ip(request: Request) -> str:
    return request.client.host if request.client else "unknown"


def rate_limit(bucket: str, limit: int, window: float, per: str = "user"):
    """Dependency factory. per='user' keys on the caller (falls back to IP), per='ip' on the client address."""
    async def dep(request: Request):
        key = client_ip(request)
        if per == "user":
            q = request.query_params
            authz = request.headers.get("authorization", "")
            key = q.get("u") or (authz[-24:] if authz else None) or request.cookies.get(COOKIE, "")[-24:] or key
        wait = limiter.check(bucket, key, limit, window)
        if wait is not None:
            raise HTTPException(429, "Too many requests, slow down", headers={"Retry-After": str(int(wait) + 1)})
    return dep
