#!/usr/bin/env bash
# Google Cloud Shell에서 실행: 평생 무료(Free Tier) e2-micro 서버 + 방화벽 + 예산 알림
#   curl -fsSL https://raw.githubusercontent.com/silkmini9012-bit/drivelog-standalone/main/server/gcp-setup.sh | bash -s -- <결제계정ID> <이메일>
# 무료 조건: e2-micro 1대, 미국(us-west1/us-central1/us-east1), 표준 디스크 30GB 이하
set -euo pipefail
BILLING="${1:?결제 계정 ID}"
EMAIL="${2:-}"
ZONE=us-west1-b
NAME=drivelog
say() { printf '\n\033[1;34m▶ %s\033[0m\n' "$*"; }

say "1/6 프로젝트"
PROJECT=$(gcloud projects list --filter="name:drivelog" --format="value(projectId)" | head -1)
if [ -z "$PROJECT" ]; then
  PROJECT="drivelog-$(head -c4 /dev/urandom | od -An -tx1 | tr -d ' \n')"
  gcloud projects create "$PROJECT" --name=drivelog --quiet
fi
gcloud config set project "$PROJECT" --quiet >/dev/null
gcloud billing projects link "$PROJECT" --billing-account="$BILLING" --quiet >/dev/null
echo "$PROJECT"

say "2/6 Compute API 켜기 (1~2분)"
gcloud services enable compute.googleapis.com billingbudgets.googleapis.com --quiet

say "3/6 방화벽 80·443·8443"
gcloud compute firewall-rules describe drivelog-web >/dev/null 2>&1 || \
  gcloud compute firewall-rules create drivelog-web --allow=tcp:80,tcp:443,tcp:8443 --target-tags=drivelog --quiet >/dev/null
echo ok

say "4/6 예산 알림 (1천원 넘으면 메일)"
if ! gcloud billing budgets list --billing-account="$BILLING" --format="value(displayName)" 2>/dev/null | grep -q drivelog; then
  CUR=$(gcloud billing accounts describe "$BILLING" --format="value(currencyCode)" 2>/dev/null || echo KRW)
  AMT=$([ "$CUR" = "USD" ] && echo 1USD || echo "1000$CUR")
  gcloud billing budgets create --billing-account="$BILLING" --display-name=drivelog-budget --budget-amount="$AMT" \
    --threshold-rule=percent=0.01 --threshold-rule=percent=1.0 --quiet >/dev/null && echo "예산 $AMT, 결제 계정 관리자 메일로 알림"
else
  echo "이미 있음"
fi

say "5/6 무료 서버 (e2-micro, $ZONE)"
if ! gcloud compute instances describe $NAME --zone=$ZONE >/dev/null 2>&1; then
  cat > /tmp/startup.sh <<EOS
#!/bin/bash
[ -f /opt/drivelog-installed ] && exit 0
curl -fsSL https://raw.githubusercontent.com/silkmini9012-bit/drivelog-standalone/main/server/install.sh | bash -s -- $EMAIL > /var/log/drivelog-install.log 2>&1 && touch /opt/drivelog-installed
EOS
  gcloud compute instances create $NAME --zone=$ZONE --machine-type=e2-micro \
    --image-family=ubuntu-2404-lts-amd64 --image-project=ubuntu-os-cloud \
    --boot-disk-size=30GB --boot-disk-type=pd-standard --tags=drivelog \
    --metadata-from-file=startup-script=/tmp/startup.sh --quiet
fi

say "6/6 공인 IP"
IP=$(gcloud compute instances describe $NAME --zone=$ZONE --format="value(networkInterfaces[0].accessConfigs[0].natIP)")
echo "SERVER_IP=$IP"
echo "SERVER_URL=https://${IP//./-}.sslip.io"
echo "✅ 끝. 서버 프로그램은 5~10분 안에 자동 설치돼요."
