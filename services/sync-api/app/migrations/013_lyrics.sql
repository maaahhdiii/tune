-- Lyrics found on LRCLIB (lyrics.py), kept so each song is looked up once. A row with no lines means
-- nothing was found (looked up again after a while); instrumental songs are remembered as such.
CREATE TABLE IF NOT EXISTS song_lyrics (
  song_id      TEXT PRIMARY KEY,
  source       TEXT NOT NULL,              -- 'lrclib' or 'none'
  synced       BOOLEAN NOT NULL DEFAULT FALSE,
  instrumental BOOLEAN NOT NULL DEFAULT FALSE,
  lines        JSONB NOT NULL DEFAULT '[]',
  lrclib_id    BIGINT,
  fetched_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
