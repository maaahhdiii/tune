"""Imports the user's Spotify library (information only, never audio) into Postgres.

Spotify Web API rules (verified against the live API on 2026-12-10):
  * GET /playlists/{id}/items returns the songs of every playlist in the user's library, owned or
    followed (the old GET /playlists/{id}/tracks answers 403). Each entry's track is under "item".
    Every playlist is requested; when Spotify refuses one, the exact HTTP status and reason are
    stored (contents_status / contents_error) instead of guessing from ownership.
  * local files and podcast episodes in a playlist have no Spotify track and are counted as skipped
  * batch endpoints (GET /tracks?ids=, /albums?ids=) are gone, so nothing here uses them
"""
import logging
import threading
from dataclasses import asdict, dataclass, field

from psycopg.types.json import Jsonb

from .. import db
from ..normalize import norm_key
from .client import SpotifyClient, SpotifyError

log = logging.getLogger(__name__)
_running = threading.Lock()


@dataclass
class Stats:
    api_calls: int = 0
    playlists_total: int = 0
    playlists_changed: int = 0
    playlists_unchanged: int = 0
    playlists_metadata_only: int = 0
    playlists_removed: int = 0
    playlist_items: int = 0
    skipped_items: int = 0          # podcasts, local files, unavailable tracks
    new_tracks: int = 0
    liked_total: int = 0
    liked_added: int = 0
    liked_removed: int = 0
    saved_albums: int = 0
    followed_artists: int = 0
    errors: list[str] = field(default_factory=list)


def _image(obj: dict | None) -> str | None:
    images = (obj or {}).get("images") or []
    return images[0]["url"] if images else None


class Importer:
    def __init__(self, client: SpotifyClient, user_id: str, stats: Stats):
        self.client = client
        self.user_id = user_id
        self.stats = stats

    def run(self) -> None:
        for step in (self.sync_playlists, self.sync_liked, self.sync_albums, self.sync_artists, self.sync_recent):
            try:
                step()
            except SpotifyError as e:
                log.exception("step %s failed", step.__name__)
                self.stats.errors.append(f"{step.__name__}: {e}")

    # ---------- upserts ----------
    def upsert_album(self, c, a: dict | None) -> str | None:
        if not a or not a.get("id"):
            return None
        c.execute("""
            INSERT INTO spotify_albums (spotify_id, name, artist_names, album_type, release_date,
                                        total_tracks, upc, image_url)
            VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
            ON CONFLICT (spotify_id) DO UPDATE SET
              name = EXCLUDED.name,
              artist_names = EXCLUDED.artist_names,
              album_type   = COALESCE(EXCLUDED.album_type, spotify_albums.album_type),
              release_date = COALESCE(EXCLUDED.release_date, spotify_albums.release_date),
              total_tracks = COALESCE(EXCLUDED.total_tracks, spotify_albums.total_tracks),
              upc          = COALESCE(EXCLUDED.upc, spotify_albums.upc),
              image_url    = COALESCE(EXCLUDED.image_url, spotify_albums.image_url),
              updated_at   = now()""",
            (a["id"], a.get("name") or "", [x["name"] for x in a.get("artists") or []],
             a.get("album_type"), a.get("release_date"), a.get("total_tracks"),
             (a.get("external_ids") or {}).get("upc"), _image(a)))
        return a["id"]

    def upsert_track(self, c, t: dict | None, album: dict | None = None) -> str | None:
        """Returns the track id, or None for things we don't import (podcasts, local files…)."""
        if not t or not t.get("id") or t.get("is_local") or t.get("type", "track") != "track":
            return None
        album = t.get("album") or album
        album_id = self.upsert_album(c, album)
        artists = t.get("artists") or []
        names = [a.get("name") or "" for a in artists]
        row = c.execute("""
            INSERT INTO spotify_tracks (spotify_id, isrc, title, artist_names, artist_ids, album_id,
                                        album_name, disc_number, track_number, duration_ms,
                                        explicit, image_url, norm_key)
            VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)
            ON CONFLICT (spotify_id) DO UPDATE SET
              isrc         = COALESCE(EXCLUDED.isrc, spotify_tracks.isrc),
              title        = EXCLUDED.title,
              artist_names = EXCLUDED.artist_names,
              artist_ids   = EXCLUDED.artist_ids,
              album_id     = COALESCE(EXCLUDED.album_id, spotify_tracks.album_id),
              album_name   = COALESCE(EXCLUDED.album_name, spotify_tracks.album_name),
              disc_number  = EXCLUDED.disc_number,
              track_number = EXCLUDED.track_number,
              duration_ms  = EXCLUDED.duration_ms,
              explicit     = EXCLUDED.explicit,
              image_url    = COALESCE(EXCLUDED.image_url, spotify_tracks.image_url),
              norm_key     = EXCLUDED.norm_key,
              origin       = 'spotify',
              updated_at   = now()
            RETURNING (xmax = 0) AS inserted""",
            (t["id"], (t.get("external_ids") or {}).get("isrc"), t.get("name") or "",
             names, [a.get("id") for a in artists if a.get("id")], album_id,
             (album or {}).get("name"), t.get("disc_number"), t.get("track_number"),
             t.get("duration_ms") or 0, t.get("explicit"), _image(album),
             norm_key(names[0] if names else "", t.get("name") or ""))).fetchone()
        if row["inserted"]:
            self.stats.new_tracks += 1
        return t["id"]

    # ---------- playlists ----------
    def sync_playlists(self) -> None:
        seen: list[str] = []
        for p in self.client.paginate("/me/playlists", {"limit": 50}):
            if not p or not p.get("id"):
                continue
            seen.append(p["id"])
            self.stats.playlists_total += 1
            owner = p.get("owner") or {}
            total = (p.get("items") or p.get("tracks") or {}).get("total")

            with db.conn() as c:
                prev = c.execute("SELECT contents_snapshot_id, contents_status FROM spotify_playlists WHERE spotify_id = %s",
                                 (p["id"],)).fetchone()
                self._upsert_playlist(c, p, total, source="library")
                c.execute("UPDATE spotify_playlists SET library_position = %s WHERE spotify_id = %s", (len(seen) - 1, p["id"]))
            if prev and prev["contents_snapshot_id"] == p.get("snapshot_id") and prev["contents_status"] in ("ok", "partial", "empty"):
                self.stats.playlists_unchanged += 1
                continue
            self._import_playlist_items(p["id"], p.get("snapshot_id"))

        with db.conn() as c:
            cur = c.execute("UPDATE spotify_playlists SET deleted = true, updated_at = now() "
                            "WHERE NOT deleted AND source = 'library' AND NOT (spotify_id = ANY(%s))", (seen,))
            self.stats.playlists_removed = cur.rowcount

    @staticmethod
    def _upsert_playlist(c, p: dict, total: int | None, source: str) -> None:
        owner = p.get("owner") or {}
        c.execute("""
            INSERT INTO spotify_playlists (spotify_id, name, description, owner_id, owner_name,
                                           snapshot_id, collaborative, public, total_items,
                                           image_url, deleted, source)
            VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, false, %s)
            ON CONFLICT (spotify_id) DO UPDATE SET
              name = EXCLUDED.name, description = EXCLUDED.description,
              owner_id = EXCLUDED.owner_id, owner_name = EXCLUDED.owner_name,
              snapshot_id = EXCLUDED.snapshot_id, collaborative = EXCLUDED.collaborative,
              public = EXCLUDED.public, total_items = EXCLUDED.total_items,
              image_url = EXCLUDED.image_url, deleted = false, updated_at = now(),
              -- a linked playlist the user later follows becomes part of the library
              source = CASE WHEN EXCLUDED.source = 'library' THEN 'library' ELSE spotify_playlists.source END""",
            (p["id"], p.get("name") or "", p.get("description"), owner.get("id") or "",
             owner.get("display_name"), p.get("snapshot_id") or "", bool(p.get("collaborative")),
             p.get("public"), total, _image(p), source))

    def _mark_unreadable(self, playlist_id: str, status: str, reason: str) -> None:
        self.stats.playlists_metadata_only += 1
        with db.conn() as c:
            cur = c.execute("SELECT contents_status FROM spotify_playlists WHERE spotify_id = %s", (playlist_id,)).fetchone()
            if cur and cur["contents_status"] == "file":
                # songs came from a file the user imported: keep them, but record why Spotify can't refresh them
                c.execute("UPDATE spotify_playlists SET contents_error = %s, contents_checked_at = now() WHERE spotify_id = %s",
                          (reason + " The songs shown come from the file you imported.", playlist_id))
                return
            c.execute("""UPDATE spotify_playlists SET contents_available = false, contents_snapshot_id = NULL,
                         contents_status = %s, contents_error = %s, contents_checked_at = now(), skipped_items = 0
                         WHERE spotify_id = %s""", (status, reason, playlist_id))
            c.execute("DELETE FROM spotify_playlist_tracks WHERE playlist_id = %s", (playlist_id,))

    def _import_playlist_items(self, playlist_id: str, snapshot_id: str | None) -> None:
        try:
            entries = list(self.client.paginate(f"/playlists/{playlist_id}/items", {"limit": 50}))
        except SpotifyError as e:
            status, reason = explain_playlist_error(e.status, e.message)
            self._mark_unreadable(playlist_id, status, reason)
            if status == "error":
                self.stats.errors.append(f"playlist {playlist_id}: {e}")
            return
        local = episodes = unavailable = 0
        with db.conn() as c:
            c.execute("DELETE FROM spotify_playlist_tracks WHERE playlist_id = %s", (playlist_id,))
            position = 0
            for e in entries:
                item = e.get("item") or e.get("track")
                track_id = self.upsert_track(c, item)
                if track_id is None:
                    if e.get("is_local") or (item or {}).get("is_local"):
                        local += 1
                    elif item and item.get("type") == "episode":
                        episodes += 1
                    else:
                        unavailable += 1
                    continue
                c.execute("INSERT INTO spotify_playlist_tracks (playlist_id, position, track_id, added_at) "
                          "VALUES (%s, %s, %s, %s)", (playlist_id, position, track_id, e.get("added_at")))
                position += 1
            skipped = local + episodes + unavailable
            status = "empty" if not entries else ("partial" if skipped else "ok")
            parts = [f"{n} {what}" for n, what in ((local, "local file(s) (they exist only on the device that added them)"),
                                                     (episodes, "podcast episode(s)"),
                                                     (unavailable, "song(s) Spotify no longer offers")) if n]
            reason = ("Not imported: " + ", ".join(parts) + ".") if parts else None
            c.execute("""UPDATE spotify_playlists SET contents_available = true, contents_snapshot_id = %s,
                         contents_status = %s, contents_error = %s, contents_checked_at = now(), skipped_items = %s
                         WHERE spotify_id = %s""", (snapshot_id, status, reason, skipped, playlist_id))
        self.stats.skipped_items += skipped
        self.stats.playlists_changed += 1
        self.stats.playlist_items += position

    def read_linked_playlist(self, playlist_id: str) -> dict:
        """Reads one playlist by id (a pasted link), stored as source='link' unless it's already in the library."""
        try:
            p = self.client.get(f"/playlists/{playlist_id}", {"fields": "id,name,description,owner(id,display_name),"
                                                                        "snapshot_id,collaborative,public,images,items(total),tracks(total)"})
        except SpotifyError as e:
            status, reason = explain_playlist_error(e.status, e.message)
            return {"status": status, "reason": reason}
        total = (p.get("items") or p.get("tracks") or {}).get("total")
        with db.conn() as c:
            self._upsert_playlist(c, p, total, source="link")
        self._import_playlist_items(p["id"], p.get("snapshot_id"))
        with db.conn() as c:
            row = c.execute("SELECT name, contents_status, contents_error FROM spotify_playlists WHERE spotify_id = %s",
                            (p["id"],)).fetchone()
        return {"status": row["contents_status"], "reason": row["contents_error"], "playlistId": p["id"], "name": row["name"]}

    # ---------- liked songs ----------
    def sync_liked(self) -> None:
        items = list(self.client.paginate("/me/tracks", {"limit": 50}))
        with db.conn() as c:
            before = {r["track_id"] for r in c.execute("SELECT track_id FROM spotify_liked_tracks")}
            c.execute("DELETE FROM spotify_liked_tracks")
            after = set()
            for it in items:
                track_id = self.upsert_track(c, it.get("track") or it.get("item"))
                if track_id is None or track_id in after:
                    continue
                after.add(track_id)
                c.execute("INSERT INTO spotify_liked_tracks (track_id, added_at) VALUES (%s, %s)",
                          (track_id, it.get("added_at")))
        self.stats.liked_total = len(after)
        self.stats.liked_added = len(after - before)
        self.stats.liked_removed = len(before - after)

    # ---------- saved albums ----------
    def sync_albums(self) -> None:
        seen: list[str] = []
        for it in self.client.paginate("/me/albums", {"limit": 50}):
            album = it.get("album")
            if not album or not album.get("id"):
                continue
            page = album.get("tracks") or {}
            tracks = list(page.get("items") or [])
            if page.get("next"):
                tracks += list(self.client.paginate(page["next"]))
            with db.conn() as c:
                self.upsert_album(c, album)
                c.execute("UPDATE spotify_albums SET saved = true, saved_at = %s WHERE spotify_id = %s",
                          (it.get("added_at"), album["id"]))
                for t in tracks:
                    self.upsert_track(c, t, album=album)
            seen.append(album["id"])
        with db.conn() as c:
            c.execute("UPDATE spotify_albums SET saved = false WHERE saved AND NOT (spotify_id = ANY(%s))",
                      (seen,))
        self.stats.saved_albums = len(seen)

    # ---------- recently played ----------
    def sync_recent(self) -> None:
        """Spotify keeps the last 50 plays; one request per sync."""
        items = (self.client.get("/me/player/recently-played", {"limit": 50}) or {}).get("items") or []
        with db.conn() as c:
            for it in items:
                tid = self.upsert_track(c, it.get("track"))
                if tid and it.get("played_at"):
                    c.execute("INSERT INTO spotify_recent_plays (played_at, track_id) VALUES (%s, %s) ON CONFLICT DO NOTHING",
                              (it["played_at"], tid))
            c.execute("""DELETE FROM spotify_recent_plays WHERE played_at < (SELECT min(played_at) FROM
                         (SELECT played_at FROM spotify_recent_plays ORDER BY played_at DESC LIMIT 200) x)""")

    # ---------- followed artists ----------
    def sync_artists(self) -> None:
        seen: list[str] = []
        with db.conn() as c:
            for a in self.client.paginate("/me/following", {"type": "artist", "limit": 50}, key="artists"):
                if not a or not a.get("id"):
                    continue
                c.execute("""
                    INSERT INTO spotify_artists (spotify_id, name, followed, genres, image_url)
                    VALUES (%s, %s, true, %s, %s)
                    ON CONFLICT (spotify_id) DO UPDATE SET name = EXCLUDED.name, followed = true,
                      genres = EXCLUDED.genres, image_url = EXCLUDED.image_url, updated_at = now()""",
                    (a["id"], a.get("name") or "", a.get("genres"), _image(a)))
                seen.append(a["id"])
            c.execute("UPDATE spotify_artists SET followed = false WHERE followed AND NOT (spotify_id = ANY(%s))",
                      (seen,))
        from ..follows import apply_after_sync      # artists followed or unfollowed in Tune
        apply_after_sync(seen)
        self.stats.followed_artists = len(seen)


def explain_playlist_error(status: int, message: str = "") -> tuple[str, str]:
    """(contents_status, reason shown to the user) for a Spotify error on a playlist."""
    detail = f" Spotify said: {message}" if message and message.lower() not in ("forbidden", "not found") else ""
    if status == 403:
        return "forbidden", ("Spotify refused to share this playlist's songs with this app (HTTP 403)." + detail +
                             " Spotify blocks some playlists (for example ones it generates for you) for apps in "
                             "Development Mode. You can import it from a Spotify data export or a CSV file instead.")
    if status == 404:
        return "not_found", ("Spotify says this playlist doesn't exist or isn't visible to your account (HTTP 404)." + detail +
                             " It may have been deleted or made private by its owner.")
    if status == 401:
        return "error", "Spotify rejected the app's authorization (HTTP 401). Reconnect Spotify."
    if status == 429:
        return "error", "Spotify rate limit reached (HTTP 429); it will be retried at the next sync."
    return "error", f"Spotify returned an error (HTTP {status or 'network'}).{detail} It will be retried at the next sync."


def is_running() -> bool:
    return _running.locked()


def mark_interrupted_runs() -> None:
    with db.conn() as c:
        c.execute("UPDATE sync_runs SET status = 'failed', finished_at = now(), "
                  "error = 'interrupted (service restarted)' WHERE status = 'running'")
        # a restart also stops a library match half way: without this the apps would show it as running forever
        c.execute("UPDATE match_runs SET status = 'failed', finished_at = now(), "
                  "error = 'interrupted (service restarted)' WHERE status = 'running'")


def run_sync(trigger: str) -> int | None:
    """Runs one full import. Returns the sync_runs id, or None if a sync is already running."""
    if not _running.acquire(blocking=False):
        return None
    try:
        with db.conn() as c:
            run_id = c.execute("INSERT INTO sync_runs (trigger) VALUES (%s) RETURNING id",
                               (trigger,)).fetchone()["id"]
        stats = Stats()
        client = SpotifyClient()
        status, error = "ok", None
        try:
            me = client.get("/me")
            Importer(client, me["id"], stats).run()
            if stats.errors:
                status, error = "partial", "\n".join(stats.errors[:20])
        except Exception as e:      # noqa: BLE001 - recorded in sync_runs
            log.exception("sync failed")
            status, error = "failed", f"{type(e).__name__}: {e}"
        finally:
            stats.api_calls = client.calls
            client.close()
        with db.conn() as c:
            c.execute("UPDATE sync_runs SET finished_at = now(), status = %s, stats = %s, error = %s "
                      "WHERE id = %s", (status, Jsonb(asdict(stats)), error, run_id))
        log.info("sync %s finished: %s %s", run_id, status, asdict(stats))
        return run_id
    finally:
        _running.release()
