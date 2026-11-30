#!/usr/bin/env bash
# Sets up a fresh Ubuntu server (e.g. an Oracle Cloud Always Free Ampere A1 VM) to run the app:
# installs Docker, opens the web ports, creates deploy/.env and starts everything.
#
# Usage, on the server, from the cloned repository:
#   sudo bash deploy/setup-oracle-vm.sh yourname.duckdns.org
set -euo pipefail

DOMAIN="${1:-}"
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ENV_FILE="$REPO_DIR/deploy/.env"

if [[ $EUID -ne 0 ]]; then
  echo "Please run with sudo: sudo bash deploy/setup-oracle-vm.sh <domain>" >&2
  exit 1
fi

echo "==> Installing Docker"
if ! command -v docker >/dev/null 2>&1; then
  apt-get update -qq
  apt-get install -y -qq ca-certificates curl
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
  . /etc/os-release
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu ${VERSION_CODENAME} stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update -qq
  apt-get install -y -qq docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
systemctl enable --now docker

echo "==> Opening ports 80 and 443"
# Oracle's Ubuntu images block everything but SSH in iptables, on top of the cloud firewall
if command -v iptables >/dev/null 2>&1; then
  for port in 80 443; do
    iptables -C INPUT -p tcp --dport "$port" -j ACCEPT 2>/dev/null \
      || iptables -I INPUT 5 -p tcp --dport "$port" -m state --state NEW -j ACCEPT
  done
  if command -v netfilter-persistent >/dev/null 2>&1; then
    netfilter-persistent save
  fi
fi
echo "    Also allow TCP 80 and 443 in the VM's subnet security list in the Oracle Cloud console."

echo "==> Creating deploy/.env"
if [[ ! -f "$ENV_FILE" ]]; then
  if [[ -z "$DOMAIN" ]]; then
    PUBLIC_IP="$(curl -fsS https://api.ipify.org || true)"
    DOMAIN="${PUBLIC_IP//./-}.sslip.io"
    echo "    No domain given; using $DOMAIN"
  fi
  cp "$REPO_DIR/deploy/.env.example" "$ENV_FILE"
  sed -i "s|^DOMAIN=.*|DOMAIN=$DOMAIN|" "$ENV_FILE"
  sed -i "s|^POSTGRES_PASSWORD=.*|POSTGRES_PASSWORD=$(openssl rand -hex 24)|" "$ENV_FILE"
  chmod 600 "$ENV_FILE"
else
  echo "    deploy/.env already exists; leaving it as is"
fi

echo "==> Building and starting (the first build takes several minutes)"
docker compose -p commuter -f "$REPO_DIR/deploy/compose.yaml" --env-file "$ENV_FILE" up -d --build

DOMAIN_NOW="$(grep '^DOMAIN=' "$ENV_FILE" | cut -d= -f2)"
cat <<DONE

Done. The app will be at https://$DOMAIN_NOW once it has downloaded the schedules and
street map (the first start takes 10-20 minutes; follow along with
  docker compose -p commuter -f deploy/compose.yaml logs -f app).

Jenkins is at http://localhost:8081 on the server. From your computer, open it through SSH:
  ssh -L 8081:localhost:8081 ubuntu@<server-ip>   then browse to http://localhost:8081
The first-time admin password:
  docker compose -p commuter -f deploy/compose.yaml exec jenkins cat /var/jenkins_home/secrets/initialAdminPassword
DONE
