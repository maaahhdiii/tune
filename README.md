# Tune

A self-hosted music streaming system that looks and works like Spotify, with an Android app and a Windows app.
Your Spotify library (playlists, liked songs, saved albums, followed artists) is mirrored through Spotify's
official Web API. Every song you hear is a file on your own server, streamed by [Navidrome](https://www.navidrome.org/).
No audio ever comes from Spotify.

> You are responsible for having the right to download and keep the music you fetch with Tune.

## Screenshots

### Windows app

| | |
|---|---|
| ![Home](docs/screenshots/pc/01-home.png) | ![Liked Songs](docs/screenshots/pc/02-liked.png) |
| **Home**: your playlists and mixes | **A playlist**: what's on your server is marked ✓ |
| ![Synced lyrics](docs/screenshots/pc/03-lyrics.png) | ![Instrument mixer](docs/screenshots/pc/04-mixer.png) |
| **Synced lyrics** (from the file, or LRCLIB) | **Instrument mixer**: vocals, drums, bass and other, each with volume, mute, solo and EQ |
| ![Search](docs/screenshots/pc/05-search.png) | ![Artist](docs/screenshots/pc/06-artist.png) |
| **Search** the whole Spotify catalog; songs you don't have can be downloaded | **Artist page** |
| ![Server settings](docs/screenshots/pc/07-server-settings.png) | |
| **Server settings** (admins): sync, downloads, instrument separation | |

### Android app

<table>
<tr>
<td width="25%"><img src="docs/screenshots/phone/01-home.jpg" alt="Home"></td>
<td width="25%"><img src="docs/screenshots/phone/02-now-playing.jpg" alt="Now playing"></td>
<td width="25%"><img src="docs/screenshots/phone/03-lyrics.jpg" alt="Lyrics"></td>
<td width="25%"><img src="docs/screenshots/phone/04-search.jpg" alt="Search"></td>
</tr>
<tr>
<td><b>Home</b></td><td><b>Now playing</b></td><td><b>Synced lyrics</b> under the player</td><td><b>Search</b>: songs not on your server get a download button</td>
</tr>
<tr>
<td><img src="docs/screenshots/phone/05-library.jpg" alt="Your Library"></td>
<td><img src="docs/screenshots/phone/10-create.jpg" alt="Create"></td>
<td><img src="docs/screenshots/phone/06-appearance.jpg" alt="Appearance"></td>
<td><img src="docs/screenshots/phone/07-playback-settings.jpg" alt="Playback settings"></td>
</tr>
<tr>
<td><b>Your Library</b> with offline downloads</td><td><b>Create</b>: a playlist, or one from a prompt</td><td><b>Appearance</b>: accent colour and background</td><td><b>Playback</b>: quality, EQ, crossfade, Autoplay, normalisation, private session</td>
</tr>
<tr>
<td><img src="docs/screenshots/phone/08-phone-downloads.jpg" alt="Downloads on this phone"></td>
<td><img src="docs/screenshots/phone/09-server-settings.jpg" alt="Server settings"></td>
<td></td><td></td>
</tr>
<tr>
<td><b>Downloads on this phone</b></td><td><b>Your server</b> (admins): downloads, missing music, imports</td><td></td><td></td>
</tr>
</table>

## What it does

- **Spotify library, your files.** Playlists, liked songs, saved albums and followed artists are imported from
  Spotify and matched to the songs on your server. Songs you don't have yet show as missing.
- **Downloads on demand.** Ask for a missing song, album or playlist and the server fetches it one song at a time,
  from Soulseek and then YouTube, and adds it to your library.
- **Spotify-style apps.** Home, search across the Spotify catalog, playlists (create, edit, reorder, covers, folders,
  collaborative), queue, radio, Autoplay, Smart Shuffle, crossfade, volume normalisation, sleep timer, offline
  downloads, private sessions, Your stats, Made for you mixes and What's New.
- **Tune Connect.** Play on the PC and control it from the phone, like Spotify Connect.
- **Lyrics.** Synced lyrics from the file itself, or from [LRCLIB](https://lrclib.net) (only the song's title,
  artist, album and length are sent).
- **Instrument mixer** (Windows app). The server splits a song into vocals, drums, bass and other with signal
  processing (no AI, no cloud); you mix them live while it plays. An AI model with 6 stems can be used instead
  on a server with enough memory.

## How it fits together

```
 Android app ─┐                      ┌─ Navidrome   (your music files, streaming)
              ├── Tailscale HTTPS ──▶ Caddy ─┤
 Windows app ─┘                      └─ sync-api    (Spotify import, matching, downloads, lyrics,
                                          │           Tune Connect, stats; Postgres)
                                          ├─ slskd         (Soulseek, optional)
                                          └─ stems-worker  (instrument separation, optional)
```

Everything runs in Docker inside one LXC container on a Proxmox server, reachable only over Tailscale
(no router ports opened). Details: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Repository layout

| Folder | What |
|---|---|
| `android/` | Android app (Kotlin, Jetpack Compose, Media3), package `app.tune.music` |
| `desktop/` | Windows app (Electron, React, TypeScript) |
| `services/sync-api/` | The server's own API (Python, FastAPI, Postgres) |
| `services/stems-worker/` | Instrument separation worker (NumPy/SciPy signal processing, optional ONNX model) |
| `deploy/` | Docker Compose stack, Caddy config, `.env.example`, install guide |
| `infra/proxmox/` | Scripts to create and set up the LXC container |
| `docs/` | Architecture and screenshots |

## Getting started

1. **Server:** follow [deploy/README.md](deploy/README.md). You need a Proxmox (or any Docker) host, Tailscale,
   and your music folder. A Spotify developer app is needed for the library import.
2. **Apps:**

   | App | Build | Output |
   |---|---|---|
   | Android | `cd android && ./gradlew :app:assembleRelease` (JDK 21) | `app/build/outputs/apk/release/app-release.apk` |
   | Windows | `cd desktop && npm install && npm run dist` | `release/Tune-Setup-<version>.exe` and a portable `.exe` |

   Sign in with your Navidrome user at `https://<your-server>.<tailnet>.ts.net`.

## Tests

| Part | Command |
|---|---|
| sync-api | `cd services/sync-api && python -m pytest -q tests` |
| stems-worker | `cd services/stems-worker && python -m pytest -q tests` |
| Android | `cd android && ./gradlew :app:testDebugUnitTest` |
| Windows | `cd desktop && npx vitest run` |

## Honest limits

- Spotify Development Mode apps are limited to 5 users, and some Spotify endpoints (recommendations, other users'
  profiles) aren't available. Radio and mixes are built from your own listening and the songs' genres.
- The signal-processing instrument split is rougher than an AI split, and it can't tell guitar from piano
  (they stay in Other).
- Tune Connect and sharing work inside your tailnet only.

## Credits

[Navidrome](https://www.navidrome.org/) · [slskd](https://github.com/slskd/slskd) · [yt-dlp](https://github.com/yt-dlp/yt-dlp) ·
[LRCLIB](https://lrclib.net) · [Demucs](https://github.com/facebookresearch/demucs) (htdemucs_6s, MIT) ·
separation methods by FitzGerald (median-filter harmonic/percussive separation, 2010) and Rafii & Pardo (REPET-SIM, 2012).
Tune is not affiliated with Spotify; it uses only Spotify's public Web API.

## License

The code is under the [MIT License](LICENSE). The screenshots show album and playlist artwork that belongs to
its owners; it is not covered by this license.
