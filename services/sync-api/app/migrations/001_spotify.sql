-- Milestone 2: Spotify library mirror + OAuth + sync history
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE oauth_tokens (
  id              SMALLINT PRIMARY KEY DEFAULT 1 CHECK (id = 1),   -- single user
  spotify_user_id TEXT NOT NULL,
  display_name    TEXT,
  refresh_token   BYTEA NOT NULL,                                 -- Fernet-encrypted
  access_token    BYTEA,                                          -- Fernet-encrypted
  expires_at      TIMESTAMPTZ,
  scopes          TEXT NOT NULL,
  updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE oauth_pkce (
  state      TEXT PRIMARY KEY,
  verifier   TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE spotify_artists (
  spotify_id TEXT PRIMARY KEY,
  name       TEXT NOT NULL,
  followed   BOOLEAN NOT NULL DEFAULT false,
  genres     TEXT[],
  image_url  TEXT,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE spotify_albums (
  spotify_id   TEXT PRIMARY KEY,
  name         TEXT NOT NULL,
  artist_names TEXT[] NOT NULL DEFAULT '{}',
  album_type   TEXT,
  release_date TEXT,
  total_tracks INT,
  upc          TEXT,
  image_url    TEXT,
  saved        BOOLEAN NOT NULL DEFAULT false,
  saved_at     TIMESTAMPTZ,
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE spotify_tracks (
  spotify_id   TEXT PRIMARY KEY,
  isrc         TEXT,
  title        TEXT NOT NULL,
  artist_names TEXT[] NOT NULL DEFAULT '{}',
  artist_ids   TEXT[] NOT NULL DEFAULT '{}',
  album_id     TEXT REFERENCES spotify_albums(spotify_id),
  album_name   TEXT,
  disc_number  INT,
  track_number INT,
  duration_ms  INT NOT NULL,
  explicit     BOOLEAN,
  image_url    TEXT,
  norm_key     TEXT NOT NULL,
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX spotify_tracks_isrc_idx ON spotify_tracks (isrc);
CREATE INDEX spotify_tracks_norm_trgm ON spotify_tracks USING gin (norm_key gin_trgm_ops);
CREATE INDEX spotify_tracks_album_idx ON spotify_tracks (album_id);

CREATE TABLE spotify_playlists (
  spotify_id           TEXT PRIMARY KEY,
  name                 TEXT NOT NULL,
  description          TEXT,
  owner_id             TEXT NOT NULL,
  owner_name           TEXT,
  snapshot_id          TEXT NOT NULL,
  contents_snapshot_id TEXT,              -- snapshot whose items are stored below
  contents_available   BOOLEAN NOT NULL DEFAULT false,  -- false: Spotify only gives metadata
  collaborative        BOOLEAN NOT NULL DEFAULT false,
  public               BOOLEAN,
  total_items          INT,
  image_url            TEXT,
  deleted              BOOLEAN NOT NULL DEFAULT false,
  updated_at           TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE spotify_playlist_tracks (
  playlist_id TEXT NOT NULL REFERENCES spotify_playlists(spotify_id) ON DELETE CASCADE,
  position    INT  NOT NULL,
  track_id    TEXT NOT NULL REFERENCES spotify_tracks(spotify_id),
  added_at    TIMESTAMPTZ,
  PRIMARY KEY (playlist_id, position)
);
CREATE INDEX spotify_playlist_tracks_track_idx ON spotify_playlist_tracks (track_id);

CREATE TABLE spotify_liked_tracks (
  track_id TEXT PRIMARY KEY REFERENCES spotify_tracks(spotify_id),
  added_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE sync_runs (
  id          BIGSERIAL PRIMARY KEY,
  trigger     TEXT NOT NULL,                       -- schedule | manual | login
  started_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  finished_at TIMESTAMPTZ,
  status      TEXT NOT NULL DEFAULT 'running',     -- running | ok | partial | failed
  stats       JSONB NOT NULL DEFAULT '{}'::jsonb,
  error       TEXT
);
CREATE INDEX sync_runs_started_idx ON sync_runs (started_at DESC);
