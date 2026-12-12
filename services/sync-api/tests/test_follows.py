from contextlib import contextmanager

from app import follows
from app.auth import Principal

me = Principal("panda", False, {"u": "panda", "t": "t", "s": "s"}, "bearer")


class Fake:
    """Just enough of spotify_artists and artist_follows for follows.py."""
    def __init__(self, artists):
        self.artists = dict(artists)          # id -> followed
        self.choices = {}                     # id -> (followed, spotify_was)

    def execute(self, sql, args=()):
        rows = []
        s = " ".join(sql.split())
        if s.startswith("SELECT followed FROM spotify_artists"):
            rows = [{"followed": self.artists[args[0]]}] if args[0] in self.artists else []
        elif s.startswith("SELECT spotify_was FROM artist_follows"):
            rows = [{"spotify_was": self.choices[args[0]][1]}] if args[0] in self.choices else []
        elif s.startswith("SELECT spotify_id, followed, spotify_was FROM artist_follows"):
            rows = [{"spotify_id": k, "followed": v[0], "spotify_was": v[1]} for k, v in self.choices.items()]
        elif s.startswith("DELETE FROM artist_follows"):
            self.choices.pop(args[0], None)
        elif s.startswith("INSERT INTO artist_follows"):
            self.choices[args[0]] = (args[1], self.choices.get(args[0], (None, args[2]))[1])
        elif s.startswith("UPDATE spotify_artists SET followed = %s, updated_at"):
            self.artists[args[1]] = args[0]
        elif s.startswith("UPDATE spotify_artists SET followed = %s WHERE"):
            self.artists[args[1]] = args[0]

        class R:
            def fetchone(self): return rows[0] if rows else None
            def fetchall(self): return rows
        return R()


def use(monkeypatch, fake):
    @contextmanager
    def conn():
        yield fake
    monkeypatch.setattr(follows.db, "conn", conn)


def spotify_sync(fake, followed_on_spotify):
    """What the importer does: Spotify's state, then Tune's choices on top."""
    for k in fake.artists:
        fake.artists[k] = k in followed_on_spotify
    follows.apply_after_sync(list(followed_on_spotify))


def test_unfollowing_survives_the_spotify_sync(monkeypatch):
    fake = Fake({"ado": True, "nin": False})
    use(monkeypatch, fake)
    follows.follow("ado", follows.Follow(on=False), me)
    follows.follow("nin", follows.Follow(on=True), me)
    spotify_sync(fake, {"ado"})
    assert fake.artists == {"ado": False, "nin": True}


def test_spotify_wins_once_it_changes(monkeypatch):
    fake = Fake({"ado": True})
    use(monkeypatch, fake)
    follows.follow("ado", follows.Follow(on=False), me)
    spotify_sync(fake, set())                 # unfollowed on Spotify too: the choice is no longer needed
    assert fake.choices == {}
    spotify_sync(fake, {"ado"})               # followed again on Spotify
    assert fake.artists["ado"] is True


def test_changing_your_mind_goes_back_to_spotify(monkeypatch):
    fake = Fake({"ado": True})
    use(monkeypatch, fake)
    follows.follow("ado", follows.Follow(on=False), me)
    follows.follow("ado", follows.Follow(on=True), me)
    assert fake.choices == {} and fake.artists["ado"] is True
