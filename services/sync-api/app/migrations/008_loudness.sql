-- Volume normalisation (like Spotify's): each song's loudness, measured once with FFmpeg's EBU R128
-- filter. Navidrome's files carry no ReplayGain tags, so the apps can't level songs without this.
CREATE TABLE IF NOT EXISTS song_loudness (
  song_id      TEXT PRIMARY KEY,               -- Navidrome song id
  path         TEXT,                           -- the file measured (measured again if the song's file changes)
  lufs         REAL,                           -- integrated loudness; NULL when it couldn't be measured
  peak_db      REAL,                           -- true peak, dBTP
  error        TEXT,
  measured_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
