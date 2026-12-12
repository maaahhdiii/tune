"""The queue must keep moving when a Soulseek user is offline (slskd answers 500) or one job misbehaves."""
import contextlib

import httpx
import pytest

from app import soulseek, songs
from app.songsource import NotFound, SourceError


def _slskd(monkeypatch, status, text):
    def handler(request):
        return httpx.Response(status, text=text)
    monkeypatch.setattr(soulseek, "_client", lambda: httpx.Client(base_url="http://slskd/api/v0", transport=httpx.MockTransport(handler)))


CAND = {"user": "BudgieSmuglr", "filename": "a\\song.mp3", "size": 5_000_000, "format": "mp3"}


def test_offline_user_is_a_dead_end_for_that_file_not_a_busy_server(monkeypatch):
    _slskd(monkeypatch, 500, "Soulseek.UserOfflineException: User BudgieSmuglr appears to be offline")
    with pytest.raises(NotFound, match="offline"):
        soulseek.enqueue(CAND)


def test_a_real_slskd_error_is_still_temporary(monkeypatch):
    _slskd(monkeypatch, 503, "Service Unavailable")
    with pytest.raises(SourceError) as e:
        soulseek.enqueue(CAND)
    assert e.value.temporary and not isinstance(e.value, NotFound)


@pytest.fixture()
def recorded(monkeypatch):
    calls = []
    monkeypatch.setattr(songs, "_update", lambda jid, **cols: calls.append(("update", cols)))
    monkeypatch.setattr(songs, "advance", lambda job, result, msg: calls.append(("advance", result, msg)) or result)
    monkeypatch.setattr(songs, "_temporary", lambda job, e: calls.append(("temporary", str(e))) or "retry")
    return calls


JOB = {"id": 1, "source": "soulseek", "attempts": 1, "pick": CAND, "candidates": []}


def test_busy_slskd_tries_the_next_file_then_retries_the_song_later(monkeypatch, recorded):
    def enqueue(cand):
        if cand["user"] == "busy":
            raise SourceError("slskd is busy (500)")
    monkeypatch.setattr(soulseek, "enqueue", enqueue)
    assert songs._soulseek_try_next(JOB, [{**CAND, "user": "busy"}, {**CAND, "user": "fine"}], None) == "downloading"
    assert recorded[-1][1]["pick"]["user"] == "fine"
    assert songs._soulseek_try_next(JOB, [{**CAND, "user": "busy"}], None) == "retry"
    assert recorded[-1][0] == "temporary"


def test_one_bad_job_never_stops_the_others(monkeypatch, recorded):
    jobs = [{**JOB, "id": 1, "pick": {**CAND, "user": "boom"}}, {**JOB, "id": 2, "pick": {**CAND, "user": "ok"}}]

    class Conn:
        def execute(self, *a, **k):
            return self
        def fetchall(self):
            return jobs
    monkeypatch.setattr(songs.db, "conn", lambda: contextlib.nullcontext(Conn()))

    def poll(cand):
        if cand["user"] == "boom":
            raise RuntimeError("unexpected")
        return ("waiting", 0.5)
    monkeypatch.setattr(soulseek, "poll", poll)
    songs.poll_soulseek()
    assert ("temporary", "unexpected") in recorded                     # the broken one is retried later
    assert any(c[0] == "update" and c[1].get("progress") == 0.5 for c in recorded)   # the other one still moved
