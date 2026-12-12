-- Milestone 4: authentication sessions, playlist read status + file imports,
-- MusicBrainz identifiers, authorized-source checks and acquisition requests.
-- Additive: new tables/columns only; one NOT NULL relaxed (duration of file-imported tracks is often unknown).

-- ---------------------------------------------------------------- auth
CREATE TABLE auth_sessions (
  id                 UUID PRIMARY KEY,
  kind               TEXT NOT NULL CHECK (kind IN ('api', 'web')),
  username           TEXT NOT NULL,
  is_admin           BOOLEAN NOT NULL DEFAULT false,
  subsonic           BYTEA NOT NULL,          -- Fernet-encrypted {"u","t","s"}: lets the server act as this user in Navidrome
  refresh_hash       TEXT UNIQUE,             -- sha256 of the current refresh token (api) / session cookie (web)
  prev_refresh_hash  TEXT,                    -- the one it replaced: presenting it again means it was stolen -> revoke
  csrf_token         TEXT,                    -- web sessions only
  created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at         TIMESTAMPTZ NOT NULL,
  last_used_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  revoked_at         TIMESTAMPTZ,
  user_agent         TEXT
);
CREATE INDEX auth_sessions_prev_idx ON auth_sessions (prev_refresh_hash);
CREATE INDEX auth_sessions_user_idx ON auth_sessions (username);

-- Spotify login started by this (admin) web session; the callback must come back to the same session.
ALTER TABLE oauth_pkce ADD COLUMN session_id UUID;

-- ---------------------------------------------------------------- playlists
ALTER TABLE spotify_playlists
  ADD COLUMN source              TEXT NOT NULL DEFAULT 'library',  -- library (followed/owned) | link | file
  ADD COLUMN contents_status     TEXT NOT NULL DEFAULT 'unchecked',
      -- unchecked | ok | partial | empty | forbidden | not_found | error | file
  ADD COLUMN contents_error      TEXT,                              -- exact reason shown to the user
  ADD COLUMN contents_checked_at TIMESTAMPTZ,
  ADD COLUMN skipped_items       INT NOT NULL DEFAULT 0,
  ADD COLUMN import_format       TEXT;                              -- for source=file: spotify-export | csv | json | m3u | text

ALTER TABLE spotify_tracks
  ADD COLUMN origin              TEXT NOT NULL DEFAULT 'spotify',   -- spotify | file (id is "file:<hash>" when no Spotify id was given)
  ADD COLUMN mb_recording_ids    TEXT[] NOT NULL DEFAULT '{}',
  ADD COLUMN mb_release_group_id TEXT,
  ADD COLUMN mb_artist_id        TEXT,
  ADD COLUMN mb_status           TEXT,                              -- found | not_found | error | no_isrc
  ADD COLUMN mb_checked_at       TIMESTAMPTZ;
ALTER TABLE spotify_tracks ALTER COLUMN duration_ms DROP NOT NULL;

-- Every file the user uploaded (for idempotency: the same file twice updates instead of duplicating).
CREATE TABLE playlist_file_imports (
  id           BIGSERIAL PRIMARY KEY,
  file_name    TEXT NOT NULL,
  file_sha256  TEXT NOT NULL,
  format       TEXT NOT NULL,
  playlists    INT NOT NULL DEFAULT 0,
  tracks       INT NOT NULL DEFAULT 0,
  duplicates_removed INT NOT NULL DEFAULT 0,
  skipped      INT NOT NULL DEFAULT 0,
  imported_by  TEXT NOT NULL,
  imported_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  details      JSONB NOT NULL DEFAULT '{}'::jsonb
);

-- ---------------------------------------------------------------- matching
ALTER TABLE library_tracks ADD COLUMN mb_recording_id TEXT;
ALTER TABLE library_tracks ADD COLUMN path TEXT;
CREATE INDEX library_tracks_mb_idx ON library_tracks (mb_recording_id);

-- The user's decision on a match: approved (use this song), rejected (never propose this song again).
CREATE TABLE match_decisions (
  spotify_id   TEXT NOT NULL REFERENCES spotify_tracks(spotify_id) ON DELETE CASCADE,
  song_id      TEXT NOT NULL,
  decision     TEXT NOT NULL CHECK (decision IN ('approved', 'rejected')),
  decided_by   TEXT NOT NULL,
  decided_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (spotify_id, song_id)
);

-- Last state of the Navidrome library, to re-match when it changes.
CREATE TABLE library_state (
  id         SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),
  last_scan  TEXT,
  song_count INT,
  checked_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- acquisition
-- Result of searching authorized sources for an album (Creative Commons / public domain only).
CREATE TABLE source_checks (
  album_key   TEXT PRIMARY KEY,                 -- fold(artist) | fold(album)
  artist      TEXT NOT NULL,
  album       TEXT NOT NULL,
  status      TEXT NOT NULL CHECK (status IN ('found', 'not_found', 'error')),
  results     JSONB NOT NULL DEFAULT '[]'::jsonb,
  message     TEXT,
  checked_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- An album the user asked Tune to acquire (a track or playlist request becomes its albums).
CREATE TABLE acquisition_requests (
  id                   BIGSERIAL PRIMARY KEY,
  album_key            TEXT NOT NULL UNIQUE,
  artist               TEXT NOT NULL,
  album                TEXT NOT NULL,
  spotify_album_id     TEXT,
  mb_release_group_id  TEXT,
  lidarr_album_id      INT,
  lidarr_command_id    INT,
  monitored_by_tune    BOOLEAN NOT NULL DEFAULT false,   -- Tune turned monitoring on (so cancelling may turn it off)
  status               TEXT NOT NULL CHECK (status IN
                         ('pending', 'searching', 'downloading', 'awaiting_import', 'importing',
                          'imported', 'unavailable', 'failed', 'cancelled')),
  progress             REAL,
  message              TEXT,
  requested_by         TEXT NOT NULL,
  requested_from       TEXT,                    -- track:<id> | album:<id> | playlist:<id>
  attempts             INT NOT NULL DEFAULT 0,
  search_started_at    TIMESTAMPTZ,
  created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX acquisition_requests_status_idx ON acquisition_requests (status);
