import logging
import threading

from apscheduler.schedulers.background import BackgroundScheduler

from . import appsettings, db, loudness, matching, musicbrainz, navidrome, songs
from .spotify import oauth
from .spotify.importer import is_running, run_sync as _run_sync

log = logging.getLogger(__name__)
_scheduler: BackgroundScheduler | None = None
JOB_ID = "spotify-sync"


def run_sync(trigger: str) -> None:
    """Spotify import, then re-match against the local library (new tracks need a status)."""
    _run_sync(trigger)
    if navidrome.service_configured():
        matching.run_matching(f"after-{trigger}")


def _scheduled_match() -> None:
    if navidrome.service_configured():
        matching.run_matching("schedule")


def _library_watch() -> None:
    """Re-matches as soon as Navidrome's library changes (new import, deleted files, rescans)."""
    if not navidrome.service_configured():
        return
    try:
        st = navidrome.scan_status()
    except navidrome.NavidromeError:
        return
    if st.get("scanning"):
        return
    last, count = str(st.get("lastScan") or ""), int(st.get("count") or 0)
    with db.conn() as c:
        prev = c.execute("SELECT last_scan, song_count FROM library_state WHERE id = 1").fetchone()
        c.execute("""INSERT INTO library_state (id, last_scan, song_count, checked_at) VALUES (1, %s, %s, now())
                     ON CONFLICT (id) DO UPDATE SET last_scan = EXCLUDED.last_scan, song_count = EXCLUDED.song_count,
                     checked_at = now()""", (last, count))
    if prev and (prev["last_scan"] != last or prev["song_count"] != count):
        log.info("library changed, re-matching", extra={"songs_before": prev["song_count"], "songs_now": count})
        matching.trigger("library-change")


def _guard(name, fn):
    def run():
        try:
            out = fn()
            if out:
                log.info("%s: %s", name, out)
        except Exception:  # noqa: BLE001
            log.exception("%s failed", name)
    return run


def _scheduled_sync() -> None:
    if oauth.connection_info() is None:
        log.info("scheduled sync skipped: Spotify not connected")
        return
    run_sync("schedule")


def start(interval_hours: float) -> None:
    global _scheduler
    try:
        interval_hours = float(appsettings.get("sync_interval_hours"))     # set from the app, if ever
    except Exception:  # noqa: BLE001 - the env default still works without the table
        log.warning("using default sync interval")
    _scheduler = BackgroundScheduler(timezone="UTC")
    _scheduler.add_job(_scheduled_sync, "interval", hours=interval_hours, id=JOB_ID,
                       max_instances=1, coalesce=True)
    from datetime import datetime, timedelta, timezone
    _scheduler.add_job(_scheduled_match, "interval", minutes=30, id="library-match", max_instances=1, coalesce=True,
                       next_run_time=datetime.now(timezone.utc) + timedelta(seconds=20))
    soon = lambda s: datetime.now(timezone.utc) + timedelta(seconds=s)  # noqa: E731
    _scheduler.add_job(_library_watch, "interval", seconds=60, id="library-watch", max_instances=1, coalesce=True,
                       next_run_time=soon(30))
    _scheduler.add_job(_guard("musicbrainz", lambda: (s := musicbrainz.lookup_batch(95)) and any(s.values()) and s),
                       "interval", minutes=2, id="musicbrainz", max_instances=1, coalesce=True, next_run_time=soon(60))
    # Downloads, one song at a time (Soulseek, then YouTube).
    _scheduler.add_job(_guard("songs", songs.tick), "interval", seconds=30, id="songs", max_instances=1, coalesce=True,
                       next_run_time=soon(45))
    _scheduler.add_job(_guard("songs dedupe", songs.dedupe_queue), id="songs-dedupe", next_run_time=soon(40))
    _scheduler.add_job(_guard("songs auto", songs.auto_queue), "interval", minutes=5, id="songs-auto", max_instances=1,
                       coalesce=True, next_run_time=soon(150))
    # volume normalisation: measure songs' loudness a little at a time (quiet in the log; see loudness.tick)
    _scheduler.add_job(_guard("loudness", lambda: loudness.tick() and None), "interval", seconds=60, id="loudness",
                       max_instances=1, coalesce=True, next_run_time=soon(90))
    _scheduler.start()


def stop() -> None:
    if _scheduler:
        _scheduler.shutdown(wait=False)


def reschedule_sync(hours: float) -> None:
    if _scheduler and _scheduler.get_job(JOB_ID):
        _scheduler.reschedule_job(JOB_ID, trigger="interval", hours=hours)
        log.info("sync interval changed", extra={"hours": hours})


def next_run():
    job = _scheduler.get_job(JOB_ID) if _scheduler else None
    return job.next_run_time if job else None


def trigger_now(trigger: str = "manual") -> bool:
    """Starts a sync in the background. False if one is already running."""
    if is_running():
        return False
    threading.Thread(target=run_sync, args=(trigger,), daemon=True, name=f"sync-{trigger}").start()
    return True
