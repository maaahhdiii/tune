-- Spotify's playlist extras that Navidrome doesn't keep: a cover image you choose, collaborative
-- playlists, and how Your Library is arranged (pinned items and folders), shared by the phone and the PC.

CREATE TABLE IF NOT EXISTS playlist_covers (
  playlist_id  TEXT PRIMARY KEY,               -- Navidrome playlist id
  owner        TEXT NOT NULL,                  -- Navidrome username that set it (the playlist's owner)
  sha          TEXT NOT NULL UNIQUE,           -- sha256 of the image: its public, unguessable address
  mime         TEXT NOT NULL,
  data         BYTEA NOT NULL,
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Collaborative playlists: other Tune users may add and remove songs. The server makes the change
-- as the owner (with the owner's own signed-in session), since Navidrome only lets owners edit.
CREATE TABLE IF NOT EXISTS playlist_collab (
  playlist_id  TEXT PRIMARY KEY,
  owner        TEXT NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Your Library's arrangement: {"pins": [key...], "folders": [{"id","name","items":[key...]}]}.
-- Keys are the apps' library keys, e.g. "srv:playlist:<id>", "sp:playlist:<id>", "sp:liked:me".
CREATE TABLE IF NOT EXISTS library_layout (
  username     TEXT PRIMARY KEY,
  layout       JSONB NOT NULL,
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
