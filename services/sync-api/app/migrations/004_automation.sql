-- Runtime settings changed from the app (sync interval, automatic acquisition).
CREATE TABLE IF NOT EXISTS app_settings (
  key        TEXT PRIMARY KEY,
  value      JSONB NOT NULL,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_by TEXT
);

-- When a request failed for a temporary reason, the time it may be retried automatically.
ALTER TABLE acquisition_requests ADD COLUMN IF NOT EXISTS retry_after TIMESTAMPTZ;

-- Order of playlists in the user's Spotify library (as /me/playlists returns them).
ALTER TABLE spotify_playlists ADD COLUMN IF NOT EXISTS library_position INT;

-- Spotify's "recently played" (last 50 plays), refreshed each sync.
CREATE TABLE IF NOT EXISTS spotify_recent_plays (
  played_at TIMESTAMPTZ PRIMARY KEY,
  track_id  TEXT NOT NULL REFERENCES spotify_tracks(spotify_id) ON DELETE CASCADE
);
