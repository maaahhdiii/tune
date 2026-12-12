# Milestone 1: Proxmox infrastructure + Navidrome

## 1. Create the LXC (Proxmox host shell, as root)

Copy `infra/proxmox/` to the host (e.g. `scp -r infra/proxmox root@<proxmox-ip>:/root/`), then:

```bash
cd /root/proxmox
chmod +x *.sh
# MUSIC_HOST_PATH = the folder on the Proxmox host that holds (or will hold) your music
CTID=113 MUSIC_HOST_PATH=/var/lib/music-library STORAGE=local-lvm BRIDGE=vmbr0 ./create-lxc.sh
pct push 113 setup-lxc.sh /root/setup-lxc.sh
pct exec 113 -- bash /root/setup-lxc.sh
```

> `create-lxc.sh` runs `chown -R 101000:101000` on the music folder so the container's
> uid 1000 can write to it. If that folder is shared with other services, tell me first
> and we'll use an idmap instead.

## 2. Tailscale (inside the LXC: `pct enter 113`)

```bash
tailscale up --hostname=music
```
Open the login link it prints. Then in https://login.tailscale.com/admin/dns enable **MagicDNS** and **HTTPS Certificates**.
Note the full name, e.g. `music.tail1234.ts.net` (`tailscale status --json | jq -r .Self.DNSName`).

## 3. Deploy the stack (inside the LXC)

From your PC: `scp -r deploy/* deploy/.env.example root@<lxc-ip>:/srv/stack/`

```bash
cd /srv/stack
cp .env.example .env
sed -i "s|^POSTGRES_PASSWORD=.*|POSTGRES_PASSWORD=$(openssl rand -base64 32 | tr -d '/+=')|" .env
sed -i "s|^TS_HOSTNAME=.*|TS_HOSTNAME=$(tailscale status --json | jq -r .Self.DNSName | sed 's/\.$//')|" .env
nano .env                      # check TZ
chmod 600 .env
chmod +x scripts/*.sh
mkdir -p data/navidrome data/postgres data/caddy && chown 1000:1000 data/navidrome
docker compose up -d
```

## 4. Tests (Milestone 1 acceptance)

```bash
docker compose ps                         # all 3 "healthy" (wait ~1 min)
./scripts/healthcheck.sh                  # every line healthy, https:/ping 200
docker compose logs navidrome | grep -i scan   # scan finished, N tracks
```

1. On your phone or PC (Tailscale connected) open `https://music.<tailnet>.ts.net` and **create the admin user**.
2. Your existing music shows up (copy a test album into the music folder if it's empty, and wait or click "Scan").
3. Test the Subsonic API:
   `curl "https://$TS_HOSTNAME/rest/ping.view?u=<user>&p=<password>&v=1.16.1&c=test&f=json"` → `"status":"ok"`
4. Backup test: `./scripts/backup.sh && ls -lh /srv/backups/*/` → `postgres.dump`, `navidrome.db`, `configs.tgz`
5. Schedule it: `(crontab -l 2>/dev/null; echo "15 3 * * * /srv/stack/scripts/backup.sh >> /var/log/music-backup.log 2>&1") | crontab -`
6. On the Proxmox host: Datacenter → Backup → Add a job for CT 113 (the music mounts are excluded by `backup=0`).

Post the output of `docker compose ps` and `./scripts/healthcheck.sh` when it's done.

---

# Milestone 2: Spotify library import

Services code lives in `/srv/services` (sibling of `/srv/stack`). To update:
copy `services/` → `/srv/services` and `deploy/*` → `/srv/stack` **without** touching `/srv/stack/data`
(never `chown -R /srv/stack`: Postgres data must stay uid 70, Navidrome data uid 1000).

```bash
cd /srv/stack
docker compose build sync-api && docker compose up -d sync-api && docker compose restart caddy
```

`.env` needs `SPOTIFY_CLIENT_ID`, `TOKEN_ENCRYPTION_KEY` (`openssl rand -base64 32 | tr '+/' '-_'`) and optionally `SYNC_INTERVAL_HOURS`.

Tests:
1. `https://<TS_HOSTNAME>/sync/` → dashboard → **Connect Spotify** → log in → back on the dashboard, "First import started".
2. After it finishes: counts are filled in, the history row is `ok`, and `/sync/playlists` lists your playlists.
3. Press **Sync now** again: `0 playlists changed · 0 new songs` (nothing re-downloaded).
4. Integration test (throwaway DB): see `services/sync-api/tests/test_importer.py`.

## Getting music

Tune downloads songs itself (next section): Soulseek first, then YouTube. There is no Lidarr, Prowlarr or
qBittorrent any more. Their old config folders (`/srv/lidarr`, `/srv/prowlarr`, `data/qbittorrent`) can be
deleted once you're sure you don't need them; the music they imported stays in `/srv/music`.

To add music you already have, copy it into `/srv/music` (any `Artist/Album/` layout): Navidrome picks it
up within a minute and Tune matches it to your Spotify songs.

# Downloads: Soulseek, then YouTube

Any Spotify song (imported, or found with search in the app) can be downloaded. sync-api fetches it one
song at a time: **Soulseek** (slskd) first, then **YouTube** (yt-dlp fetches the audio stream, FFmpeg
transcodes it to MP3; both are in the sync-api image). The file is tagged with the Spotify metadata (incl. ISRC and
cover) and saved under `/srv/music/Tune/<artist>/<album>/`; Navidrome picks it up and the matcher makes the
song playable. Code: `services/sync-api/app/songs.py` (engine), `soulseek.py`, `youtube.py`, `catalog.py` (Spotify search).

Install / update (inside CT 113, from a folder holding the new `deploy/` and `services/`):

```bash
scp -r deploy services root@<ct113>:/root/tune-new/
bash /root/tune-new/deploy/scripts/setup-songs.sh /root/tune-new
```

It backs up first, asks for a Soulseek account (Enter skips: YouTube alone works), creates the folders,
rebuilds sync-api and checks writing, YouTube search and the Soulseek login. Rerun it after changing the account.

API (`/sync/songs`, admin for changes):

| | |
|---|---|
| `GET /songs/summary` | counts, sources enabled, Soulseek login state, free disk |
| `GET /songs/jobs?status=` | jobs with source, pick, progress, what each source said |
| `POST /songs/requests {kind, id, sources?}` | kind: `track` / `playlist` / `album` / `artist` / `liked` / `all` (Spotify ids; catalog items are fetched) |
| `POST /songs/links {url, spotifyId?}` | use this YouTube video for a song (fixes a wrong pick), or add any video |
| `POST /songs/jobs/{id}/retry {sources?}` · `DELETE /songs/jobs/{id}?deleteFile=true` | |
| `GET /songs/search/youtube?q=&spotifyId=` · `GET /songs/search/soulseek?spotifyId=` | what Tune would pick |
| `PUT /settings {songsAuto, songsPerHour, songSources, soulseekPrefer}` | defaults: on, 40/h, `["soulseek","youtube"]`, `mp3` |

Automatic mode queues missing songs (liked first, 20 at a time). The app shows these jobs with the usual
track states. yt-dlp breaks when YouTube changes: rebuild the image (`docker compose build --pull sync-api`)
to get the latest. If YouTube asks to confirm the server isn't a bot, YouTube downloads pause for an hour
and Soulseek keeps working.

The same song is downloaded only once: Spotify lists a recording separately on the single, the album, the
remaster and compilations, and Tune treats those as one song (same first artist and title, lengths within
15 s). A copy that is already queued or saved is never queued again. One file then makes every release playable.

Search (`GET /sync/library/search?q=`) covers the whole Spotify catalog through the connected Spotify
account, in Spotify's order: songs, albums, artists and people's public playlists. It falls back to your
library only when Spotify can't be searched. Album, artist and public playlist pages load from Spotify when
needed. Spotify doesn't let apps like Tune open user profiles or Spotify's own playlists (Daily Mix,
editorial), so those can't be shown. Details are in [docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md).

# Lyrics

Nothing to set up. sync-api uses the lyrics embedded in your files first; for songs without them it asks
[LRCLIB](https://lrclib.net), a free public lyrics database, and keeps the answer. Only the song's title,
artist, album and length are sent. To turn the lookups off, set `lyrics_online` to `false` with
`PUT /sync/settings` (admin).

# Instrument mixer (optional)

Splits a song into vocals, drums, bass and other, on the server, for the mixer in the Windows app.

1. Add `stems` to `COMPOSE_PROFILES` in `.env` (e.g. `COMPOSE_PROFILES=soulseek,stems`), then
   `docker compose up -d --build stems-worker`. Stems are kept in `<music folder>/.stems`.
2. Switch it on in the Windows app: **Settings → Your server → Instrument separation** (admin).

By default it uses signal processing (`STEMS_METHOD=dsp`): no AI model, about 400 MB of memory, about
40 seconds per minute of music on a small server, 4 stems. `STEMS_METHOD=model` uses the htdemucs_6s AI model
instead (6 stems, much better separation), which needs **more than 1.3 GB** of free memory per split. The
worker waits rather than start a split when the host is short of memory. See
[docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md#7d-instrument-mixer-stems).

# Updating sync-api

Copy the changed files from `services/sync-api/app/` into the container, then rebuild:

```bash
pct push 113 <file> /srv/services/sync-api/app/<file>        # on the Proxmox host, per file
pct exec 113 -- bash -c 'cd /srv/stack && docker compose build -q sync-api && docker compose up -d sync-api'
```

Migrations in `app/migrations/` run on start-up. Downloads interrupted by the restart are queued again.

# The apps

| App | Build | File |
|---|---|---|
| Android | `cd android && ./gradlew :app:assembleRelease` (JDK 21) | `Tune-<version>.apk` |
| Windows | `cd desktop && npm run dist` | `Tune-Setup-<version>.exe` (installs) or `Tune-<version>-portable.exe` |

Both sign in with your Navidrome user at `https://<TS_HOSTNAME>`, over Tailscale. Admin users can start
downloads and change server settings; other users can browse and play.
