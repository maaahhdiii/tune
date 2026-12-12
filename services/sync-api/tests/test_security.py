import base64
import json
import time

import pytest
from fastapi import Depends, FastAPI
from fastapi.testclient import TestClient

from app import auth, logsafe
from app.auth import AuthError, Principal, RateLimiter, sign_access, verify_access


def test_access_token_roundtrip():
    tok = sign_access("panda", "sid-1", True)
    data = verify_access(tok)
    assert data["sub"] == "panda" and data["sid"] == "sid-1" and data["adm"] is True
    assert data["exp"] - data["iat"] == auth.ACCESS_TTL


def test_expired_token_rejected():
    tok = sign_access("panda", "sid-1", False, ttl=60, now=time.time() - 3600)
    with pytest.raises(AuthError) as e:
        verify_access(tok)
    assert e.value.status_code == 401 and "expired" in e.value.detail


@pytest.mark.parametrize("mutate", [
    lambda t: t[:-2] + ("AA" if not t.endswith("AA") else "BB"),                           # bad signature
    lambda t: ".".join([t.split(".")[0], base64.urlsafe_b64encode(json.dumps(
        {"sub": "panda", "sid": "s", "adm": True, "iat": 0, "exp": 9999999999, "typ": "access"}).encode()).decode().rstrip("="),
        t.split(".")[2]]),                                                                    # forged payload (admin escalation)
    lambda t: "not-a-token",
    lambda t: "",
])
def test_tampered_tokens_rejected(mutate):
    with pytest.raises(AuthError):
        verify_access(mutate(sign_access("panda", "sid-1", False)))


def test_refresh_style_token_cannot_be_used_as_access():
    tok = sign_access("panda", "sid", False)
    h, p, _ = tok.split(".")
    payload = json.loads(base64.urlsafe_b64decode(p + "=="))
    payload["typ"] = "refresh"
    import hashlib
    import hmac
    p2 = base64.urlsafe_b64encode(json.dumps(payload).encode()).decode().rstrip("=")
    sig = base64.urlsafe_b64encode(hmac.new(auth._signing_key(), f"{h}.{p2}".encode(), hashlib.sha256).digest()).decode().rstrip("=")
    with pytest.raises(AuthError):
        verify_access(f"{h}.{p2}.{sig}")


def test_rate_limiter_window():
    rl = RateLimiter()
    assert all(rl.check("b", "k", 3, 60, now=100 + i) is None for i in range(3))
    wait = rl.check("b", "k", 3, 60, now=103)
    assert wait is not None and 55 <= wait <= 60
    assert rl.check("b", "other", 3, 60, now=103) is None          # per key
    assert rl.check("b", "k", 3, 60, now=161) is None              # window slid


def test_redaction():
    line = ("GET /rest/stream?u=panda&t=0123456789abcdef0123456789abcdef&s=a1b2c3&id=9 "
            "Authorization: Bearer eyJhbGciOi.eyJzdWIi.c2lnbmF0dXJl apikey=SECRETKEY "
            '{"refreshToken": "abc123"} tune_sid=cookievalue X-Api-Key: deadbeef')
    out = logsafe.redact(line)
    for secret in ("0123456789abcdef0123456789abcdef", "a1b2c3", "SECRETKEY", "abc123", "cookievalue", "deadbeef",
                   "c2lnbmF0dXJl"):
        assert secret not in out
    assert "u=panda" in out and "id=9" in out                          # non-secrets stay readable


def test_json_log_line_is_redacted(caplog):
    import logging
    rec = logging.LogRecord("x", logging.INFO, "f", 1, "calling %s", ("http://nd/rest/ping?u=a&t=ffffffffffffffffffffffffffffffff&s=1",), None)
    out = json.loads(logsafe.JsonFormatter().format(rec))
    assert "ffffffff" not in out["message"] and out["level"] == "INFO"


# ---------------------------------------------------------------- endpoint behaviour (no DB: sessions faked)

@pytest.fixture
def app_client(monkeypatch):
    sessions = {"sid-admin": {"id": "sid-admin", "kind": "api", "username": "panda", "is_admin": True,
                              "subsonic": b"", "csrf_token": None, "expires_at": None, "revoked_at": None},
                "sid-user": {"id": "sid-user", "kind": "api", "username": "guest", "is_admin": False,
                             "subsonic": b"", "csrf_token": None, "expires_at": None, "revoked_at": None}}

    def fake_load(sid, kind):
        if sid not in sessions:
            raise AuthError("Session ended, sign in again")
        return sessions[sid]

    monkeypatch.setattr(auth, "_load_session", fake_load)
    monkeypatch.setattr(auth, "decrypt", lambda b: '{"u":"x","t":"y","s":"z"}')
    a = FastAPI()

    @a.get("/read")
    async def read(user: Principal = Depends(auth.current_user)):
        return {"user": user.username, "admin": user.admin}

    @a.post("/admin", dependencies=[Depends(auth.rate_limit("t-admin", 3, 60))])
    async def admin(user: Principal = Depends(auth.require_admin)):
        return {"ok": True}

    return TestClient(a)


def bearer(sid, admin=False, **kw):
    return {"Authorization": "Bearer " + sign_access("panda" if admin else "guest", sid, admin, **kw)}


def test_no_token_401(app_client):
    r = app_client.get("/read")
    assert r.status_code == 401 and "Bearer" in r.headers["www-authenticate"]


def test_invalid_and_expired_401(app_client):
    assert app_client.get("/read", headers={"Authorization": "Bearer garbage"}).status_code == 401
    assert app_client.get("/read", headers=bearer("sid-user", ttl=1, now=time.time() - 100)).status_code == 401
    assert app_client.get("/read", headers=bearer("sid-revoked")).status_code == 401       # signed, but session gone


def test_valid_token_and_admin_checks(app_client):
    assert app_client.get("/read", headers=bearer("sid-user")).json() == {"user": "guest", "admin": False}
    assert app_client.post("/admin", headers=bearer("sid-user")).status_code == 403
    assert app_client.post("/admin", headers=bearer("sid-admin", admin=True)).status_code == 200


def test_admin_flag_comes_from_session_not_token(app_client):
    # a token claiming admin for a non-admin session gives no admin rights
    forged = {"Authorization": "Bearer " + sign_access("guest", "sid-user", True)}
    assert app_client.post("/admin", headers=forged).status_code == 403


def test_repeated_requests_are_rate_limited(app_client):
    auth.limiter._hits.clear()
    h = bearer("sid-admin", admin=True)
    codes = [app_client.post("/admin", headers=h).status_code for _ in range(5)]
    assert codes[:3] == [200, 200, 200] and codes[3:] == [429, 429]
    r = app_client.post("/admin", headers=h)
    assert int(r.headers["retry-after"]) >= 1


def test_cookie_post_needs_csrf(monkeypatch):
    row = {"id": "w1", "kind": "web", "username": "panda", "is_admin": True, "subsonic": b"", "csrf_token": "tok",
           "expires_at": None, "revoked_at": None}
    monkeypatch.setattr(auth, "web_session_for", lambda request: row)
    monkeypatch.setattr(auth, "decrypt", lambda b: '{"u":"x","t":"y","s":"z"}')
    a = FastAPI()

    @a.post("/change")
    async def change(user: Principal = Depends(auth.require_admin)):
        return {"ok": True}

    c = TestClient(a, base_url="https://music.example.ts.net")
    c.cookies.set(auth.COOKIE, "anything")
    origin = {"Origin": "https://music.example.ts.net"}
    assert c.post("/change", headers=origin).status_code == 403                                     # no token
    assert c.post("/change", headers=origin | {"X-CSRF-Token": "wrong"}).status_code == 403
    assert c.post("/change", headers={"X-CSRF-Token": "tok", "Origin": "https://evil.example"}).status_code == 403
    assert c.post("/change", headers=origin | {"X-CSRF-Token": "tok"}).status_code == 200
    assert c.post("/change", data={"csrf": "tok"}, headers=origin).status_code == 200              # form field
