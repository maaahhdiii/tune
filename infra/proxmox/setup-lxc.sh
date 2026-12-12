#!/usr/bin/env bash
# Run INSIDE the LXC as root. Installs Docker, Tailscale, creates folders.
set -euo pipefail

export DEBIAN_FRONTEND=noninteractive

echo "==> Base packages"
apt-get update
apt-get install -y ca-certificates curl gnupg jq cron rsync

echo "==> Docker Engine + Compose plugin"
install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/debian/gpg -o /etc/apt/keyrings/docker.asc
chmod a+r /etc/apt/keyrings/docker.asc
. /etc/os-release
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/debian $VERSION_CODENAME stable" \
  > /etc/apt/sources.list.d/docker.list
apt-get update
apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
systemctl enable --now docker

echo "==> Tailscale"
curl -fsSL https://tailscale.com/install.sh | sh
systemctl enable --now tailscaled

echo "==> music user (uid/gid 1000) and folders"
getent group music >/dev/null || groupadd -g 1000 music
id music >/dev/null 2>&1 || useradd -u 1000 -g 1000 -M -s /usr/sbin/nologin music
mkdir -p /srv/music /srv/music-inbox /srv/music-staging /srv/stack /srv/backups
chown 1000:1000 /srv/music-staging

echo
echo "Done. Next steps:"
echo "  1) tailscale up --hostname=music      (open the printed URL to log in)"
echo "  2) In the Tailscale admin console: DNS -> enable MagicDNS and HTTPS Certificates"
echo "  3) Copy the repo's deploy/ folder to /srv/stack and follow deploy/README.md"
