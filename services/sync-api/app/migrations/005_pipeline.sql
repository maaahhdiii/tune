-- Acquisition pipeline: complete request records (Lidarr ids, attempts, errors, imported files).
ALTER TABLE acquisition_requests
  ADD COLUMN IF NOT EXISTS lidarr_artist_id INT,
  ADD COLUMN IF NOT EXISTS last_attempt_at  TIMESTAMPTZ,              -- last time Tune asked Lidarr to search
  ADD COLUMN IF NOT EXISTS last_success_at  TIMESTAMPTZ,              -- last state update that wasn't an error
  ADD COLUMN IF NOT EXISTS last_error       TEXT,                     -- last error, kept after a later success
  ADD COLUMN IF NOT EXISTS imported_at      TIMESTAMPTZ,
  ADD COLUMN IF NOT EXISTS imported_files   JSONB NOT NULL DEFAULT '[]'::jsonb,   -- [{path, size, quality}] from Lidarr
  ADD COLUMN IF NOT EXISTS source_mode      TEXT;                     -- curated | indexers (what made Tune request it)

CREATE INDEX IF NOT EXISTS acquisition_requests_lidarr_album_idx ON acquisition_requests (lidarr_album_id);
CREATE INDEX IF NOT EXISTS acquisition_requests_attempt_idx ON acquisition_requests (last_attempt_at);
