# Build prompt: self-hosted music app (Navidrome + Android), with my Spotify library imported

> Paste everything below this line into your AI coding tool (Claude Code etc.).

---

You are a senior Android and backend engineer. Build me a **personal, self-hosted music streaming system** made of three parts. It must **look and feel like a modern premium streaming app** (dark theme, bottom nav, big album art, mini-player, swipe-up full player), but it must use **its own original name, logo, icons and colors**. Do not copy any Spotify logos, trademarks, icon assets, fonts or exact screen designs, and do not use the Spotify name inside the app. Working name: **"Tune"** (I can rename it later).

## 0. Context
- I run a **Proxmox VE** server at home.
- My music files live on that server, and I own them (FLAC/MP3/etc).
- **Navidrome** is the streaming backend. The app talks to it through the **OpenSubsonic / Subsonic REST API**.
- I have a **Spotify Premium** account. Spotify is used **only through the official Spotify Web API** (OAuth 2.0 with PKCE) to read my **playlists, Liked Songs, saved albums, followed artists and recently played** so I can mirror my library structure. No audio is ever pulled from Spotify. No reverse-engineering, no private endpoints, no DRM circumvention.
- Note: since Feb/Mar 2026, Spotify Development Mode apps need the owner to have Premium, allow max 5 users and 1 Client ID per developer, and some endpoints (new releases, artist top tracks, recommendations, audio features) are deprecated or restricted. Design around that: don't depend on those endpoints, and handle 403/404 gracefully.

## 1. Part A: Server on Proxmox (infrastructure)
Write step-by-step instructions plus config files for:
1. A **Debian 12 LXC container** (unprivileged), 2 vCPU, 2 GB RAM, with a bind mount of my music dataset (e.g. `/mnt/tank/music` → `/music`, read-only). Include the UID/GID mapping notes for unprivileged LXC.
2. **Docker + Docker Compose** inside the LXC.
3. `docker-compose.yml` with:
   - `navidrome` (deluan/navidrome:latest). Port 4533, volumes `/music:ro` and `./data`, plus env: `ND_SCANSCHEDULE=1h`, `ND_LOGLEVEL=info`, `ND_ENABLETRANSCODINGCONFIG=true`, `ND_LASTFM_ENABLED` optional, `ND_DEFAULTREPORTREALPATH=false`.
   - `sync-service` (Part B).
   - `caddy` reverse proxy with HTTPS.
4. **Remote access** without opening ports: recommend **Tailscale** (preferred) or Cloudflare Tunnel, with exact setup steps.
5. Backups: a Proxmox `vzdump` schedule for the LXC plus a backup of the Navidrome `data` folder.

## 2. Part B: Spotify → Navidrome sync service
A small **Python 3.12 + FastAPI** service (Dockerized) that:
1. Does the Spotify **OAuth Authorization Code + PKCE** flow with a web page at `/connect`, and stores the refresh token encrypted (SQLite + Fernet key from env).
2. Every N hours, pulls through the official API: playlists (name, description, cover, track order), Liked Songs, saved albums, followed artists.
3. **Matches** each Spotify track to a track in my Navidrome library:
   - First by **ISRC** (read from file tags if present),
   - then by normalized `artist + title + album + duration ±3s` (strip "feat.", "Remastered", "- Live", punctuation, accents; fuzzy score with `rapidfuzz`, threshold 90).
4. Creates/updates matching **Navidrome playlists** through the Subsonic API (`createPlaylist`, `updatePlaylist`) and stars Liked Songs (`star`).
5. Writes a **"Missing tracks" report** (JSON + simple HTML page at `/missing`) listing Spotify tracks I don't own yet, so I can buy them (Bandcamp/Qobuz/7digital) or rip my own CDs. Do **not** auto-download anything from Spotify, YouTube or piracy sources.
6. Exposes `/status`, `/sync/now` and a health check. Config is done with env vars, and the README documents them.

## 3. Part C: Android app ("Tune")
**Stack:** Kotlin, Jetpack Compose, Material 3 (custom dark theme), MVVM + Clean Architecture, Hilt, Retrofit + kotlinx.serialization, Room (offline cache), Coil (images), **Media3 ExoPlayer + MediaSessionService** (background playback, lock screen, Bluetooth controls, **Android Auto**), WorkManager (downloads), DataStore. minSdk 26, targetSdk latest.

**Auth:** login screen with server URL, username and password. Use Subsonic token auth (`t = md5(password + salt)`, `s = salt`), store it in EncryptedSharedPreferences, and support multiple servers.

**Screens and features (premium-streaming-app UX, original visuals):**
1. **Home**: greeting by time of day, a 2×4 grid of recent items, rows for "Recently played", "Recently added", "Most played", "Random albums", "Starred", and the playlists synced from my Spotify (`getAlbumList2` types: recent, newest, frequent, random, starred).
2. **Search**: instant search (`search3`), debounced 300 ms, grouped results (songs/albums/artists/playlists), a genre browse grid with generated colored cards (`getGenres`).
3. **Your Library**: filter chips (Playlists / Albums / Artists / Downloaded), sort (recent, alphabetical, creator), grid/list toggle, pinned items.
4. **Album / Playlist / Artist pages**: large header art with a **dynamic gradient pulled from the cover** (Palette API), a collapsing toolbar, shuffle/play FAB, track list with ⋮ menu (add to queue, add to playlist, go to artist/album, download, star).
5. **Mini-player** above the bottom nav, with progress line and cover-color background; swipe up to open the **full Now Playing** screen: big art, swipeable track change, seek bar, shuffle/repeat, heart, queue button, **synced lyrics** (OpenSubsonic `getLyricsBySongId` / LRC), and a device/cast button (Chromecast via Media3 Cast, optional).
6. **Queue**: drag-to-reorder and swipe-to-remove, persisted to the server with `savePlayQueue`/`getPlayQueue` so it resumes across devices.
7. **Offline downloads**: download album/playlist with WorkManager, choose transcoding bitrate (Wi-Fi vs mobile, `maxBitRate`/`format` params), storage management screen.
8. **Scrobbling**: `scrobble` on 50% / 4 min, plus play counts.
9. **Gapless playback**, crossfade (0–12 s setting), ReplayGain, audio focus handling, sleep timer, and an equalizer (Android `Equalizer` API).
10. **Settings**: servers, streaming quality, download quality, cache size, theme accent, Spotify-sync status (calls Part B `/status`, button "Sync now").
11. Home-screen **widget** (Glance) and **Android Auto** browse tree.

**Quality bar:**
- Smooth 60 fps lists, image caching, shimmer placeholders, pull-to-refresh, offline-first with Room.
- Proper error/empty states, plus edge-to-edge and predictive back.
- Unit tests for the repository + matching logic, and UI tests for main flows.
- A GitHub Actions workflow that builds a signed release APK.

## 4. Deliverables and process
1. First output a **project plan**: folder structure for `server/`, `sync-service/` and `android/`, the build order, and open questions.
2. Then build **in milestones**, each one compiling and runnable:
   M1 infra + Navidrome up → M2 Android login + browse + play → M3 full player, queue, mini-player → M4 library, search, artist pages → M5 downloads/offline → M6 Spotify sync service → M7 lyrics, Android Auto, widget, polish.
3. After each milestone, give me exact commands to run and test, and wait for my confirmation.
4. Never hard-code secrets. Use `.env.example`.
