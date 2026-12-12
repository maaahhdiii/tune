#!/usr/bin/env bash
# Quick status of the stack. Exit code 1 if anything is unhealthy.
set -uo pipefail
cd "${STACK_DIR:-/srv/stack}"
set -a; . ./.env; set +a

fail=0
for svc in navidrome postgres caddy sync-api; do
  state=$(docker inspect -f '{{.State.Health.Status}}' "$svc" 2>/dev/null || echo "missing")
  printf '%-12s %s\n' "$svc" "$state"
  [ "$state" = "healthy" ] || fail=1
done

code=$(curl -s -o /dev/null -w '%{http_code}' "https://$TS_HOSTNAME/ping")
printf '%-12s %s\n' "https:/ping" "$code"
[ "$code" = "200" ] || fail=1

exit $fail
