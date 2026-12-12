# Tune: architecture

Tune is a personal, self-hosted music service that looks and works like Spotify.

- **Spotify** provides the *library information*: playlists, liked songs, saved albums, followed artists, recently played, and catalog search. It is used only through the official Web API, and no audio ever comes from it.
- **Navidrome** holds and streams the *audio*. Everything you play comes from files on your own server.
- **Tune's server (sync-api)** joins the two. It imports your Spotify library, matches each Spotify song to a file Navidrome has, and downloads missing songs one at a time from Soulseek, then YouTube. It also relays Tune Connect between your devices.
- **The apps** are an Android app and a Windows app. They show your Spotify library and the whole Spotify catalog. Songs on your server play, and the others can be downloaded.

> You are responsible for having the right to download and keep the music you fetch with Tune.

This document describes the system as of **December 2026**. How to install and update it is in [deploy/README.md](../deploy/README.md).

---

## 1. Components

```
                ┌──────────────────── Proxmox VE host ────────────────────┐
                │  music folder (bind-mounted into the container)          │
                │                                                          │
                │  ┌────────── LXC 113 (Debian 12 + Docker) ───────────┐  │
 Android app ─┐ │  │                                                    │  │
 Windows app ─┼─────▶ caddy :443 (Tailscale HTTPS) ─┬─▶ /       navidrome │  │
 Browser ─────┘ │  │                                └─▶ /sync/* sync-api  │  │
  (Tailscale)   │  │                                                    │  │
                │  │  sync-api ──▶ Spotify Web API (OAuth, your account)  │  │
                │  │     │   ├──▶ slskd ──▶ Soulseek network             │  │
                │  │     │   └──▶ yt-dlp + FFmpeg ──▶ YouTube            │  │
                │  │     ▼                                              │  │
                │  │  postgres          /srv/music ──▶ navidrome (scan)  │  │
                │  └────────────────────────────────────────────────────┘  │
                └──────────────────────────────────────────────────────────┘
```

| Service | Image / tech | Job | Limits |
|---|---|---|---|
| `caddy` | caddy:2-alpine | HTTPS with Tailscale certificates. Routes `/sync/*` to sync-api and everything else to Navidrome. Tokens and cookies are redacted from its access log. | 0.25 CPU, 96 MB |
| `navidrome` | deluan/navidrome | Scans `/srv/music`, streams, OpenSubsonic API, playlists, stars, scrobbles | 1 CPU, 384 MB |
| `postgres` | postgres:16-alpine | All of Tune's state | 0.5 CPU, 256 MB |
| `sync-api` | Python 3.12, FastAPI, psycopg 3, APScheduler, httpx, yt-dlp, FFmpeg | Spotify import, catalog search, matching, song downloads, Tune Connect relay, small web dashboard | 0.5 CPU, 320 MB |
| `slskd` | slskd/slskd | Soulseek client that sync-api drives through its REST API (optional: YouTube works alone) | 0.5 CPU, 256 MB |
| `stems-worker` | Python 3.12, ONNX Runtime (CPU), NumPy, FFmpeg | Splits songs into stems for the instrument mixer (section 7d). Compose profile `stems` | 1.5 CPU, 1280 MB, no swap, OOM score 1000 |
| Android app | Kotlin, Compose, Material 3, Hilt, Retrofit, Room, Media3, WorkManager | Phone client | n/a |
| Windows app | Electron 45, React 19, Vite, TypeScript | PC client | n/a |

Remote access is **only through Tailscale**: no router ports are opened. Both apps point at `https://<host>.<tailnet>.ts.net`.

The host is small: the container has about 2.5 GB of RAM (raised from 1 GB for the stems worker), the host 3.8 GB in total, and the disk is nearly full. Check `/proc/pressure/memory` before heavy work on it, and keep build caches off the container.

### Paths inside the container

| Path | What |
|---|---|
| `/srv/stack` | `deploy/` (compose file, Caddyfile, scripts) and `.env` (secrets: Postgres password, Spotify client id, token key, Soulseek account) |
| `/srv/stack/data/*` | Persistent data for navidrome, postgres, caddy and slskd. Postgres data must stay uid 70 and Navidrome uid 1000, so never `chown -R` it. |
| `/srv/services/sync-api` | sync-api source; the image is built from here |
| `/srv/music` | The music library. Navidrome reads it, and Tune's downloads go to `/srv/music/Tune/<artist>/<album>/` |
| `/srv/backups` | Nightly dumps from `deploy/scripts/backup.sh` |

---

## 2. How a song gets onto your server

```mermaid
sequenceDiagram
    participant S as Spotify Web API
    participant API as sync-api
    participant DB as postgres
    participant SL as slskd / YouTube
    participant N as navidrome
    participant A as apps

    API->>S: sync every N hours (or "Sync now")
    S-->>API: playlists, liked, albums, artists, recently played
    API->>DB: upsert spotify_* tables (playlists re-read only when snapshot_id changed)
    API->>DB: match each song against Navidrome's songs (library_tracks → track_matches)
    A->>API: Download (a song, album, playlist, artist, liked, or everything)
    API->>DB: song_jobs (one per song; the same song on another release is never queued twice)
    API->>SL: every 30 s: search, pick the best file or video, download
    API->>API: tag with Spotify metadata (ISRC, cover…), save to /srv/music/Tune/…
    N->>N: watcher picks the file up
    API->>N: library watch (60 s) sees the change and re-matches
    A->>N: the song is playable: stream it
```

---

## 3. sync-api modules

| Module | What it does |
|---|---|
| `main.py` | App, login and token routes, dashboard, `/status`, `/settings`, `/now` (sync now) |
| `auth.py` | Navidrome-backed sign-in, access and refresh tokens, cookie sessions with CSRF, rate limits |
| `spotify/oauth.py`, `client.py`, `importer.py` | Spotify OAuth (PKCE, encrypted refresh token), API client with retry/back-off, and the library import |
| `catalog.py` | The whole Spotify catalog: search (songs, albums, artists, playlists), album and artist pages, other people's public playlists. Results are stored with origin `catalog`. |
| `library.py` | `/library/*`: home feed, search, Spotify playlist/album/artist/liked pages, save a playlist to Navidrome |
| `playlists.py` | `/library/playlists/*` and `/library/layout`: playlist cover pictures, collaborative playlists, and Your Library's pins and folders (section 7) |
| `loudness.py` | `/library/loudness`: volume normalisation. Measures each song's loudness once (section 7a) and gives the apps the gain to play it at |
| `follows.py` | `/library/artists/{id}/follow` and `/library/hidden`: following artists and hidden songs (section 7b) |
| `stems.py` | `/stems/*`: the instrument mixer's split jobs, the stems files, each user's mix per song and presets, the stems cache and the on/off switch (section 7d) |
| `lyrics.py` | `GET /library/lyrics/{id}`: the file's own lyrics (Navidrome), else LRCLIB's (lrclib.net; only title, artist, album and length are sent, generic User-Agent), kept in `song_lyrics`; songs not found are retried after 14 days. Setting `lyrics_online` turns the lookups off |
| `listening.py` | `/library/listens`, `/library/stats`, `/library/mixes` and `/library/prompt-playlist`: the listening log both apps send, Your stats, Made for you on the PC, and playlists from a prompt (section 7c) |
| `imports.py` | Playlist import from files (Spotify export zip, CSV/Exportify, JSON, M3U, text) and from a pasted Spotify link |
| `matching.py`, `normalize.py`, `musicbrainz.py` | Spotify → Navidrome matching (section 5) and text normalisation. MusicBrainz looks up recording ids. |
| `missing.py` | `/missing/*`: per-track state (in library, needs review, missing, queued, downloading…), approve/reject a match |
| `songs.py` | Download engine and `/songs/*` (section 4) |
| `soulseek.py`, `youtube.py`, `songsource.py` | The two download sources and what they share |
| `connect.py` | Tune Connect WebSocket relay (section 8) |
| `scheduler.py` | Background jobs (below) |
| `appsettings.py` | Settings the admin changes from the app (`app_settings` table) |
| `logsafe.py`, `crypto.py`, `db.py`, `config.py` | JSON logs with secrets redacted, Fernet encryption, connection pool + migrations, environment settings |

**Background jobs** (`scheduler.py`):

| Job | How often |
|---|---|
| Spotify sync | Every `sync_interval_hours` (default 6, 1–168) |
| Full re-match | Every 30 min |
| Library watch | Every 60 s; re-matches when Navidrome's song count or last scan changes |
| MusicBrainz lookups | Every 2 min, 95 tracks per batch |
| Song downloads (`songs.tick`) | Every 30 s |
| Automatic mode (`songs.auto_queue`) | Every 5 min |
| Duplicate cleanup (`songs.dedupe_queue`) | Once, 40 s after start |
| Loudness measuring (`loudness.tick`) | Every 60 s, at most 20 s of work each time |

**Database:** the schema is in `services/sync-api/app/migrations/*.sql`, applied in order at start-up and recorded in `schema_migrations`.

| Migration | Tables |
|---|---|
| 001 | oauth tokens, `spotify_*` (artists, albums, tracks, playlists, playlist_tracks, liked_tracks), `sync_runs` |
| 002 | `library_tracks` (Navidrome's songs), `track_matches`, `match_runs`, `playlist_imports` |
| 003–004 | `auth_sessions`, `playlist_file_imports`, `match_decisions`, `library_state`, `app_settings`, `spotify_recent_plays` |
| 006 | `song_jobs` |
| 007 | `playlist_covers`, `playlist_collab`, `library_layout` |
| 008–009 | `song_loudness` (009 clears the failed first run, see 7a) |
| 010 | `artist_follows`, `hidden_songs` |
| 011 | `listens` |
| 012 | `stem_jobs`, `stem_sets`, `stem_songs`, `stem_mixes`, `stem_presets` (instrument mixer) |
| 013 | `song_lyrics` (lyrics found on LRCLIB, and songs it does not know) |

`acquisition_requests`, `acquisition_imports` and `source_checks` (from 002–005) belonged to the removed album pipeline (section 13). They are no longer written to.

---

## 4. Song downloads (`songs.py`)

**One job per song.** Each job moves through these states:

```
queued → searching → downloading → done   (file saved; Navidrome + the matcher make it playable)
                  ↘ source doesn't have it / keeps failing → next source → … → not_found | failed
```

- **Sources and their order.** The `song_sources` setting decides the order; the default is Soulseek, then YouTube. A source is skipped when it isn't configured.
  - **Soulseek** (slskd). sync-api searches for 25 s and ranks files. A file must:
    - be MP3 of 192 kbps or better, or FLAC (preferred format: `soulseek_prefer`);
    - have the title words in its name and the artist or album in its folder;
    - be within a few seconds of Spotify's length;
    - not be another version (live, remix, cover…).

    Users with a free slot and fast uploads rank first. Up to 6 candidates are kept per song. A transfer that stays remotely queued for 20 min, or makes no progress for 10 min, moves on to the next candidate.
  - **YouTube** (yt-dlp, then FFmpeg to MP3 at VBR quality 2). The search is "artist - title". A video is accepted when:
    - at least 75% of the title words are in its title;
    - its length is close to Spotify's;
    - it isn't a cover, live, karaoke, slowed or similar version (unless the Spotify title says so).

    Any listed artist counts. When the video writes names in another script (Spotify says "Masayuki Suzuki", the channel says "鈴木雅之"), the artist check is neutral instead of a penalty. "Artist - Topic" channels and "official audio" uploads get a bonus.
- **The file.** It is tagged with the Spotify metadata (title, artists, album, track/disc number, year, ISRC, cover) and saved as `/srv/music/Tune/<album artist>/<album>/<NN - title>.<mp3|flac>`.
- **Limits:**
  - one search or conversion at a time;
  - `songs_per_hour` (default 40) background starts per hour; songs someone picked aren't held back by this;
  - at most 3 Soulseek transfers at once;
  - nothing starts while the music disk has under 3 GB free.
- **Order:** songs someone picked (Download, a YouTube link) go first, then "Download all/liked", then automatic mode.
- **Errors:**
  - temporary errors (slskd busy, network) retry with back-off;
  - an offline Soulseek user only skips that user's file;
  - one broken transfer never stops the others;
  - when YouTube asks the server to prove it isn't a bot, YouTube downloads pause for an hour.
- **One download per song.** Spotify lists the same recording on the single, the album, the remaster, the deluxe edition and compilations, each under its own track id. Those are *twins*: the same first artist and title (`normalize.song_key`: feat./remaster notes stripped, every script kept) with lengths within 15 s.
  - Queueing a twin of a song that is already queued or saved does nothing. If the twin was picked by hand, the existing job moves to the front.
  - Before a download, the worker checks again: if a twin is saved, it reuses that file; if a twin is downloading, it waits.
  - The Missing list shows a twin's state, and the one file matches every release.
  - Live versions, remixes and radio edits of a different length stay separate songs.
- **Automatic mode** (`songs_auto`, on by default) keeps up to 20 missing songs queued, liked songs first. It never re-queues a song someone cancelled.

**API** (`/sync/songs`; changes need an admin):

| Endpoint | What |
|---|---|
| `GET /songs/summary` | Counts, enabled sources, Soulseek login, free disk |
| `GET /songs/jobs?status=` | Jobs with source, pick, progress and what each source said |
| `POST /songs/requests {kind, id, sources?}` | `kind`: track / playlist / album / artist / liked / all. A playlist may also be someone else's public playlist. |
| `POST /songs/links {url, spotifyId?}` | Use this YouTube video for a song (fixes a wrong pick), or add any video |
| `POST /songs/jobs/{id}/retry`, `DELETE /songs/jobs/{id}?deleteFile=` | Retry or cancel a job |
| `GET /songs/search/youtube`, `GET /songs/search/soulseek` | What Tune would pick, for checking |

**Settings** (`GET/PUT /sync/settings`):
- `syncIntervalHours`
- `songsAuto`
- `songsPerHour` (1–200)
- `songSources`
- `soulseekPrefer` (`mp3` or `flac`)

---

## 5. Matching (Spotify song → Navidrome song)

Evidence, best first:
1. your own approve/reject decision;
2. same ISRC;
3. same MusicBrainz recording id;
4. same artist + title + album;
5. same artist + title on another album;
6. fuzzy title/artist/album with a duration check.
   - A score of 0.86 or more is a match.
   - A score from 0.70 to 0.86 is **needs review**; Tune never auto-accepts these.
   - Same album + track number + length is supporting evidence. It never overrides a length difference over 15 s, so a live version, edit or remix isn't taken for the studio song.

Only a match to a song Navidrome really has counts as playable. Several files of the same recording are reported as duplicates of the chosen one.

**Track states** (`missing.STATES`):

| State | Meaning |
|---|---|
| in_library | Playable |
| needs_review | Ambiguous match, waiting for your decision |
| missing | Not on the server |
| queued / searching / downloading | A download job is working on it |
| scanning | Saved; waiting for Navidrome (30 min grace) |
| imported | Saved, but the file didn't match this song |
| unavailable | No source had it |
| failed | The download failed |

---

## 6. Search and the Spotify catalog (`catalog.py`, `library.search`)

- **Search** covers the whole Spotify catalog in Spotify's order: songs, albums, artists and **people's public playlists**. Each song says whether it plays now; the rest can be downloaded.
  - Spotify pads small result pages with unrelated popular songs, so results without the query's words are dropped (`library.relevant`).
  - The same song or album released several times is shown once.
  - Only when Spotify can't be searched does Tune fall back to your library.
- **Album and artist pages** load from Spotify when needed and are cached for 6 hours.
- **Other people's playlists:** `GET /library/spotify/playlists/{id}` reads any public playlist that isn't in your library.
  - Up to 1,000 songs are read, 50 per call, a few calls at a time.
  - The result is cached for 30 min. A 442-song playlist takes about 2.4 s the first time.
  - Its songs are stored as catalog songs, so they don't fill the Missing list unless downloaded.
  - "Save as server playlist" (admins) adds it to your library as a *link* playlist.
- **Spotify's limits for apps like Tune** (Development Mode, February 2026): the owner needs Premium, there are at most 5 users and 1 Client ID, and fewer endpoints are allowed. Checked on this server:

| Works | Refused |
|---|---|
| `/search` (at most 10 per call) for track, album, artist, playlist | Searching for users: there is no `user` search type |
| `/playlists/{id}` and `/playlists/{id}/items` of public playlists | `/users/{id}` and `/users/{id}/playlists` (403), so user profiles can't be shown |
| `/albums`, `/artists`, `/tracks`, the `/me/*` library endpoints | Spotify's own editorial and algorithmic playlists (404 since late 2024) |

Tune never scrapes Spotify's website or uses its private web-player API.

---

## 7. Playlists and imports

- **Your playlists** are read through `/playlists/{id}/items`, whether you own or follow them, and only when `snapshot_id` changed. Each records a `contents_status` (ok / partial / empty / forbidden / not_found / error / file) and the exact reason.
- **Where else playlists come from:**
  - a pasted Spotify link (`POST /library/playlists/link`, source `link`);
  - a file (`POST /library/imports`, source `file`): Spotify data export zip, CSV (including Exportify), JSON, M3U, plain text.

  File imports are idempotent. A file fills in a Spotify playlist only when Spotify refused to share its songs.
- **Save as server playlist** (`POST /library/spotify/playlists/{id}/import`) writes the playable songs to a Navidrome playlist in Spotify order, for other Subsonic apps.
- **Your own (Navidrome) playlists** are edited by the apps through Subsonic: name and description (`updatePlaylist` name/comment), public or private (`public`), order (`createPlaylist` with `playlistId`), removing several songs at once (repeated `songIndexToRemove`), Duplicate (a new playlist with the same songs, description and picture, named "… (copy)").
- **What Navidrome can't keep** is in `playlists.py` (migration 007), shared by the phone and the PC:
  - *Cover pictures.* `PUT /library/playlists/{id}/cover` takes a JPEG/PNG/WebP of at most 700 KB (the apps send a 640 px square JPEG); only the owner may set it. `?copy_from=<id>` reuses another playlist's picture (Duplicate). Pictures are served without sign-in at `/library/covers/<sha256>`: the address is the picture's hash, so it can't be guessed, and it is cached for good. `GET /library/playlists/extras` lists every playlist's picture and which are collaborative.
  - *Collaborative playlists.* `PUT /library/playlists/{id}/collaborative` (owner only; it also makes the playlist public so the others see it). Other users add and remove songs with `POST /library/playlists/{id}/songs`; Navidrome only lets owners edit, so the server makes the change with the owner's most recent signed-in session (`auth_sessions`). If the owner has no live session, the answer is 409 ("needs to open Tune once"). Removals name the song expected at each position, and a changed list is refused (409).
  - *Your Library layout.* `GET/PUT /library/layout`: `{"pins": [key…], "folders": [{"id","name","items":[key…]}]}`, at most 4 pins. Keys are the apps' library keys: `sp:playlist:<id>`, `sp:album:<id>`, `sp:artist:<id>`, `srv:playlist:<id>`, `srv:album:<id>`, `srv:artist:<id>`, `folder:<id>`. A key sits in one folder at most; folders don't nest.

### 7a. Playback: volume normalisation, crossfade, Autoplay, Smart Shuffle

- **Volume normalisation** (`loudness.py`, both apps; on by default, Settings → Normalize volume).
  - Navidrome's files carry no ReplayGain tags, so the server measures each song once. FFmpeg's EBU R128 filter (`ebur128=peak=sample`) reads the original file from Navidrome's `/rest/download` with the service account. Navidrome's Subsonic `path` is a made-up "Artist/Album/NN - Title" name, so the files can't be opened from disk.
  - It runs at `nice 19`, for at most 20 s a minute, inside sync-api's 0.5-CPU limit, which works out to about 2 songs a minute. Results go to `song_loudness`; a song is measured again if its path changes.
  - `GET /library/loudness?ids=a,b` returns `{"gains": {id: dB}, "target": -14}` for the measured songs and puts the rest first in line. `GET /library/loudness/summary` returns `{total, measured}`.
  - Gain = -14 LUFS (Spotify's "Normal") minus the song's loudness. It is capped at +6 dB, a boost stops 1 dB under the song's peak, and the most it cuts is -15 dB.
  - The PC multiplies the `<audio>` volume. The phone lowers loud songs with the player volume and raises quiet ones with a `LoudnessEnhancer` on the audio session.
  - A gain that arrives mid-song is applied at the next song, not as a sudden jump.
- **Crossfade** (Settings, 1–12 s, off by default).
  - PC (`player.ts`): the old `<audio>` element is kept as a "tail" and fades out while a new element plays the next song (equal-power fade).
  - Phone (`player/PlaybackEffects.kt`): 6 s before the fade, a second ExoPlayer is prepared on the same audio session (so the equalizer applies), without audio focus of its own, at the point the fade starts. When the fade begins, it plays the end of the old song while the main player moves to the next one.
  - There is no crossfade with repeat-one, with "sleep at end of song", or at the end of the queue.
- **Autoplay** (on by default): when two songs or fewer are left and repeat is off, about 25 songs like the last one are added, from song radio. They are labelled "Autoplay" in the queue, and songs you add go in before them.
- **Smart Shuffle:** the shuffle button cycles off → shuffle → Smart Shuffle (shown with a sparkle). Smart Shuffle adds about one suggestion (`getSimilarSongs` of up to 5 songs in the queue) for every 3 songs still to come, labelled "Smart Shuffle". Turning it off removes them.
- **Private session:**
  - PC: the avatar menu or Settings.
  - Phone: Profile → Private session, shown as a lock on the profile picture.

  While it is on, nothing is added to Recently played or play history and nothing is scrobbled.

### 7b. Library: following artists, hidden songs, downloads on the PC

- **Follow / unfollow an artist:** the button on an artist page, on both apps.
  - The Spotify library is the household's, so this changes the artist for everyone.
  - Tune never writes to Spotify. The choice is kept in `artist_follows` with what Spotify said at the time (`spotify_was`). `importer.sync_artists` calls `follows.apply_after_sync` after every sync to put it back.
  - Once the artist is followed or unfollowed on Spotify itself, Spotify wins and the choice is forgotten.
- **Hide song:** in the song menu on both apps; per user, in `hidden_songs`.
  - Hidden songs are dimmed and marked "Hidden" in lists.
  - Playing a list, a radio, Autoplay or Smart Shuffle skips them. A hidden song you tap yourself still plays.
  - The skipping is `withoutHidden` in `desktop/src/hidden.ts` and `data/library/HiddenSongs.kt`.
- **Downloads on the PC** (the phone has had them since 0.4.0):
  - The download button on Spotify playlists, albums, Liked Songs and your own playlists saves the original files from `/rest/download` to `<userData>/offline/<song id>`, 2 at a time (`electron/main.cjs`, `src/offline.ts`).
  - They play from `tune-offline://song/<id>`, a private scheme with range requests so seeking works. Only `<audio>` may use it (CSP `media-src`).
  - A downloaded list follows its source. When the server can't be reached, its page shows the saved songs and Your Library still lists it.
  - Settings → Storage shows the space used and has "Remove all downloads". Signing out removes the downloads.

### 7c. Discovery: listening log, Your stats, Made for you, playlists from a prompt, What's New

- **Listening log** (`listens`, one row per play):
  - Both apps send what was played for at least 30 seconds to `POST /library/listens`, with the device ("phone" or "desktop").
  - Private sessions are never logged.
  - The PC keeps unsent listens in localStorage (`src/listens.ts`).
  - The phone sends its own play history (`play_events`) in batches of 500 (`data/listening/ListenUploader.kt`). The first run sends everything already on the phone.
  - The server keeps the longest time it is told for a listen, so listens that may still be growing are simply sent again.
  - Missing genres are filled in from Navidrome (up to 40 per request).
- **Your stats** (`GET /library/stats?range=month|6months|year|all&tz=`) is like Spotify Wrapped, any day. It shows:
  - minutes, plays, songs, artists, and days with music;
  - top 10 artists, top 50 songs and top 8 genres;
  - minutes per hour of the day.
  - Days and hours use the app's time zone.
  - On the PC it's in the avatar menu; on the phone, in Profile.
- **Made for you on the PC** (`GET /library/mixes`) uses the same recipe as the phone's `MixBuilder`: Daily Mixes by favourite genre, Discover Weekly (new picks each Monday), Release Radar (each Friday) and On Repeat. Results are cached per user per day.
- **Playlist from a prompt** (`POST /library/prompt-playlist`, 60 per hour). It's under Create on both apps.
  - It is rule-based, not an AI model, and nothing leaves the server.
  - `understand()` reads moods (with their usual genres), genres and artists from your library, decades and years, "favourites", "new" and "haven't heard", and a size ("40 songs"). Genres you name beat the mood's genres.
  - The songs come from Navidrome: the artists' albums and similar songs, random songs by genre and year, starred songs, and the newest albums.
  - It answers 422 when it understood nothing, and 404 when nothing matches.
- **What's New:**
  - The bell on Home (phone) and in the top bar (PC) lists the albums most recently added to the server.
  - On the phone, albums added since you last opened it are marked, and the bell shows a dot (`data/library/WhatsNew.kt`, using Subsonic's `created`).

### 7d. Instrument mixer (stems)

The Now Playing bar's mixer button opens a page where the song playing is split into **vocals, drums, bass, guitar, piano and other**. Each has on/off, volume 0–150 %, mute, solo, a 3-band EQ (200 Hz shelf, 1 kHz peak, 4 kHz shelf, ±12 dB) and a live meter. A master section has separated playback on/off, master volume, Mute all, Reset, Restore original and presets.

- **Splitting** runs only on the server, in `services/stems-worker`. There is no cloud service, no GPU and no PC worker. `STEMS_METHOD` picks how:
  - **`dsp` (the default since 2026-12-12): signal processing, no AI, 4 stems** (vocals, drums, bass, other), in `worker/dsp.py`. Drums: harmonic/percussive separation by median filtering (FitzGerald, DAFx 2010). Vocals: REPET-SIM (Rafii & Pardo 2012; FitzGerald 2012), with "similar moments" measured on the side channel (L−R) of stereo songs so a loud centred voice doesn't hide itself, narrowed to the centre of the stereo image (Avendano & Jot 2004) and the voice's band. Bass: sustained sound below ~250 Hz. Other: the rest. The masks add up to one, so the stems add back up to the song exactly. Rougher than an AI split; guitar and piano can't be told apart, so they stay in Other.
  - Measured on the server: a 2:52 song in 114 s, peak 371 MB (`STEMS_NEED_MB` default 600).
  - **`model`: the AI model below, 6 stems.** On this server it went past 1266 MB and was killed by the 1280 MB cap (2026-12-12), so it needs more host RAM. Sets are kept per file hash *and* method, so switching methods re-splits.
  - Model: Meta's **htdemucs_6s** (Demucs, MIT), the ONNX export from `huggingface.co/StemSplitio/htdemucs-6s-onnx` with fp16-stored weights (136 MB). It is pinned by SHA-256 in the Dockerfile. It takes a 7.8 s window (the length it was trained on) with the STFT inside the graph.
  - `worker/demucs_np.py` also runs exports that take a spectrogram (STFT/iSTFT done in NumPy, checked against the other export to ~1e-6).
  - Honest limits: it has six stems and no more. Guitar and especially piano are weak in this model, so a stem it barely found (below −50 dB over the song) is labelled "Barely found in this song", and what it missed is in Other. Violin, cello, flute, trumpet or sax would need other models; none is used.
- **Memory, measured before enabling it:** ONNX Runtime's default graph optimisation (constant folding) makes this model peak at **4.3–4.6 GB** per window. With optimisations off, no memory arena and no prepacking (`separate.session()`), it peaks at **~0.9 GB**. A whole 3:30 song peaked at 956 MB on an i7-12700H, which split it in 262 s.
  - `split()` streams the overlap-add (25 % overlap) straight into one raw file per stem, so memory doesn't grow with the song's length. A version with memory-mapped outputs had peaked at 1.5 GB.
- **Safety on the shared host:**
  - The container has its own 1280 MB cap and no swap. The child process doing the split asks to be killed first if memory runs out (`oom_score_adj` 1000), and each job runs in a child that exits afterwards.
  - Before every window it checks the whole host's free memory (inside a container `/proc/meminfo` shows the host's) and waits while less than `STEMS_NEED_MB` + `STEMS_HOST_RESERVE_MB` (1100 + 400 MB) is free, or while memory pressure is high.
  - It runs at nice 19, with 2 threads and one job at a time. It does nothing until an admin turns on **Settings → Your server → Instrument separation** (`stems_enabled`, off by default).
- **Jobs:** `POST /stems/song/{id}` queues one (a partial unique index allows one waiting/working job per song; at most 20 waiting, 5 per person). The worker downloads the original from Navidrome, hashes it (SHA-256), decodes with FFmpeg, splits, and encodes each stem as 20 s Ogg Opus chunks (96 kb/s) with 1 s of overlap on each side.
  - The result goes to `/srv/music/.stems/<sha256>/`, on the host's root disk (a dot folder with `.ndignore`, so Navidrome skips it), plus `manifest.json`.
  - Same file = same stems, even under another song id. A changed file is split again.
  - States are queued, processing, completed, failed and cancelled; the apps poll every 3 s. A restart puts a half-done job back in the queue.
- **Playback (PC, `src/stemEngine.ts`):** Web Audio, with chunk source → fade → stem gain → low/mid/high filters → meter → master → (the equalizer) → speakers.
  - All six stems of a chunk start at the same AudioContext time, so they stay sample-locked. Chunks join with a 20 ms cross-fade, and only the chunk playing plus the next one or two are kept decoded.
  - Play, pause, seek, next, previous, repeat one, scrobbling and stats follow the stems when they play (`player.ts`).
  - Switching on keeps the original playing until the first chunk is decoded. Any error falls back to the original at the same place.
  - Mix changes ramp smoothly and are saved per song (`/stems/mix/{id}`, 0.7 s after the last change). A song with a saved mix starts separated when you play it again. Presets are per user and keep the song's own on/off.
- **Admin:** Settings → Your server shows the worker (online, cap, last peak, speed, why it's waiting) and the stems kept, with Delete. `GET /stems/jobs` lists recent jobs.

---

## 8. Tune Connect (`connect.py`)

Your apps see and control each other, like Spotify Connect.
- **The relay:** each app keeps one WebSocket open to `/sync/connect/ws`. The server only relays: it keeps each user's devices and their last reported playback state, and forwards commands: load (play this queue here), toggle, pause, next, previous, seek, volume, shuffle, repeat, remove.
- **Playback** always happens on a device, streaming from Navidrome.
- **Limits:** 10 devices per user, 256 KB per message, 30 messages per second.
- **Security:** a device only sees the same user's devices, and an open socket re-checks its session every few minutes.
- **Single worker:** the device list is in memory, so sync-api must run as a single uvicorn worker.

---

## 9. Security

- **Sign-in:** identity and admin rights come from Navidrome (`ping`, `getUser.adminRole`). The app sends `POST /sync/auth/token` with a Subsonic token, never the password.
- **Tokens:**
  - the app gets a 15-minute access token and a rotating 30-day refresh token, stored only as a hash;
  - reusing a refresh token revokes the session.
- **The web dashboard** (`/sync/login`) uses an HttpOnly, Secure, SameSite=Lax cookie. Unsafe requests need the CSRF token and a same-origin Origin or Referer.
- **Access:**
  - every route except `/health`, `/login`, `/auth/token`, `/auth/refresh` and `/auth/callback` needs sign-in;
  - changes (downloads, settings, sync, imports, match decisions) need an admin;
  - rate limits apply to login, tokens, sync, imports, matching and download requests.
- **Logs** are JSON lines with tokens, passwords, API keys and cookies redacted, and Caddy filters the same fields.
- **The Windows app's main process** only sends requests to the server you signed in to.

---

## 10. Android app (`android/`, package `app.tune.music`, minSdk 26)

- **Navigation:** Home, Search, Your Library, Create. The bottom bar is see-through; pages scroll under it, with a "Slow connection" or offline line below it. There is a mini-player and a full player with a queue.
- **Home** (`GET /sync/library/home` plus play history on the phone):
  - recently played, your playlists, saved albums, followed artists;
  - **Made for you**: Daily Mix 1–6 by the genres you play, Discover Weekly (changes on Monday), Release Radar (changes on Friday) and On Repeat.

  The mixes are built on the phone from your play history (`data/mixes/`), cached for the day in `mixes.json` and stable all day.
- **Search:** the Spotify catalog (section 6), with Top result, Songs, Artists, Albums and Playlists. Recent searches are saved, and genre tiles show when the box is empty.
- **Pages** `sp/{playlist|album|artist|liked}/{id}` list every song in Spotify's order with its state. Songs you have play. Missing ones stay in place, greyed out, with a status sheet (why, download, retry, pick a YouTube video, review a match). Admins can download what's missing.
- **Offline downloads** (`data/downloads/`) work like Spotify's: kept playlists and albums follow their source, there are 3 parallel downloads, and Wi-Fi is required unless allowed in Profile.
- **Tune Connect** (`connect/`): the devices sheet; play on the PC or control it from the phone.
- **Profile → Your server:**
  - Missing music, Downloads (the song jobs), match review and playlist import;
  - Sync now, sync interval, automatic downloads, sources and pace.
- **Playlists** (`ui/collection/`, `data/playlists/PlaylistExtras.kt`): Edit playlist (picture, name, description, remove songs, drag to reorder, saved at once), make public/private or collaborative, Duplicate, and "Find in list" with Sort on every song list. Long-press anything in Your Library to Pin it or move it into a folder; Create makes a playlist or a folder.
- **Library** (section 7b): Follow on artist pages; Hide song in the song sheet (long-press a song on Spotify pages), with hidden rows dimmed.
- **Discovery** (section 7c): What's New (bell on Home), Profile → Your stats, Create → Playlist from a prompt; play history goes to the server.
- **Playback** (section 7a): crossfade, Autoplay, Normalize volume, Smart Shuffle and Private session. Settings are in Profile → Playback (`player/PlaybackPrefs.kt`); crossfade and normalisation are in `player/PlaybackEffects.kt`, and Autoplay and Smart Shuffle in `PlayerController`.
- **Also:** playing-bars animation on the current song, an equalizer, a home-screen player widget, and appearance settings.

Build: `./gradlew :app:testDebugUnitTest :app:assembleRelease` with JDK 21. On this PC, pass `-Dorg.sqlite.tmpdir=<writable dir>` when the temp folder is full. The signed APK is checked with `apksigner verify`.

---

## 11. Windows app (`desktop/`)

- **Layout:** Spotify's desktop layout, with Your Library on the left (filters, Recents/Alphabetical/Creator sort, list or grid, wide mode), the page in the middle, and Queue / Recently played or Listening activity on the right.
- **Top bar:** home, search with Browse all, What's New (bell), Listening activity, and an avatar menu with Private session, Settings, Keyboard shortcuts and Log out.
- **Pages:**
  - Spotify pages for playlists (including public ones from search), albums, artists and Liked Songs. Admins get **Download N missing** on playlist and album pages.
  - Your Navidrome playlists: Edit details (picture, name, description), public/private, collaborative, Duplicate, delete, and add/remove through the right-click menu.
  - Every song list: search and sort (`useTrackView` in `pages.tsx`), and Spotify's selection (Ctrl+click, Shift+click, Ctrl+A; right-click acts on all selected; Delete removes them from your playlist).
  - Your Library: pinned items first, folders (Create → Folder; right-click → Pin, Move to folder), stored on the server (`src/playlists.ts`).
  - Genres, synced lyrics and full screen.
  - **Settings** (`src/settings.ts`, kept in localStorage): streaming quality (`maxBitRate` on `/rest/stream`; Navidrome transcodes), a 6-band equalizer, and Playback (crossfade, Autoplay, Normalize volume; section 7a).
- **Library** (section 7b): Follow on artist pages; Hide song in the song menu; downloads (Spotify's download button, `src/offline.ts`), with Settings → Storage.
- **Your server** (`src/ServerTools.tsx`, data and labels in `src/serverApi.ts`; same endpoints and wording as the phone):
  - Avatar menu → Missing music: songs, albums, artists and Review tabs, with search, state filters and Liked Songs. Download a song (or pick YouTube only, Soulseek only, or a pasted YouTube link) or the missing songs of an album; approve or reject a match in Review.
  - Avatar menu → Downloads: the song jobs (in progress, done, not found, cancelled), refreshed every 4 s while something is downloading; Cancel, Try again (with a source or a link), and delete a downloaded file.
  - Avatar menu → Import playlists: drop or choose a file (sent as multipart to `/library/imports`) or paste a Spotify playlist link.
  - Settings → Your server: Spotify sync status with Sync now, sync interval, Match now, automatic downloads with the pace, the source order and the Soulseek format.
  - Changing anything needs a server admin, as on the phone. There is deliberately no "download everything" button: songs download when asked for.
- **Instrument mixer** (section 7d): the mixer button in the player bar (`src/Mixer.tsx`, state in `src/mixerState.ts`, rules in `src/stemsApi.ts`, audio in `src/stemEngine.ts`). Stem audio comes through `tune:fetch` with `binary: true`.
- **Discovery** (section 7c): Made for you on Home (`src/discover.tsx`), Your stats (avatar menu), Create → Playlist from a prompt; listens go to the server (`src/listens.ts`).
- **Miniplayer:** the player-bar button opens a small always-on-top window (`src/MiniPlayer.tsx`, the same page loaded with `#mini`). It holds no player and no sign-in.
  - The main window sends it what is playing (`src/mini.ts`, through `main.cjs`), and it sends back play/pause, next, previous, seek, shuffle, repeat and like.
  - It shows a single row when made short.
- **Playback extras:** drag to reorder your own playlists (`createPlaylist` with `playlistId` rewrites the order) and the queue; song radio (`getSimilarSongs`, topped up from the artist and genre); sleep timer; Song info and Share (`createShare`, needs sharing turned on in Navidrome, else it copies "title - artist"); Spotify's keyboard shortcuts (list in `src/dialogs.tsx`, Ctrl + /).
- **Equalizer and CORS:** the equalizer sends the `<audio>` through Web Audio, which needs CORS on the stream. Navidrome sends none, so `electron/main.cjs` adds `Access-Control-Allow-Origin` to `/rest/stream` responses from the signed-in server only. The app replaces Electron's default menu so Ctrl+R (repeat) and Ctrl+W don't reload or close the window.
- **Tune Connect:** play here, or control the phone.
- **Code:**
  - `src/api.ts` is the server API; `server.ts` covers Navidrome/Subsonic, `player.ts` playback, and `connect.ts` Connect.
  - `pages.tsx` and `pages2.tsx` are the pages, and `menu.tsx` the context menus.
  - `electron/main.cjs` is the window and requests.
  - `electron/shot.cjs` is a screenshot harness with fake data (not packaged).

Build: `npm run dist` produces `Tune-Setup-<v>.exe` (NSIS) and `Tune-<v>-portable.exe`. Keep npm, Electron and temp caches on D:. `TUNE_SMOKE=1 Tune.exe` prints `SMOKE OK` when the built app starts. Tests: `npx vitest run` and `npx tsc --noEmit`.

---

## 12. Tests

| Part | Command | Notes |
|---|---|---|
| sync-api | `python -m pytest -q tests` (in `services/sync-api`) | DB tests need `TEST_DATABASE_URL` pointing at a throwaway Postgres; they wipe it, so never point it at the real one |
| Android | `./gradlew :app:testDebugUnitTest` | |
| Windows | `npx vitest run` | |
| stems-worker | `python -m pytest -q tests` (in `services/stems-worker`) | Streaming overlap-add with a fake model (no download), and the signal-processing splitter on synthetic mixes: stems add back up to the song, a low note lands in bass, clicks in drums, a melody over a loop in vocals |

---

## 13. History

- **Original plan:** an acquisition worker plus beets, with only purchases and Creative Commons sources. It was replaced before it was finished.
- **Lidarr pipeline (until 11 December 2026):** Lidarr, Prowlarr and qBittorrent with Tune's Internet Archive Torznab feed acquired whole albums. It was removed at the owner's request.
  - Its config folders (`/srv/lidarr`, `/srv/prowlarr`, `data/qbittorrent`) and its tables are left in place.
  - Music it imported stays in `/srv/music`.
- **Per-song downloads (from 11 December 2026):** Soulseek, then YouTube. This is now the only way Tune gets music, apart from files you copy into `/srv/music` yourself.
