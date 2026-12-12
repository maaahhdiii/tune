-- What each user listened to, from both apps (nothing while a private session is on): Your stats and the
-- PC's Made for you are built from it. A song counts after 30 s of listening, like the phone's history.
CREATE TABLE IF NOT EXISTS listens (
  id          BIGSERIAL PRIMARY KEY,
  username    TEXT NOT NULL,
  song_id     TEXT NOT NULL,
  title       TEXT,
  artist      TEXT,
  artist_id   TEXT,
  album       TEXT,
  album_id    TEXT,
  genre       TEXT,
  cover_art   TEXT,
  listened_ms INT NOT NULL DEFAULT 0,
  played_at   TIMESTAMPTZ NOT NULL,
  device      TEXT,
  UNIQUE (username, song_id, played_at)
);
CREATE INDEX IF NOT EXISTS listens_user_time_idx ON listens (username, played_at DESC);
