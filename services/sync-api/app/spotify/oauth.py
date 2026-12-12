"""Spotify OAuth 2.0 Authorization Code + PKCE (no client secret needed)."""
import base64
import hashlib
import logging
import secrets
import threading
from datetime import datetime, timedelta, timezone
from urllib.parse import urlencode

import httpx

from .. import db
from ..config import get_settings
from ..crypto import decrypt, encrypt

log = logging.getLogger(__name__)

AUTH_URL = "https://accounts.spotify.com/authorize"
TOKEN_URL = "https://accounts.spotify.com/api/token"
API_URL = "https://api.spotify.com/v1"
SCOPES = " ".join([
    "playlist-read-private",
    "playlist-read-collaborative",
    "user-library-read",
    "user-follow-read",
    "user-read-recently-played",
])


class NotConnected(Exception):
    """No (valid) Spotify authorization stored; the user must log in again."""


def start_login(session_id: str | None = None) -> str:
    """Spotify authorization URL. The state is bound to the dashboard session that started it."""
    s = get_settings()
    verifier = secrets.token_urlsafe(96)[:128]
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    state = secrets.token_urlsafe(24)
    with db.conn() as c:
        c.execute("DELETE FROM oauth_pkce WHERE created_at < now() - interval '15 minutes'")
        c.execute("INSERT INTO oauth_pkce(state, verifier, session_id) VALUES (%s, %s, %s)", (state, verifier, session_id))
    return AUTH_URL + "?" + urlencode({
        "client_id": s.spotify_client_id,
        "response_type": "code",
        "redirect_uri": s.redirect_uri,
        "code_challenge_method": "S256",
        "code_challenge": challenge,
        "state": state,
        "scope": SCOPES,
    })


def finish_login(code: str, state: str, session_id: str | None = None) -> str:
    """Exchange the code, store encrypted tokens. Returns the Spotify display name.
    The callback must arrive in the same dashboard session that started the login (login-CSRF protection)."""
    s = get_settings()
    with db.conn() as c:
        row = c.execute(
            "DELETE FROM oauth_pkce WHERE state = %s AND created_at > now() - interval '15 minutes' "
            "RETURNING verifier, session_id", (state,)).fetchone()
    if not row:
        raise ValueError("Login link expired or invalid. Please try again.")
    if row["session_id"] is None or str(row["session_id"]) != str(session_id):
        raise ValueError("This Spotify login was started in a different session. Please try again.")

    r = httpx.post(TOKEN_URL, timeout=20, data={
        "grant_type": "authorization_code",
        "code": code,
        "redirect_uri": s.redirect_uri,
        "client_id": s.spotify_client_id,
        "code_verifier": row["verifier"],
    })
    if r.status_code != 200:
        raise ValueError(f"Spotify refused the login (HTTP {r.status_code}).")
    tok = r.json()

    me = httpx.get(f"{API_URL}/me", timeout=20,
                   headers={"Authorization": f"Bearer {tok['access_token']}"})
    me.raise_for_status()
    me_json = me.json()
    _save(tok, user_id=me_json["id"], display_name=me_json.get("display_name"))
    return me_json.get("display_name") or me_json["id"]


def _save(tok: dict, user_id: str | None = None, display_name: str | None = None) -> None:
    expires_at = datetime.now(timezone.utc) + timedelta(seconds=int(tok.get("expires_in", 3600)) - 60)
    refresh = tok.get("refresh_token")
    with db.conn() as c:
        if user_id is not None:
            c.execute("""
                INSERT INTO oauth_tokens (id, spotify_user_id, display_name, refresh_token,
                                          access_token, expires_at, scopes, updated_at)
                VALUES (1, %s, %s, %s, %s, %s, %s, now())
                ON CONFLICT (id) DO UPDATE SET
                  spotify_user_id = EXCLUDED.spotify_user_id,
                  display_name    = EXCLUDED.display_name,
                  refresh_token   = EXCLUDED.refresh_token,
                  access_token    = EXCLUDED.access_token,
                  expires_at      = EXCLUDED.expires_at,
                  scopes          = EXCLUDED.scopes,
                  updated_at      = now()""",
                (user_id, display_name, encrypt(refresh), encrypt(tok["access_token"]),
                 expires_at, tok.get("scope", SCOPES)))
        else:
            # Refresh: Spotify may or may not rotate the refresh token.
            c.execute("""
                UPDATE oauth_tokens SET access_token = %s, expires_at = %s,
                  refresh_token = COALESCE(%s, refresh_token), updated_at = now()
                WHERE id = 1""",
                (encrypt(tok["access_token"]), expires_at, encrypt(refresh) if refresh else None))


def connection_info() -> dict | None:
    with db.conn() as c:
        row = c.execute("SELECT spotify_user_id, display_name, scopes, updated_at "
                        "FROM oauth_tokens WHERE id = 1").fetchone()
    return row


def disconnect() -> None:
    with db.conn() as c:
        c.execute("DELETE FROM oauth_tokens")


class TokenManager:
    """Hands out a valid access token, refreshing it when needed (thread-safe)."""

    _lock = threading.Lock()

    def access_token(self, force_refresh: bool = False) -> str:
        with self._lock:
            with db.conn() as c:
                row = c.execute("SELECT refresh_token, access_token, expires_at "
                                "FROM oauth_tokens WHERE id = 1").fetchone()
            if not row:
                raise NotConnected("Spotify account not connected")
            fresh = row["expires_at"] and row["expires_at"] > datetime.now(timezone.utc)
            if fresh and row["access_token"] and not force_refresh:
                return decrypt(row["access_token"])
            return self._refresh(decrypt(row["refresh_token"]))

    def _refresh(self, refresh_token: str) -> str:
        r = httpx.post(TOKEN_URL, timeout=20, data={
            "grant_type": "refresh_token",
            "refresh_token": refresh_token,
            "client_id": get_settings().spotify_client_id,
        })
        if r.status_code in (400, 401):
            log.error("refresh token rejected: %s", r.text[:200])
            raise NotConnected("Spotify authorization expired or revoked. Please reconnect.")
        r.raise_for_status()
        tok = r.json()
        _save(tok)
        return tok["access_token"]
