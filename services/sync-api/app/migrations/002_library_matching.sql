-- Milestone 3: local library index, Spotify -> library matching, search, acquisition tracking.
-- Additive only: no existing table is changed.

-- Snapshot of the Navidrome library (refreshed by each matching run).
CREATE TABLE library_tracks (
  song_id      TEXT PRIMARY KEY,              -- Navidrome song id
  title        TEXT NOT NULL,
  artist       TEXT,
  artists      TEXT[] NOT NULL DEFAULT '{}',  -- OpenSubsonic "artists" (all credited artists)
  album        TEXT,
  album_id     TEXT,
  artist_id    TEXT,
  cover_art    TEXT,
  duration_s   INT,
  track        INT,
  year         INT,
  isrc         TEXT[] NOT NULL DEFAULT '{}',
  title_key    TEXT NOT NULL,                 -- normalize.clean_title(title)
  artist_keys  TEXT[] NOT NULL DEFAULT '{}',  -- normalize.clean_artist(...) for each credited artist
  album_key    TEXT,
  seen_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX library_tracks_isrc_idx ON library_tracks USING gin (isrc);
CREATE INDEX library_tracks_title_idx ON library_tracks (title_key);
CREATE INDEX library_tracks_album_idx ON library_tracks (album_id);

-- One row per Spotify track: the result of the last matching run.
CREATE TABLE track_matches (
  spotify_id     TEXT PRIMARY KEY REFERENCES spotify_tracks(spotify_id) ON DELETE CASCADE,
  status         TEXT NOT NULL CHECK (status IN ('matched', 'ambiguous', 'missing')),
  song_id        TEXT,                          -- best local song (NULL when missing)
  confidence     REAL NOT NULL DEFAULT 0,       -- 0..1
  method         TEXT,                          -- isrc | exact | fuzzy
  duplicate_ids  TEXT[] NOT NULL DEFAULT '{}',  -- other local songs that are the same recording
  candidates     JSONB NOT NULL DEFAULT '[]'::jsonb,  -- top alternatives (for ambiguous)
  matched_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX track_matches_status_idx ON track_matches (status);

CREATE TABLE match_runs (
  id          BIGSERIAL PRIMARY KEY,
  trigger     TEXT NOT NULL,
  started_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  finished_at TIMESTAMPTZ,
  status      TEXT NOT NULL DEFAULT 'running',   -- running | ok | failed
  stats       JSONB NOT NULL DEFAULT '{}'::jsonb,
  error       TEXT
);

-- Accent/punctuation-folded text of every Spotify item, for search (rebuilt after each sync).
CREATE TABLE spotify_search (
  kind       TEXT NOT NULL CHECK (kind IN ('track', 'album', 'artist', 'playlist')),
  spotify_id TEXT NOT NULL,
  text       TEXT NOT NULL,
  PRIMARY KEY (kind, spotify_id)
);
CREATE INDEX spotify_search_trgm ON spotify_search USING gin (text gin_trgm_ops);

-- Spotify playlists the user copied into Navidrome (per Navidrome user).
CREATE TABLE playlist_imports (
  spotify_playlist_id  TEXT NOT NULL REFERENCES spotify_playlists(spotify_id) ON DELETE CASCADE,
  navidrome_user       TEXT NOT NULL,
  navidrome_playlist_id TEXT NOT NULL,
  matched              INT NOT NULL DEFAULT 0,
  total                INT NOT NULL DEFAULT 0,
  imported_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (spotify_playlist_id, navidrome_user)
);

-- Completed downloads the acquisition worker tried to import (manual torrents Lidarr didn't grab).
CREATE TABLE acquisition_imports (
  torrent_hash TEXT PRIMARY KEY,
  name         TEXT NOT NULL,
  status       TEXT NOT NULL CHECK (status IN ('pending', 'imported', 'failed')),
  message      TEXT,
  attempts     INT NOT NULL DEFAULT 0,
  files        INT NOT NULL DEFAULT 0,
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
