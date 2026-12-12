import logging
from contextlib import asynccontextmanager
from pathlib import Path
from urllib.parse import urlencode

from fastapi import Depends, FastAPI, Form, HTTPException, Request
from fastapi.responses import HTMLResponse, JSONResponse, RedirectResponse
from fastapi.templating import Jinja2Templates
from pydantic import BaseModel

from . import logsafe

logsafe.setup()

from . import appsettings, auth, connect, db, follows, imports, library, listening, loudness, lyrics, missing, playlists, scheduler, songs, stems  # noqa: E402
from .auth import COOKIE, Principal, current_user, rate_limit, require_admin  # noqa: E402
from .config import get_settings  # noqa: E402
from .spotify import oauth  # noqa: E402
from .spotify.importer import is_running, mark_interrupted_runs  # noqa: E402

log = logging.getLogger("sync-api")
templates = Jinja2Templates(directory=Path(__file__).parent / "templates")


@asynccontextmanager
async def lifespan(_: FastAPI):
    s = get_settings()
    db.init(s.database_url)
    mark_interrupted_runs()
    scheduler.start(s.sync_interval_hours)
    log.info("sync-api ready", extra={"redirect_uri": s.redirect_uri})
    yield
    scheduler.stop()
    db.close()


def _back(msg: str | None = None, error: str | None = None) -> RedirectResponse:
    query = urlencode({k: v for k, v in {"msg": msg, "error": error}.items() if v})
    return RedirectResponse(get_settings().url("/" + (f"?{query}" if query else "")), 303)


# The API schema is not published (it would only help someone probing the server).
app = FastAPI(title="Music library sync", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)
for r in (library.router, loudness.router, playlists.router, follows.router, listening.router, imports.router, missing.router, songs.router, connect.router, stems.router, lyrics.router):
    app.include_router(r)


@app.middleware("http")
async def security_headers(request: Request, call_next):
    response = await call_next(request)
    response.headers.setdefault("X-Content-Type-Options", "nosniff")
    response.headers.setdefault("Referrer-Policy", "no-referrer")
    response.headers.setdefault("X-Frame-Options", "DENY")
    if request.url.path.startswith(("/auth", "/login", "/logout")) or "text/html" in response.headers.get("content-type", ""):
        response.headers["Cache-Control"] = "no-store"
    if request.query_params.get("t") and request.query_params.get("u"):
        response.headers["Deprecation"] = "true"     # Subsonic credentials in the URL: use POST /auth/token instead
    return response


@app.exception_handler(Exception)
async def unhandled(request: Request, exc: Exception):
    log.exception("unhandled error on %s %s", request.method, request.url.path)
    return JSONResponse({"detail": "Internal server error"}, 500)


def _counts() -> dict:
    with db.conn() as c:
        return c.execute("""
            SELECT
              (SELECT count(*) FROM spotify_playlists WHERE NOT deleted AND source <> 'file')       AS playlists,
              (SELECT count(*) FROM spotify_playlists WHERE NOT deleted AND contents_status IN ('ok','partial','empty')) AS playlists_with_songs,
              (SELECT count(*) FROM spotify_playlists WHERE NOT deleted AND contents_status IN ('forbidden','not_found','error','unchecked')) AS playlists_unreadable,
              (SELECT count(*) FROM spotify_playlists WHERE NOT deleted AND source = 'file')        AS playlists_from_files,
              (SELECT count(*) FROM spotify_tracks)                                              AS tracks,
              (SELECT count(*) FROM spotify_tracks WHERE isrc IS NOT NULL)                       AS tracks_with_isrc,
              (SELECT count(*) FROM spotify_liked_tracks)                                        AS liked,
              (SELECT count(*) FROM spotify_albums WHERE saved)                                  AS saved_albums,
              (SELECT count(*) FROM spotify_artists WHERE followed)                              AS followed_artists
        """).fetchone()


def _runs(limit: int = 10) -> list[dict]:
    with db.conn() as c:
        return c.execute("SELECT id, trigger, started_at, finished_at, status, stats, error "
                         "FROM sync_runs ORDER BY id DESC LIMIT %s", (limit,)).fetchall()


def _playlists() -> list[dict]:
    with db.conn() as c:
        return c.execute("""
            SELECT p.spotify_id, p.name, p.owner_name, p.source, p.contents_available, p.contents_status,
                   p.contents_error, p.contents_checked_at, p.total_items, p.skipped_items,
                   count(pt.track_id) AS stored_items
            FROM spotify_playlists p
            LEFT JOIN spotify_playlist_tracks pt ON pt.playlist_id = p.spotify_id
            WHERE NOT p.deleted GROUP BY p.spotify_id ORDER BY p.contents_status <> 'ok', lower(p.name)""").fetchall()


# ---------------------------------------------------------------- public

@app.get("/health")
def health():
    with db.conn() as c:
        c.execute("SELECT 1")
    return {"ok": True}


@app.get("/login", response_class=HTMLResponse)
def login_page(request: Request, error: str | None = None):
    return templates.TemplateResponse(request, "login.html", {"base": get_settings().base_path, "error": error})


@app.post("/login", dependencies=[Depends(rate_limit("web-login", 10, 900, per="ip"))])
def login_submit(request: Request, username: str = Form(..., max_length=100), password: str = Form(..., max_length=200)):
    s = get_settings()
    creds = auth.subsonic_from_password(username.strip(), password)
    try:
        admin = auth.navidrome_identity(creds["u"], creds["t"], creds["s"])
    except HTTPException as e:
        log.info("dashboard login failed", extra={"user": username.strip()[:40], "ip": auth.client_ip(request)})
        msg = "Wrong username or password." if e.status_code == 401 else e.detail
        return RedirectResponse(s.url("/login?" + urlencode({"error": msg})), 303)
    sess = auth.create_session("web", creds, admin, request.headers.get("user-agent"))
    resp = RedirectResponse(s.url("/"), 303)
    resp.set_cookie(COOKIE, sess["secret"], max_age=int(auth.WEB_TTL.total_seconds()), httponly=True,
                    secure=s.public_url.startswith("https://"), samesite="lax", path=s.base_path or "/")
    log.info("dashboard login", extra={"user": creds["u"], "admin": admin})
    return resp


@app.post("/logout")
def logout(user: Principal = Depends(current_user)):
    s = get_settings()
    if user.session_id:
        auth.revoke(user.session_id)
    resp = RedirectResponse(s.url("/login"), 303)
    resp.delete_cookie(COOKIE, path=s.base_path or "/")
    return resp


# ---------------------------------------------------------------- app tokens

class TokenRequest(BaseModel):
    username: str
    token: str | None = None      # Subsonic token md5(password + salt)
    salt: str | None = None
    password: str | None = None


class RefreshRequest(BaseModel):
    refreshToken: str


def _token_response(username: str, admin: bool, access: str, refresh: str) -> dict:
    return {"tokenType": "Bearer", "accessToken": access, "expiresIn": auth.ACCESS_TTL, "refreshToken": refresh,
            "username": username, "admin": admin}


@app.post("/auth/token", dependencies=[Depends(rate_limit("token", 10, 300, per="ip"))])
def issue_token(body: TokenRequest, request: Request):
    username = body.username.strip()
    if body.token and body.salt:
        creds = {"u": username, "t": body.token, "s": body.salt}
    elif body.password:
        creds = auth.subsonic_from_password(username, body.password)
    else:
        raise HTTPException(422, "Send username with token + salt, or with password")
    if not username or len(username) > 100:
        raise HTTPException(422, "Invalid username")
    admin = auth.navidrome_identity(creds["u"], creds["t"], creds["s"])
    sess = auth.create_session("api", creds, admin, request.headers.get("user-agent"))
    log.info("app session created", extra={"user": username, "admin": admin})
    return _token_response(username, admin, sess["access"], sess["secret"])


@app.post("/auth/refresh", dependencies=[Depends(rate_limit("refresh", 30, 300, per="ip"))])
def refresh_token(body: RefreshRequest):
    r = auth.refresh_session(body.refreshToken)
    return _token_response(r["username"], r["admin"], r["access"], r["secret"])


@app.post("/auth/logout")
def api_logout(user: Principal = Depends(current_user)):
    if user.session_id:
        auth.revoke(user.session_id)
    return {"signedOut": True}


@app.get("/auth/me")
def me(user: Principal = Depends(current_user)):
    return {"username": user.username, "admin": user.admin, "via": user.via}


# ---------------------------------------------------------------- dashboard + Spotify connection

@app.get("/", response_class=HTMLResponse)
def dashboard(request: Request, msg: str | None = None, error: str | None = None):
    s = get_settings()
    sess = auth.web_session_for(request)
    if not sess:
        return RedirectResponse(s.url("/login"), 303)
    return templates.TemplateResponse(request, "dashboard.html", {
        "base": s.base_path, "account": oauth.connection_info(), "counts": _counts(),
        "runs": _runs(), "running": is_running(), "next_run": scheduler.next_run(),
        "interval": s.sync_interval_hours, "redirect_uri": s.redirect_uri, "msg": msg, "error": error,
        "user": sess["username"], "admin": sess["is_admin"], "csrf": sess["csrf_token"], "playlists": _playlists(),
    })


@app.get("/status")
def status(_: Principal = Depends(current_user)):
    acct = oauth.connection_info()
    runs = _runs(1)
    return {
        "connected": acct is not None,
        "account": {"id": acct["spotify_user_id"], "name": acct["display_name"]} if acct else None,
        "running": is_running(),
        "next_run": scheduler.next_run(),
        "counts": _counts(),
        "last_run": runs[0] if runs else None,
    }


@app.get("/runs")
def runs(limit: int = 20, _: Principal = Depends(current_user)):
    return _runs(min(max(limit, 1), 200))


@app.get("/playlists")
def playlists(_: Principal = Depends(current_user)):
    return _playlists()


@app.get("/auth/login")
def spotify_login(user: Principal = Depends(require_admin)):
    if user.via != "cookie":
        raise HTTPException(400, "Connect Spotify from the web dashboard")
    return RedirectResponse(oauth.start_login(user.session_id), status_code=302)


@app.get("/auth/callback")
def callback(request: Request, code: str | None = None, state: str | None = None, error: str | None = None):
    if error or not code or not state:
        return _back(error=f"Spotify login cancelled ({error or 'no code'})")
    sess = auth.web_session_for(request)
    if not sess or not sess["is_admin"]:
        return RedirectResponse(get_settings().url("/login?" + urlencode({"error": "Sign in as an administrator first"})), 303)
    try:
        name = oauth.finish_login(code, state, str(sess["id"]))
    except Exception as e:      # noqa: BLE001 - shown to the user (no secrets in these messages)
        log.warning("spotify login failed: %s", type(e).__name__)
        return _back(error=str(e)[:200] if isinstance(e, ValueError) else "Spotify login failed")
    scheduler.trigger_now("login")
    return _back(msg=f"Connected as {name}. First import started.")


@app.post("/auth/disconnect", dependencies=[Depends(rate_limit("disconnect", 5, 3600))])
def disconnect(request: Request, user: Principal = Depends(require_admin)):
    oauth.disconnect()
    log.info("spotify disconnected", extra={"by": user.username})
    if "text/html" in request.headers.get("accept", ""):
        return _back(msg="Spotify disconnected")
    return {"connected": False}


class SettingsBody(BaseModel):
    syncIntervalHours: float | None = None
    songsAuto: bool | None = None         # download missing songs automatically (Soulseek, YouTube)
    songsPerHour: int | None = None
    songSources: list[str] | None = None  # order, e.g. ["soulseek", "youtube"]
    soulseekPrefer: str | None = None     # "mp3" | "flac"


def _settings_out() -> dict:
    v = appsettings.all_settings()
    return {"syncIntervalHours": v["sync_interval_hours"], "nextSync": scheduler.next_run(), "source": "Soulseek and YouTube",
            "songsAuto": v["songs_auto"], "songsPerHour": v["songs_per_hour"], "songSources": v["song_sources"],
            "songSourcesEnabled": songs.enabled_sources(), "soulseekPrefer": v["soulseek_prefer"]}


@app.get("/settings")
def get_app_settings(_: Principal = Depends(current_user)):
    return _settings_out()


@app.put("/settings", dependencies=[Depends(rate_limit("settings", 30, 3600))])
def put_app_settings(body: SettingsBody, user: Principal = Depends(require_admin)):
    before = appsettings.all_settings()
    after = appsettings.put({"sync_interval_hours": body.syncIntervalHours, "songs_auto": body.songsAuto, "songs_per_hour": body.songsPerHour,
                             "song_sources": body.songSources, "soulseek_prefer": body.soulseekPrefer}, user.username)
    if after["sync_interval_hours"] != before["sync_interval_hours"]:
        scheduler.reschedule_sync(float(after["sync_interval_hours"]))
    log.info("settings changed", extra={"by": user.username, "settings": after})
    return _settings_out()


@app.post("/now", dependencies=[Depends(rate_limit("sync-now", 6, 3600))])
def sync_now(request: Request, user: Principal = Depends(require_admin)):
    wants_html = "text/html" in request.headers.get("accept", "")
    if oauth.connection_info() is None:
        if wants_html:
            return _back(error="Connect Spotify first")
        return JSONResponse({"started": False, "reason": "not connected"}, 409)
    started = scheduler.trigger_now("manual")
    log.info("manual sync requested", extra={"by": user.username, "started": started})
    if wants_html:
        return _back(msg="Sync started" if started else "A sync is already running")
    return JSONResponse({"started": started}, 202 if started else 409)
