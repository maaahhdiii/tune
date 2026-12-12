from app import lyrics


def test_lrc_lines_are_timed_in_ms_and_sorted():
    text = "[ar:Someone]\n[00:12.34]Hello\n[01:02.5]World\n[00:05.00][00:30.00]Chorus\nno tag here\n[00:40]"
    assert lyrics.parse_lrc(text) == [
        {"start": 5000, "value": "Chorus"}, {"start": 12340, "value": "Hello"},
        {"start": 30000, "value": "Chorus"}, {"start": 40000, "value": ""}, {"start": 62500, "value": "World"}]


def test_plain_lyrics_keep_inner_blank_lines():
    assert lyrics.parse_plain("\n\nOne\r\n\r\nTwo\n\n") == [{"value": "One"}, {"value": ""}, {"value": "Two"}]


def test_records_prefer_synced_and_know_instrumentals():
    assert lyrics.from_record({"syncedLyrics": "[00:01.00]a", "plainLyrics": "a"})["synced"] is True
    assert lyrics.from_record({"syncedLyrics": None, "plainLyrics": "a\nb"}) == {
        "synced": False, "line": [{"value": "a"}, {"value": "b"}], "instrumental": False}
    assert lyrics.from_record({"instrumental": True})["instrumental"] is True
    assert lyrics.from_record({"plainLyrics": "  "}) is None


def test_titles_and_artists_are_simplified_for_search():
    assert lyrics.simple_title("Song (Remastered 2011)") == "Song"
    assert lyrics.simple_title("Song - Live at Wembley") == "Song"
    assert lyrics.simple_title("Song (feat. X)") == "Song"
    assert lyrics.simple_title("(Untitled)") == "(Untitled)"
    assert lyrics.main_artist("Myrath feat. Someone") == "Myrath"
    assert lyrics.main_artist("A, B") == "A"
    assert lyrics.main_artist("Malcolm X") == "Malcolm X"


def test_search_picks_close_length_and_synced_first():
    results = [
        {"id": 1, "duration": 250, "syncedLyrics": "[00:01.00]x"},      # too long
        {"id": 2, "duration": 201, "plainLyrics": "x"},
        {"id": 3, "duration": 198, "syncedLyrics": "[00:01.00]x"},
        {"id": 4, "duration": 200},                                        # no lyrics
    ]
    assert lyrics.best_match(results, 200)["id"] == 3
    assert lyrics.best_match(results[:2], 200)["id"] == 2
    assert lyrics.best_match([results[0]], 200) is None
    assert lyrics.best_match([results[0]], None)["id"] == 1


def test_lookup_falls_back_to_search(monkeypatch):
    calls = []

    class R:
        def __init__(self, code, body):
            self.status_code, self._body = code, body

        def json(self):
            return self._body

        def raise_for_status(self):
            pass

    def fake(path, params):
        calls.append((path, params))
        if path == "/get":
            return R(404, {"code": 404})
        if params["track_name"] == "Song":
            return R(200, [{"id": 9, "duration": 180, "plainLyrics": "la"}])
        return R(200, [])

    monkeypatch.setattr(lyrics, "_get", fake)
    rec = lyrics.lookup("Song (Remastered)", "Band feat. Guest", "Album", 181)
    assert rec["id"] == 9
    assert calls[0] == ("/get", {"track_name": "Song (Remastered)", "artist_name": "Band feat. Guest",
                                 "album_name": "Album", "duration": 181})
    assert [c[1]["track_name"] for c in calls[1:]] == ["Song (Remastered)", "Song"]
