"""Following artists and hiding songs, from the apps.

  * Follow / unfollow an artist (`PUT /library/artists/{id}/follow`). The Spotify library is the household's,
    so this is too: it changes the artist's "followed" for everyone. Tune never writes to Spotify; the choice is
    kept in artist_follows and applied again after every Spotify sync, until the artist is followed or unfollowed
    on Spotify itself (then Spotify wins).
  * Hidden songs are per user (`/library/hidden`): the apps dim them in lists and skip them when they play a
    list, a radio, Autoplay or Smart Shuffle. Playing a hidden song by tapping it still works.
"""
from __future__ import annotations

import re

from fastapi import APIRouter, Depends, HTTPException
from pydantic import BaseModel, Field

from . import db
from .auth import Principal, current_user, rate_limit

router = APIRouter(prefix="/library", tags=["follows"])

_ID = re.compile(r"^[A-Za-z0-9_\-:.]{1,100}$")
MAX_HIDDEN = 5000


class Follow(BaseModel):
    on: bool


@router.put("/artists/{artist_id}/follow", dependencies=[Depends(rate_limit("follow", 300, 3600))])
def follow(artist_id: str, body: Follow, _: Principal = Depends(current_user)):
    if not _ID.match(artist_id):
        raise HTTPException(404, "Artist not found")
    with db.conn() as c:
        a = c.execute("SELECT followed FROM spotify_artists WHERE spotify_id = %s", (artist_id,)).fetchone()
        if not a:
            raise HTTPException(404, "Artist not found")
        prev = c.execute("SELECT spotify_was FROM artist_follows WHERE spotify_id = %s", (artist_id,)).fetchone()
        spotify_was = prev["spotify_was"] if prev else a["followed"]    # no choice kept yet: the table is Spotify's state
        if body.on == spotify_was:
            c.execute("DELETE FROM artist_follows WHERE spotify_id = %s", (artist_id,))     # back to what Spotify says
        else:
            c.execute("""INSERT INTO artist_follows (spotify_id, followed, spotify_was) VALUES (%s, %s, %s)
                         ON CONFLICT (spotify_id) DO UPDATE SET followed = EXCLUDED.followed, updated_at = now()""",
                      (artist_id, body.on, spotify_was))
        c.execute("UPDATE spotify_artists SET followed = %s, updated_at = now() WHERE spotify_id = %s", (body.on, artist_id))
    return {"followed": body.on}


def apply_after_sync(spotify_followed: list[str]) -> None:
    """Called by the Spotify sync once it has set "followed" from Spotify: puts Tune's choices back, and
    forgets the ones Spotify has changed since (followed or unfollowed there)."""
    seen = set(spotify_followed)
    with db.conn() as c:
        rows = c.execute("SELECT spotify_id, followed, spotify_was FROM artist_follows").fetchall()
        for r in rows:
            if (r["spotify_id"] in seen) != r["spotify_was"]:
                c.execute("DELETE FROM artist_follows WHERE spotify_id = %s", (r["spotify_id"],))
            else:
                c.execute("UPDATE spotify_artists SET followed = %s WHERE spotify_id = %s AND followed <> %s",
                          (r["followed"], r["spotify_id"], r["followed"]))


# ---------------------------------------------------------------- hidden songs

class Hide(BaseModel):
    title: str | None = Field(None, max_length=300)
    artist: str | None = Field(None, max_length=300)


@router.get("/hidden")
def hidden(user: Principal = Depends(current_user)):
    with db.conn() as c:
        rows = c.execute("""SELECT song_id, title, artist, hidden_at FROM hidden_songs WHERE username = %s
                            ORDER BY hidden_at DESC""", (user.username,)).fetchall()
    return {"songs": [{"id": r["song_id"], "title": r["title"], "artist": r["artist"],
                       "hiddenAt": r["hidden_at"].isoformat()} for r in rows]}


@router.put("/hidden/{song_id}", dependencies=[Depends(rate_limit("hide", 600, 3600))])
def hide(song_id: str, body: Hide, user: Principal = Depends(current_user)):
    if not _ID.match(song_id):
        raise HTTPException(422, "Not a song id")
    with db.conn() as c:
        n = c.execute("SELECT count(*) AS n FROM hidden_songs WHERE username = %s", (user.username,)).fetchone()["n"]
        if n >= MAX_HIDDEN:
            raise HTTPException(409, f"You can hide at most {MAX_HIDDEN} songs")
        c.execute("""INSERT INTO hidden_songs (username, song_id, title, artist) VALUES (%s, %s, %s, %s)
                     ON CONFLICT (username, song_id) DO UPDATE SET hidden_at = now()""",
                  (user.username, song_id, body.title, body.artist))
    return {"hidden": True}


@router.delete("/hidden/{song_id}")
def unhide(song_id: str, user: Principal = Depends(current_user)):
    with db.conn() as c:
        c.execute("DELETE FROM hidden_songs WHERE username = %s AND song_id = %s", (user.username, song_id))
    return {"hidden": False}
