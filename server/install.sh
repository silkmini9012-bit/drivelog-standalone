#!/usr/bin/env bash
# DriveLog 개인 서버 설치 (Ubuntu). 보통은 my-server.sh가 대신 실행한다
#   curl -fsSL https://raw.githubusercontent.com/silkmini9012-bit/drivelog-standalone/main/server/install.sh | sudo bash
set -euo pipefail
DIR=/opt/drivelog
REPO=https://github.com/silkmini9012-bit/drivelog-standalone.git
say() { printf '\n\033[1;34m▶ %s\033[0m\n' "$*"; }

say "1/5 메모리 여유 공간(스왑) 2GB"
if ! swapon --show | grep -q /swapfile; then
  fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile >/dev/null && swapon /swapfile
  grep -q /swapfile /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

say "2/5 docker, git 설치"
command -v docker >/dev/null || curl -fsSL https://get.docker.com | sh
command -v git >/dev/null || (apt-get update -qq && apt-get install -y -qq git)

say "3/5 프로그램 받기"
if [ -d "$DIR/.git" ]; then git -C "$DIR" pull -q; else git clone -q --depth 1 "$REPO" "$DIR"; fi
cd "$DIR/server"

say "4/5 주소와 방화벽"
IP=$(curl -fsS https://api.ipify.org || curl -fsS https://ifconfig.me)
BASE="${IP//./-}.sslip.io"
[ -f .env ] || touch .env
grep -q '^BASE_DOMAIN=' .env || echo "BASE_DOMAIN=$BASE" >> .env
chmod 600 .env
# Oracle Ubuntu 이미지는 iptables로 막혀 있음 → 80, 443, 8443 열기
for p in 80 443 8443; do iptables -C INPUT -p tcp --dport $p -j ACCEPT 2>/dev/null || iptables -I INPUT -p tcp --dport $p -j ACCEPT || true; done
DEBIAN_FRONTEND=noninteractive apt-get install -y -qq iptables-persistent >/dev/null 2>&1 || true
command -v netfilter-persistent >/dev/null && netfilter-persistent save >/dev/null 2>&1 || true

say "5/5 서버 시작"
mkdir -p data caddy-data
docker compose up -d --build
# 자동 업데이트는 직접 켠 서버에서만 (남의 저장소 코드가 내 서버에서 저절로 실행되지 않게)
[ "${AUTO_UPDATE:-}" != 1 ] || echo "0 4 * * * root cd $DIR && git pull -q && cd server && docker compose up -d --build >/dev/null 2>&1" > /etc/cron.d/drivelog-update
for i in $(seq 1 30); do curl -fsS "https://$BASE/health" >/dev/null 2>&1 && break; sleep 5; done
curl -fsS "https://$BASE/health" >/dev/null && echo "✅ 완료: https://$BASE" || echo "⚠ 아직 https://$BASE 응답 없음 (인증서 발급 중일 수 있음)"
