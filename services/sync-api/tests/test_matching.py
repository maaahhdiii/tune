from app.matching import AMBIGUOUS, MATCH, LibraryIndex, LocalTrack, SpotifyTrack, match_track, score
from app.normalize import clean_artist, clean_title, fold


def lt(song_id, title, artists, album=None, duration=None, isrc=()):
    return LocalTrack(song_id, title, tuple(artists) if isinstance(artists, (list, tuple)) else (artists,), album, duration, tuple(isrc))


def sp(title, artists, album=None, duration_ms=None, isrc=None, sid="sp1"):
    return SpotifyTrack(sid, title, tuple(artists) if isinstance(artists, (list, tuple)) else (artists,), album, duration_ms, isrc)


LIB = LibraryIndex([
    lt("a1", "Le Vélo sauvage", "Echo Lali", "La Valise aux mille voyages", 210, ["FRX450600002"]),
    lt("a2", "Petit ours", "Echo Lali", "La Valise aux mille voyages", 120),
    lt("b1", "Under Pressure", "Queen & David Bowie", "Hot Space", 248),
    lt("c1", "Song 2", "Blur", "Blur", 122),
    lt("c2", "Song 2", "Blur", "Best Of", 121),          # same recording on a compilation -> duplicate
    lt("d1", "Hello", "Adele", "25", 295),
    lt("e1", "Shape of You", "Ed Sheeran", "Divide", 233),
])


def test_fold_strips_accents_case_and_punctuation():
    assert fold("Bêtes pas si bêtes !") == "betes pas si betes"
    assert fold("  AC/DC  ") == "ac dc"
    assert clean_title("Song (feat. Someone) - Remastered 2011") == "song"
    assert clean_artist("The Beatles") == "beatles"


def test_isrc_match_wins():
    r = match_track(sp("Completely different", "Someone", isrc="frx450600002"), LIB)
    assert (r.status, r.song_id, r.method, r.confidence) == ("matched", "a1", "isrc", 1.0)


def test_exact_normalized_match_ignores_accents_and_feat():
    r = match_track(sp("Le Velo Sauvage (feat. X)", ["Echo Lali"], "La Valise aux Mille Voyages", 211_000), LIB)
    assert r.status == "matched" and r.song_id == "a1" and r.method == "exact" and r.confidence >= 0.95


def test_same_title_artist_other_album_is_normalized_not_exact():
    r = match_track(sp("Le Velo Sauvage", ["Echo Lali"], "Live in Paris", 211_000), LIB)
    assert r.status == "matched" and r.method == "normalized" and r.confidence < 0.99


def test_musicbrainz_recording_id_match():
    lib = LibraryIndex([LocalTrack("m1", "Totally different tag", ("X",), "Y", 200, (), "6f0d4ff2-0b52-4b9d-8f7e-1a1a1a1a1a1a")])
    s = SpotifyTrack("sp", "Real Title", ("Real Artist",), "Real Album", 200_000, None, ("6F0D4FF2-0B52-4B9D-8F7E-1A1A1A1A1A1A",))
    r = match_track(s, lib)
    assert (r.status, r.song_id, r.method) == ("matched", "m1", "musicbrainz")


def test_user_decisions():
    s = SpotifyTrack("sp", "Shape Of Yuo", ("Ed Sheeran",), None, 233_000, None, (), approved="d1")
    assert match_track(s, LIB).method == "user" and match_track(s, LIB).song_id == "d1"
    rejected = SpotifyTrack("sp", "Shape of You", ("Ed Sheeran",), "Divide", 233_000, rejected=frozenset({"e1"}))
    assert match_track(rejected, LIB).status == "missing"
    gone = SpotifyTrack("sp", "Song 2", ("Blur",), "Blur", 122_000, approved="deleted-song")
    assert match_track(gone, LIB).song_id == "c1"           # approved song no longer exists -> normal matching


def test_unknown_duration_from_imported_files():
    r = match_track(sp("Petit ours", "Echo Lali", None, None), LIB)
    assert r.status == "matched" and r.song_id == "a2" and r.method == "normalized"


def test_featured_artist_in_local_tag_still_matches():
    r = match_track(sp("Under Pressure", ["David Bowie"], "Hot Space", 248_000), LIB)
    assert r.status == "matched" and r.song_id == "b1"


def test_duplicates_are_reported_and_closest_duration_wins():
    r = match_track(sp("Song 2", "Blur", "Blur", 122_000), LIB)
    assert r.status == "matched" and r.song_id == "c1" and r.duplicate_ids == ["c2"]


def test_fuzzy_spelling_variation():
    r = match_track(sp("Shape Of Yuo", "Ed Sheeran", "÷ (Divide)", 233_000), LIB)
    assert r.status in ("matched", "ambiguous") and r.song_id == "e1"
    assert r.method == "fuzzy" and r.confidence >= AMBIGUOUS


def test_wrong_duration_is_not_a_match():
    r = match_track(sp("Hello", "Adele", "25", 400_000), LIB)
    assert r.status == "missing"


def test_missing_is_never_reported_as_matched():
    r = match_track(sp("Bohemian Rhapsody", "Queen"), LIB)
    assert r.status == "missing" and r.song_id is None


def test_same_title_other_artist_is_missing():
    assert match_track(sp("Hello", "Lionel Richie", None, 295_000), LIB).status == "missing"


def test_score_bounds():
    s = score(sp("Hello", "Adele", "25", 295_000), lt("x", "Hello", "Adele", "25", 295))
    assert MATCH <= s <= 1.0


def test_search_dedupe_prefers_playable_then_liked():
    from app.library import dedupe_tracks
    a = {"title": "Stargazing", "artists": ["Myles Smith"], "playable": False, "liked": False, "spotifyId": "1"}
    b = {"title": "Stargazing", "artists": ["Myles Smith"], "playable": False, "liked": True, "spotifyId": "2"}
    c = {"title": "Other", "artists": ["X"], "playable": True, "liked": False, "spotifyId": "3"}
    d = {"title": "STARGAZING!", "artists": ["myles smith"], "playable": True, "liked": False, "spotifyId": "4"}
    out = dedupe_tracks([a, b, c, d])
    assert [t["spotifyId"] for t in out] == ["4", "3"]


def test_track_number_on_the_same_album_is_supporting_evidence_only():
    from app.matching import LibraryIndex, LocalTrack, SpotifyTrack, match_track
    # tags spell the title differently; same album, same position, same length -> a match
    lib = LibraryIndex([LocalTrack("s1", "Pt 1 Intro", ("Broke For Free",), "Grass Hop", 200, (), None, 1)])
    sp = SpotifyTrack("x", "Part 1 - Intro", ("Broke For Free",), "Grass Hop", 200_000, track_number=1)
    assert match_track(sp, lib).status == "matched"
    # same position but a different length (live/edit): never matched on position alone
    sp_live = SpotifyTrack("y", "Part 1 - Intro", ("Broke For Free",), "Grass Hop", 260_000, track_number=1)
    assert match_track(sp_live, lib).status == "missing"
    # without the position the evidence is weaker (needs review at most)
    sp_nopos = SpotifyTrack("z", "Part 1 - Intro", ("Broke For Free",), "Grass Hop", 200_000)
    assert match_track(sp_nopos, lib).status != "matched" or match_track(sp_nopos, lib).confidence < match_track(sp, lib).confidence
