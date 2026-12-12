-- Per-song sources (Soulseek through slskd, then YouTube through noTube), for songs Lidarr's album
-- pipeline doesn't deliver. One job per song; it walks through its sources in order until one works.
-- Files are saved, tagged with the Spotify metadata, under /music/Tune/<artist>/<album>/.
CREATE TABLE IF NOT EXISTS song_jobs (
  id            BIGSERIAL PRIMARY KEY,
  spotify_id    TEXT UNIQUE REFERENCES spotify_tracks(spotify_id) ON DELETE CASCADE,  -- NULL: a bare YouTube link
  title         TEXT NOT NULL,
  artists       TEXT[] NOT NULL DEFAULT '{}',
  album         TEXT,
  duration_ms   INT,
  sources       TEXT[] NOT NULL,                  -- planned order, e.g. {soulseek,youtube}
  source        TEXT NOT NULL,                    -- the source being tried now (or the last one tried)
  youtube_url   TEXT,                             -- a link the user gave (search is skipped)
  status        TEXT NOT NULL DEFAULT 'queued',   -- queued | searching | downloading | done | not_found | failed | cancelled
  message       TEXT,
  attempts      INT NOT NULL DEFAULT 0,           -- tries of the current source (temporary errors)
  next_try_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  pick          JSONB,                            -- what the current source chose (video, or Soulseek user + file)
  candidates    JSONB NOT NULL DEFAULT '[]',      -- Soulseek: remaining files to try if this one fails
  tried         JSONB NOT NULL DEFAULT '[]',      -- [{source, result, message, at}]
  progress      REAL,
  file_path     TEXT,
  file_size     BIGINT,
  file_format   TEXT,
  origin        TEXT NOT NULL DEFAULT 'manual',   -- manual | auto | link
  requested_by  TEXT,
  started_at    TIMESTAMPTZ,
  finished_at   TIMESTAMPTZ,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS song_jobs_todo_idx ON song_jobs (status, next_try_at);
CREATE INDEX IF NOT EXISTS song_jobs_started_idx ON song_jobs (started_at);
