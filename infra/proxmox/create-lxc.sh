#!/usr/bin/env bash
# Run on the PROXMOX HOST as root.
# Creates an unprivileged Debian 12 LXC able to run Docker + Tailscale,
# with the music dataset bind-mounted at /srv/music.
#
# Usage:  CTID=210 MUSIC_HOST_PATH=/tank/music STORAGE=local-lvm BRIDGE=vmbr0 ./create-lxc.sh
set -euo pipefail

CTID="${CTID:-113}"
HOSTNAME="${HOSTNAME_LXC:-music}"
STORAGE="${STORAGE:-local-lvm}"          # rootfs storage
ROOTFS_GB="${ROOTFS_GB:-8}"
CORES="${CORES:-2}"
MEMORY_MB="${MEMORY_MB:-1024}"
SWAP_MB="${SWAP_MB:-512}"
BRIDGE="${BRIDGE:-vmbr0}"
IPCONF="${IPCONF:-ip=dhcp}"              # or e.g. ip=192.168.1.50/24,gw=192.168.1.1
MUSIC_HOST_PATH="${MUSIC_HOST_PATH:?set MUSIC_HOST_PATH to your music folder on the host, e.g. /tank/music}"
INBOX_HOST_PATH="${INBOX_HOST_PATH:-${MUSIC_HOST_PATH%/}-inbox}"

# Unprivileged LXC maps container uid 1000 -> host uid 101000.
LXC_UID_ON_HOST=101000

echo "==> Updating template list"
pveam update >/dev/null
TEMPLATE=$(pveam available --section system | awk '/debian-12-standard/ {print $2}' | sort -V | tail -n1)
[ -n "$TEMPLATE" ] || { echo "No debian-12 template found"; exit 1; }
if ! pveam list local | grep -q "$TEMPLATE"; then
  echo "==> Downloading $TEMPLATE"
  pveam download local "$TEMPLATE"
fi

if pct status "$CTID" >/dev/null 2>&1; then
  echo "CT $CTID already exists, aborting."; exit 1
fi

echo "==> Preparing host folders"
mkdir -p "$MUSIC_HOST_PATH" "$INBOX_HOST_PATH"
# Give the container's uid 1000 ownership (does NOT touch file contents).
chown -R "$LXC_UID_ON_HOST:$LXC_UID_ON_HOST" "$MUSIC_HOST_PATH" "$INBOX_HOST_PATH"

echo "==> Creating CT $CTID"
pct create "$CTID" "local:vztmpl/$TEMPLATE" \
  --hostname "$HOSTNAME" \
  --unprivileged 1 \
  --features nesting=1,keyctl=1 \
  --cores "$CORES" --memory "$MEMORY_MB" --swap "$SWAP_MB" \
  --rootfs "$STORAGE:$ROOTFS_GB" \
  --net0 "name=eth0,bridge=$BRIDGE,$IPCONF" \
  --onboot 1 \
  --ostype debian \
  --mp0 "$MUSIC_HOST_PATH,mp=/srv/music,backup=0" \
  --mp1 "$INBOX_HOST_PATH,mp=/srv/music-inbox,backup=0"

echo "==> Allowing /dev/net/tun (needed by Tailscale)"
CONF="/etc/pve/lxc/$CTID.conf"
grep -q "c 10:200" "$CONF" || cat >>"$CONF" <<'EOF'
lxc.cgroup2.devices.allow: c 10:200 rwm
lxc.mount.entry: /dev/net/tun dev/net/tun none bind,create=file
EOF

pct start "$CTID"
echo
echo "Done. Next:"
echo "  pct push $CTID setup-lxc.sh /root/setup-lxc.sh && pct exec $CTID -- bash /root/setup-lxc.sh"
