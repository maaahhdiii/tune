-- Instrument separation (stems.py + the stems-worker service): a song is split once into vocals, drums,
-- bass, guitar, piano and other; the apps mix those live. Stems are identified by the audio file's SHA-256,
-- so a file that changes is split again, and two song ids with the same file share one set of stems.

-- One row per request. At most one waiting/working job per song (the partial unique index).
CREATE TABLE IF NOT EXISTS stem_jobs (
  id            BIGSERIAL PRIMARY KEY,
  song_id       TEXT NOT NULL,
  title         TEXT,
  artist        TEXT,
  status        TEXT NOT NULL DEFAULT 'queued',      -- queued | processing | completed | failed | cancelled
  progress      REAL NOT NULL DEFAULT 0,             -- 0..1
  message       TEXT,
  file_hash     TEXT,                                -- set by the worker once it has read the file
  model         TEXT,
  requested_by  TEXT NOT NULL,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  started_at    TIMESTAMPTZ,
  finished_at   TIMESTAMPTZ,
  peak_mb       INT,                                 -- the worker's peak memory for this job
  seconds       REAL                                 -- how long the split took
);
CREATE UNIQUE INDEX IF NOT EXISTS stem_jobs_one_active ON stem_jobs (song_id) WHERE status IN ('queued', 'processing');
CREATE INDEX IF NOT EXISTS stem_jobs_status_idx ON stem_jobs (status, created_at);
CREATE INDEX IF NOT EXISTS stem_jobs_song_idx ON stem_jobs (song_id, created_at DESC);

-- Finished stems on disk (/stems/<file_hash>/), and which song ids use them.
CREATE TABLE IF NOT EXISTS stem_sets (
  file_hash   TEXT PRIMARY KEY,
  model       TEXT NOT NULL,
  manifest    JSONB NOT NULL,
  bytes       BIGINT NOT NULL DEFAULT 0,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  used_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS stem_songs (
  song_id     TEXT PRIMARY KEY,
  file_hash   TEXT NOT NULL REFERENCES stem_sets (file_hash) ON DELETE CASCADE,
  path        TEXT                                   -- library_tracks.path when split (a new file = split again)
);

-- Each person's mixer settings per song, and their named presets.
CREATE TABLE IF NOT EXISTS stem_mixes (
  username    TEXT NOT NULL,
  song_id     TEXT NOT NULL,
  settings    JSONB NOT NULL,
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (username, song_id)
);
CREATE TABLE IF NOT EXISTS stem_presets (
  username    TEXT NOT NULL,
  name        TEXT NOT NULL,
  settings    JSONB NOT NULL,
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (username, name)
);
