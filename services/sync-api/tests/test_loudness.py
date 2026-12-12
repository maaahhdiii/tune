from app import loudness

SUMMARY = """[Parsed_ebur128_0 @ 0x1] Summary:

  Integrated loudness:
    I:          -8.7 LUFS
    Threshold: -19.0 LUFS

  Loudness range:
    LRA:         5.1 LU

  True peak:
    Peak:        0.4 dBFS
"""


def test_parse_reads_the_summary():
    assert loudness.parse(SUMMARY) == (-8.7, 0.4)
    assert loudness.parse("nothing here") == (None, None)
    assert loudness.parse("I: -inf LUFS\nPeak: -inf dBFS") == (None, None)


def test_loud_songs_are_turned_down():
    assert loudness.gain_db(-8.7, 0.4) == -5.3


def test_quiet_songs_are_raised_without_clipping():
    assert loudness.gain_db(-20.0, -10.0) == 6.0          # capped at +6
    assert loudness.gain_db(-18.0, -2.0) == 1.0           # stops 1 dB under the peak
    assert loudness.gain_db(None, None) is None


def test_songs_are_read_from_navidrome(monkeypatch):
    monkeypatch.setattr(loudness.navidrome, "service_auth", lambda: {"u": "svc", "t": "tok", "s": "salt"})
    url = loudness.source_url("abc 1")
    assert url.startswith(loudness.navidrome.NAVIDROME_URL + "/rest/download?")
    assert "id=abc+1" in url and "u=svc" in url
