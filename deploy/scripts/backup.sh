#!/usr/bin/env bash
# Nightly backup of service state (NOT the music files: snapshot those on the host).
# Cron (inside LXC):  15 3 * * *  /srv/stack/scripts/backup.sh >> /var/log/music-backup.log 2>&1
set -euo pipefail

STACK_DIR="${STACK_DIR:-/srv/stack}"
DEST="${DEST:-/srv/backups}"
KEEP_DAYS="${KEEP_DAYS:-14}"
STAMP=$(date +%Y%m%d-%H%M%S)
OUT="$DEST/$STAMP"

cd "$STACK_DIR"
set -a; . ./.env; set +a
mkdir -p "$OUT"

echo "[$(date)] postgres dump"
docker compose exec -T postgres pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc > "$OUT/postgres.dump"

echo "[$(date)] navidrome db (online-safe copy via sqlite backup)"
docker run --rm -v "$STACK_DIR/data/navidrome:/data:ro" -v "$OUT:/out" alpine:3 \
  sh -c "apk add -q sqlite && sqlite3 /data/navidrome.db \".backup '/out/navidrome.db'\""

echo "[$(date)] configs"
tar -czf "$OUT/configs.tgz" .env docker-compose.yml caddy data/caddy

echo "[$(date)] pruning backups older than $KEEP_DAYS days"
find "$DEST" -mindepth 1 -maxdepth 1 -type d -mtime +"$KEEP_DAYS" -exec rm -rf {} +

echo "[$(date)] done -> $OUT ($(du -sh "$OUT" | cut -f1))"
