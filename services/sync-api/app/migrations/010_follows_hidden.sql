-- Following or unfollowing an artist in Tune. Spotify's sync would undo it, so the choice is kept here and
-- applied after each sync, until Spotify itself changes (spotify_was: what Spotify said when you chose).
CREATE TABLE IF NOT EXISTS artist_follows (
  spotify_id  TEXT PRIMARY KEY,
  followed    BOOLEAN NOT NULL,
  spotify_was BOOLEAN NOT NULL,
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Songs a user hid ("Hide song"): the apps dim them and skip them when playing a list, radio or Autoplay.
CREATE TABLE IF NOT EXISTS hidden_songs (
  username  TEXT NOT NULL,
  song_id   TEXT NOT NULL,           -- Navidrome song id
  title     TEXT,
  artist    TEXT,
  hidden_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (username, song_id)
);
