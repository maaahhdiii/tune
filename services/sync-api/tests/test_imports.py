import io
import json
import zipfile

import pytest

from app.imports import ImportFormatError, parse_file, parse_playlist_link

SPOTIFY_EXPORT = {"playlists": [
    {"name": "Road Trip", "lastModifiedDate": "2026-01-02", "collaborators": [], "items": [
        {"track": {"trackName": "Stargazing", "artistName": "Myles Smith", "albumName": "Stargazing",
                   "trackUri": "spotify:track:0aB1cD2eF3gH4iJ5kL6mN7"}, "episode": None, "localTrack": None,
         "addedDate": "2026-01-01"},
        {"track": None, "episode": {"episodeName": "A podcast", "showName": "Show"}, "localTrack": None},
        {"track": {"trackName": "Stargazing", "artistName": "Myles Smith", "albumName": "Stargazing",
                   "trackUri": "spotify:track:0aB1cD2eF3gH4iJ5kL6mN7"}},                     # same song twice
        {"track": {"trackName": "Teeth", "artistName": "5 Seconds of Summer", "albumName": "Calm",
                   "trackUri": "spotify:track:1zZ1zZ1zZ1zZ1zZ1zZ1zZ1"}},
    ]},
    {"name": "Empty one", "lastModifiedDate": "2026-01-02", "items": []},
]}


def test_spotify_account_export_json():
    fmt, pls = parse_file("Playlist1.json", json.dumps(SPOTIFY_EXPORT).encode())
    assert fmt == "spotify-export"
    road = pls[0]
    assert road.name == "Road Trip"
    assert [(t.title, t.artists, t.album, t.spotify_id) for t in road.tracks] == [
        ("Stargazing", ["Myles Smith"], "Stargazing", "0aB1cD2eF3gH4iJ5kL6mN7"),
        ("Teeth", ["5 Seconds of Summer"], "Calm", "1zZ1zZ1zZ1zZ1zZ1zZ1zZ1")]
    assert road.duplicates_removed == 1 and road.skipped == 1
    assert pls[1].tracks == []


def test_your_library_json():
    data = {"tracks": [{"artist": "Echo Lali", "album": "La Valise aux mille voyages", "track": "Le vélo sauvage",
                        "uri": "spotify:track:2aaaaaaaaaaaaaaaaaaaaa"}], "albums": []}
    fmt, pls = parse_file("YourLibrary.json", json.dumps(data).encode())
    assert fmt == "spotify-export" and pls[0].name == "Liked Songs (Spotify export)"
    assert pls[0].tracks[0].title == "Le vélo sauvage" and pls[0].tracks[0].spotify_id == "2aaaaaaaaaaaaaaaaaaaaa"


def test_zip_export_reads_only_playlist_files():
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        z.writestr("Spotify Account Data/Playlist1.json", json.dumps(SPOTIFY_EXPORT))
        z.writestr("Spotify Account Data/StreamingHistory_music_0.json", "[{\"secret\": 1}]")
        z.writestr("Spotify Account Data/Userdata.json", "{\"email\": \"x\"}")
    fmt, pls = parse_file("my_spotify_data.zip", buf.getvalue())
    assert fmt == "spotify-export" and [p.name for p in pls] == ["Road Trip", "Empty one"]


EXPORTIFY = ('"Track URI","Track Name","Artist URI(s)","Artist Name(s)","Album URI","Album Name","Album Release Date",'
             '"Disc Number","Track Number","Track Duration (ms)","ISRC","Added At"\n'
             '"spotify:track:3bbbbbbbbbbbbbbbbbbbbb","Under Pressure","x","Queen,David Bowie","y","Hot Space","1982",'
             '"1","11","248000","GBUM71029604","2026-01-01"\n'
             '"spotify:track:4ccccccccccccccccccccc","Song 2","x","Blur","y","Blur","1997","1","2","121000","GBAYE9600212","2026-01-02"\n')


def test_exportify_csv():
    fmt, pls = parse_file("Workout.csv", EXPORTIFY.encode())
    assert fmt == "csv-exportify" and pls[0].name == "Workout"
    t = pls[0].tracks[0]
    assert (t.title, t.artists, t.album, t.isrc, t.duration_ms, t.spotify_id) == \
        ("Under Pressure", ["Queen", "David Bowie"], "Hot Space", "GBUM71029604", 248000, "3bbbbbbbbbbbbbbbbbbbbb")


def test_generic_csv_with_playlist_column_semicolon():
    text = "Playlist name;Title;Artist;Album;Duration\nChill;Petit ours;Echo Lali;La Valise;2:00\nParty;Song 2;Blur;Blur;121\n"
    fmt, pls = parse_file("export.csv", text.encode())
    assert fmt == "csv" and {p.name: [t.title for t in p.tracks] for p in pls} == {"Chill": ["Petit ours"], "Party": ["Song 2"]}
    assert pls[0].tracks[0].duration_ms == 120_000 and pls[1].tracks[0].duration_ms == 121_000


def test_csv_without_title_column_explains():
    with pytest.raises(ImportFormatError, match="title"):
        parse_file("x.csv", b"foo,bar\n1,2\n")


def test_generic_json_shapes():
    one = {"name": "Mine", "tracks": [{"title": "Hello", "artists": ["Adele"], "album": "25", "isrc": "gbbkS1500214",
                                       "durationMs": 295000}]}
    fmt, pls = parse_file("mine.json", json.dumps(one).encode())
    assert fmt == "json" and pls[0].tracks[0].isrc == "GBBKS1500214" and pls[0].tracks[0].duration_ms == 295000
    many = [one, {"name": "Two", "tracks": [{"name": "Shape of You", "artist": "Ed Sheeran"}]}]
    _, pls = parse_file("all.json", json.dumps(many).encode())
    assert [p.name for p in pls] == ["Mine", "Two"]
    webapi = {"name": "API", "tracks": {"items": [{"track": {"name": "Hello", "id": "5ddddddddddddddddddddd",
              "artists": [{"name": "Adele"}], "album": {"name": "25"}, "external_ids": {"isrc": "X1"}, "duration_ms": 1000}}]}}
    _, pls = parse_file("api.json", json.dumps(webapi).encode())
    t = pls[0].tracks[0]
    assert (t.title, t.artists, t.album, t.spotify_id) == ("Hello", ["Adele"], "25", "5ddddddddddddddddddddd")


def test_name_override_for_single_playlist():
    _, pls = parse_file("x.json", json.dumps({"tracks": [{"title": "A", "artist": "B"}]}).encode(), name="My name")
    assert pls[0].name == "My name"


def test_m3u_and_text():
    m3u = "#EXTM3U\n#PLAYLIST:Evening\n#EXTINF:210,Echo Lali - Le vélo sauvage\n/music/a.mp3\nC:\\Music\\03 - Blur - Song 2.mp3\n"
    fmt, pls = parse_file("evening.m3u8", m3u.encode())
    assert fmt == "m3u" and pls[0].name == "Evening"
    assert [(t.artists, t.title, t.duration_ms) for t in pls[0].tracks] == [
        (["Echo Lali"], "Le vélo sauvage", 210_000), (["Blur"], "Song 2", None)]
    fmt, pls = parse_file("list.txt", "Adele - Hello\nnot a song line\nAdele – Hello\n".encode())
    assert fmt == "text" and len(pls[0].tracks) == 1 and pls[0].duplicates_removed == 1 and pls[0].skipped == 1


def test_bad_inputs():
    with pytest.raises(ImportFormatError):
        parse_file("x.json", b"{not json")
    with pytest.raises(ImportFormatError):
        parse_file("x.zip", b"PK\x03\x04garbage")
    with pytest.raises(ImportFormatError):
        parse_file("big.csv", b"x" * (20 * 1024 * 1024 + 1))


def test_playlist_links():
    assert parse_playlist_link("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc") == "37i9dQZF1DXcBWIGoYBM5M"
    assert parse_playlist_link("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M") == "37i9dQZF1DXcBWIGoYBM5M"
    assert parse_playlist_link("https://open.spotify.com/intl-fr/playlist/37i9dQZF1DXcBWIGoYBM5M") == "37i9dQZF1DXcBWIGoYBM5M"
    assert parse_playlist_link("https://open.spotify.com/track/37i9dQZF1DXcBWIGoYBM5M") is None
