from app.normalize import clean_artist, clean_title, norm_key


def test_featuring_removed():
    assert clean_title("Song Name (feat. Someone)") == "song name"
    assert clean_title("Song Name [ft. A & B]") == "song name"
    assert clean_title("Song Name feat. Someone") == "song name"
    assert clean_title("Song Name (with Other Artist)") == "song name"


def test_remaster_removed():
    assert clean_title("Track - 2011 Remaster") == "track"
    assert clean_title("Track - Remastered 2009") == "track"
    assert clean_title("Track (Remastered)") == "track"
    assert clean_title("Track (2015 Mix)") == "track"


def test_real_variants_kept():
    assert clean_title("Track - Live") == "track live"
    assert clean_title("Track (Acoustic)") == "track acoustic"
    assert clean_title("Track (Some DJ Remix)") == "track some dj remix"


def test_accents_case_punctuation():
    assert clean_title("Café   Déjà-Vu!") == "cafe deja vu"
    assert clean_artist("Beyoncé") == "beyonce"
    assert clean_artist("Simon & Garfunkel") == "simon and garfunkel"
    assert clean_artist("The Example Band") == "example band"


def test_norm_key_equal_for_spotify_and_file_tags():
    assert norm_key("The Artist", "Song (feat. X) - 2012 Remaster") == norm_key("Artist", "Song")


def test_playlist_descriptions_become_plain_text():
    from app.normalize import plain_text
    assert plain_text("Updated with Jorge&#x27;s versions &amp; more") == "Updated with Jorge's versions & more"
    assert plain_text('Follow <a href="spotify:user:x">me</a>!') == "Follow me!"
    assert plain_text("") is None and plain_text(None) is None and plain_text("<br>") is None
