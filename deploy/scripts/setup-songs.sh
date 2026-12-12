#!/usr/bin/env bash
# Adds the per-song sources (Soulseek through slskd, then YouTube through yt-dlp + FFmpeg) to the running stack.
# Safe to run again (e.g. after adding the Soulseek account to .env).
#
# Run INSIDE CT 113 as root, from a folder holding the NEW deploy/ and services/ folders:
#   scp -r deploy services root@<ct113>:/root/tune-new/
#   bash /root/tune-new/deploy/scripts/setup-songs.sh /root/tune-new
#
# What it changes (and nothing else):
#   - backs up .env, docker-compose.yml, /srv/services/sync-api and a database dump to /srv/backups/pre-songs-<stamp>
#   - installs the new docker-compose.yml + .env.example into /srv/stack and services/sync-api into /srv/services
#     (never touches /srv/stack/data)
#   - appends missing SLSKD_* / COMPOSE_PROFILES keys to .env (existing values are never overwritten);
#     asks for a Soulseek account when none is set (Enter skips: YouTube alone works)
#   - creates /srv/music/Tune, /srv/music-inbox/soulseek and /srv/stack/data/slskd (chown on THOSE only)
#   - rebuilds and restarts sync-api (migration 006 adds the song_jobs table), starts slskd when enabled
# Secrets are never printed. Rollback: see the end of this file's output.
set -euo pipefail

SRC="${1:?usage: setup-songs.sh <folder holding deploy/ and services/>}"
STACK_DIR="${STACK_DIR:-/srv/stack}"
SERVICES_DIR="${SERVICES_DIR:-/srv/services}"
STAMP=$(date +%Y%m%d-%H%M%S)
BACKUP="/srv/backups/pre-songs-$STAMP"

log()  { printf '\n\033[1m[%s] %s\033[0m\n' "$(date +%T)" "$*"; }
ok()   { printf '  ok: %s\n' "$*"; }
die()  { printf '  FAIL: %s\n' "$*" >&2; exit 1; }

for f in deploy/docker-compose.yml deploy/.env.example services/sync-api/Dockerfile services/sync-api/app/songs.py \
         services/sync-api/app/migrations/006_song_sources.sql; do
  [ -f "$SRC/$f" ] || die "missing $SRC/$f"
done
cd "$STACK_DIR"
[ -f .env ] || die "$STACK_DIR/.env not found"

# ---------------------------------------------------------------- phase 0: preflight
log "Phase 0: preflight"
set -a; . ./.env; set +a
PUID=${PUID:-1000}; PGID=${PGID:-1000}
mountpoint -q /srv/music       || die "/srv/music is not a mount: refusing to save music onto the LXC rootfs"
mountpoint -q /srv/music-inbox || die "/srv/music-inbox is not a mount"
music_gb=$(df -BG --output=avail /srv/music | tail -1 | tr -dc 0-9)
root_gb=$(df -BG --output=avail / | tail -1 | tr -dc 0-9)
mem_avail=$(free -m | awk '/^Mem:/{print $7}')
printf '  music disk free: %sG   rootfs free: %sG   RAM available: %sM\n' "$music_gb" "$root_gb" "$mem_avail"
[ "$music_gb" -ge 5 ] || die "less than 5 GB free on the music disk"
[ "$root_gb" -ge 1 ]  || die "less than 1 GB free on the LXC rootfs (the sync-api image is rebuilt there)"

# ---------------------------------------------------------------- phase 1: backup
log "Phase 1: backup -> $BACKUP"
mkdir -p "$BACKUP"; chmod 700 "$BACKUP"
cp -a .env docker-compose.yml "$BACKUP/"
tar -C "$SERVICES_DIR" -czf "$BACKUP/sync-api.tgz" sync-api
docker compose exec -T postgres pg_dump -U "$POSTGRES_USER" "$POSTGRES_DB" | gzip > "$BACKUP/db.sql.gz"
ok "$(du -sh "$BACKUP" | cut -f1) saved"

# ---------------------------------------------------------------- phase 2: install files
log "Phase 2: install new compose file and sync-api code"
cp "$SRC/deploy/docker-compose.yml" "$SRC/deploy/.env.example" "$STACK_DIR/"
[ -f "$SRC/deploy/scripts/setup-songs.sh" ] && cp "$SRC/deploy/scripts/setup-songs.sh" "$STACK_DIR/scripts/"
rm -rf "$SERVICES_DIR/sync-api.new"
cp -a "$SRC/services/sync-api" "$SERVICES_DIR/sync-api.new"
find "$SERVICES_DIR/sync-api.new" \( -name __pycache__ -o -name .pytest_cache \) -prune -exec rm -rf {} +
rm -rf "$SERVICES_DIR/sync-api.old"; mv "$SERVICES_DIR/sync-api" "$SERVICES_DIR/sync-api.old"
mv "$SERVICES_DIR/sync-api.new" "$SERVICES_DIR/sync-api"
ok "code installed (previous kept in $SERVICES_DIR/sync-api.old)"

add_env() { grep -q "^$1=" .env || { printf '%s=%s\n' "$1" "$2" >> .env; ok "added $1 to .env"; }; }
set_env() { # replaces a key's value without printing it
  local k=$1 v=$2 tmp; tmp=$(mktemp); chmod 600 "$tmp"
  awk -v k="$k" -v v="$v" 'BEGIN{d=0} $0 ~ "^"k"=" {print k"="v; d=1; next} {print} END{if(!d) print k"="v}' .env > "$tmp"
  cat "$tmp" > .env; rm -f "$tmp"
}
add_env COMPOSE_PROFILES ""
add_env SLSKD_URL ""
add_env SLSKD_API_KEY ""
add_env SLSKD_SLSK_USERNAME ""
add_env SLSKD_SLSK_PASSWORD ""
add_env SLSKD_LISTEN_PORT 50300
add_env SLSKD_CONFIG_DIR ./data/slskd
set -a; . ./.env; set +a

if [ -z "${SLSKD_SLSK_USERNAME:-}" ] && [ -t 0 ]; then
  echo
  echo "  Soulseek account for slskd (any unused name: Soulseek registers it on first login)."
  read -rp "  Soulseek username (Enter = skip, YouTube only): " u
  if [ -n "$u" ]; then
    read -rsp "  Soulseek password: " p; echo
    [ -n "$p" ] || die "empty password"
    set_env SLSKD_SLSK_USERNAME "$u"; set_env SLSKD_SLSK_PASSWORD "$p"; unset p
    ok "Soulseek account saved in .env"
  fi
  set -a; . ./.env; set +a
fi

SOULSEEK=0
if [ -n "${SLSKD_SLSK_USERNAME:-}" ] && [ -n "${SLSKD_SLSK_PASSWORD:-}" ]; then
  if [ "$mem_avail" -lt 250 ] && [ "${FORCE:-0}" != 1 ]; then
    echo "  WARNING: only ${mem_avail}M RAM available; slskd needs up to 256M. Not starting it (FORCE=1 to override)."
  else
    SOULSEEK=1
    case ",${COMPOSE_PROFILES:-}," in *,soulseek,*) ;; *) set_env COMPOSE_PROFILES "${COMPOSE_PROFILES:+$COMPOSE_PROFILES,}soulseek";; esac
    [ -n "${SLSKD_URL:-}" ] || set_env SLSKD_URL "http://slskd:5030"
    ok "Soulseek enabled"
  fi
fi
set -a; . ./.env; set +a

# ---------------------------------------------------------------- phase 3: folders
log "Phase 3: folders"
for d in /srv/music/Tune /srv/music-inbox/soulseek /srv/music-inbox/soulseek/.incomplete "$STACK_DIR/data/slskd"; do
  mkdir -p "$d"; chown "$PUID:$PGID" "$d"; ok "$d"
done

# ---------------------------------------------------------------- phase 4: start
log "Phase 4: build and start"
docker compose config -q || die "docker-compose.yml is invalid"
docker compose build sync-api
docker compose up -d sync-api
[ "$SOULSEEK" = 1 ] && docker compose up -d slskd
for i in $(seq 1 30); do
  h=$(docker inspect -f '{{.State.Health.Status}}' sync-api 2>/dev/null || echo starting)
  [ "$h" = healthy ] && break; sleep 3
done
[ "$h" = healthy ] || die "sync-api is not healthy: docker compose logs --tail 80 sync-api"
ok "sync-api healthy"
docker compose exec -T postgres psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc \
  "SELECT 'migration ' || name FROM schema_migrations WHERE name = '006_song_sources.sql'" | grep -q 006 \
  || die "migration 006 not applied"
ok "song_jobs table ready"

# ---------------------------------------------------------------- phase 5: checks
log "Phase 5: checks"
docker compose exec -T sync-api python - <<'PY' || die "sync-api can't write to /music/Tune"
import os, tempfile
fd, p = tempfile.mkstemp(dir="/music/Tune"); os.close(fd); os.unlink(p); print("  ok: /music/Tune is writable")
PY
docker compose exec -T sync-api sh -c 'ffmpeg -hide_banner -version | head -1' || die "FFmpeg is missing from the sync-api image"
docker compose exec -T sync-api python - <<'PY' || echo "  WARNING: YouTube search failed (YouTube downloads retry later)"
from app import youtube
v = youtube.search("daft punk get lucky", 3)
print(f"  ok: YouTube search through yt-dlp works ({len(v)} results)")
PY
if [ "$SOULSEEK" = 1 ]; then
  for i in $(seq 1 20); do
    s=$(docker compose exec -T sync-api python -c "from app import soulseek; import json; print(json.dumps(soulseek.status()))" || true)
    case "$s" in *'"loggedIn": true'*) break;; esac; sleep 3
  done
  case "$s" in
    *'"loggedIn": true'*) ok "slskd is logged in to Soulseek";;
    *) echo "  WARNING: slskd isn't logged in yet: $s  (docker compose logs --tail 50 slskd)";;
  esac
fi
docker compose ps --format '{{.Name}}\t{{.State}}\t{{.Health}}'

cat <<EOF

Done. Missing songs are now fetched automatically ($( [ "$SOULSEEK" = 1 ] && echo "Soulseek, then YouTube" || echo "YouTube; Soulseek off" )),
liked songs first, at most 40 source attempts an hour. Files: /srv/music/Tune. Jobs: GET /sync/songs/jobs.
Turn the automatic mode off: PUT /sync/settings {"songsAuto": false}.

Rollback:
  cd $STACK_DIR && cp $BACKUP/docker-compose.yml $BACKUP/.env . \\
  && rm -rf $SERVICES_DIR/sync-api && mv $SERVICES_DIR/sync-api.old $SERVICES_DIR/sync-api \\
  && docker compose stop slskd 2>/dev/null; docker compose build sync-api && docker compose up -d sync-api
  (the song_jobs table can stay; it's unused by the old code)
EOF
