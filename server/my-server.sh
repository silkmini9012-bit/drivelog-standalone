#!/usr/bin/env bash
# 내 구글 계정에 나만 쓰는 DriveLog 서버를 만든다 (Google Cloud Shell에서 실행).
#   curl -fsSL https://raw.githubusercontent.com/silkmini9012-bit/drivelog-standalone/main/server/my-server.sh | bash -s -- <앱이 준 코드>
# 다시 실행해도 안전: 이미 있으면 새로 만들지 않고, 새 폰(코드)을 연결할 수 있게 바꾸고 서버 프로그램을 새 버전으로 고친다.
# (차 열쇠, 연결, 초대한 지인은 그대로 남는다)
# 서버: e2-micro 1대, us-west1, 표준 디스크 30GB (구글 무료 등급). 이메일 등 개인정보는 읽거나 보내지 않는다.
set -euo pipefail
main() {
CODE="${1:-}"
ZONE=us-west1-b
NAME=drivelog
RAW=https://raw.githubusercontent.com/silkmini9012-bit/drivelog-standalone/main/server
say() { printf '\n\033[1;34m▶ %s\033[0m\n' "$*"; }
die() { printf '\n\033[1;31m✋ %s\033[0m\n' "$*"; exit 1; }
[[ "$CODE" =~ ^[a-z0-9]{20}$ ]] || die "코드가 없거나 잘렸어요. 앱에서 '명령 복사'를 다시 누르고 붙여넣어 주세요."
gcloud projects list --limit=1 --quiet >/dev/null 2>&1 || die "구글 승인이 아직이에요. 승인 창이 뜨면 승인하고, 명령을 다시 붙여넣어 주세요."

say "1/6 구글 클라우드 가입 확인"
billing() { gcloud billing accounts list --filter=open=true --format='value(name.basename())' --quiet 2>/dev/null | head -1; }
BILLING=$(billing || true)
if [ -z "$BILLING" ]; then
  echo "아직 가입(카드 확인)이 안 됐어요. 아래 주소에서 무료 체험에 가입해 주세요:"
  echo "   https://console.cloud.google.com/freetrial"
  echo "가입이 끝나면 여기서 저절로 이어져요. 이 창은 그대로 두세요."
  for _ in $(seq 1 120); do sleep 15; BILLING=$(billing || true); [ -n "$BILLING" ] && break; printf .; done
  [ -n "$BILLING" ] || die "30분 동안 가입을 못 찾았어요. 가입한 뒤 명령을 다시 붙여넣어 주세요."
fi
echo ok

say "2/6 내 프로젝트"
PROJECT=$(gcloud projects list --filter='name=drivelog AND lifecycleState=ACTIVE' --format='value(projectId)' --quiet | head -1 || true)
if [ -z "$PROJECT" ]; then
  PROJECT="drivelog-$(head -c4 /dev/urandom | od -An -tx1 | tr -d ' \n')"
  gcloud projects create "$PROJECT" --name=drivelog --quiet
fi
gcloud config set project "$PROJECT" --quiet >/dev/null 2>&1
[ "$(gcloud billing projects describe "$PROJECT" --format='value(billingEnabled)' --quiet 2>/dev/null || true)" = True ] || \
  gcloud billing projects link "$PROJECT" --billing-account="$BILLING" --quiet >/dev/null
echo "$PROJECT"

say "3/6 필요한 기능 켜기 (1~2분)"
gcloud services enable compute.googleapis.com billingbudgets.googleapis.com --quiet
gcloud compute firewall-rules describe drivelog-web --quiet >/dev/null 2>&1 || \
  gcloud compute firewall-rules create drivelog-web --allow=tcp:80,tcp:443,tcp:8443 --target-tags=drivelog --quiet >/dev/null
echo ok

say "4/6 요금 알림 (약 1천원이 넘으면 구글이 메일로 알려줌)"
if gcloud billing budgets list --billing-account="$BILLING" --format='value(displayName)' --quiet 2>/dev/null | grep -q drivelog; then
  echo "이미 있어요"
else
  CUR=$(gcloud billing accounts describe "$BILLING" --format='value(currencyCode)' --quiet 2>/dev/null || true)
  AMT=$([ "$CUR" = KRW ] && echo 1000KRW || echo "1${CUR:-USD}")
  gcloud billing budgets create --billing-account="$BILLING" --display-name=drivelog-budget --budget-amount="$AMT" \
    --threshold-rule=percent=0.01 --threshold-rule=percent=1.0 --quiet >/dev/null 2>&1 && echo "$AMT" || echo "⚠ 알림은 못 만들었어요 (서버는 계속 만들어요)"
fi

say "5/6 내 서버"
TAG=$(date +%s)
STATUS=$(gcloud compute instances describe $NAME --zone=$ZONE --format='value(status)' --quiet 2>/dev/null || true)
T=$(mktemp)
cat > "$T" <<EOS
#!/bin/bash
[ "\$(cat /opt/drivelog-installed 2>/dev/null)" = "$TAG" ] && exit 0
curl -fsSL $RAW/install.sh | bash > /var/log/drivelog-install.log 2>&1 && echo "$TAG" > /opt/drivelog-installed
EOS
if [ -z "$STATUS" ]; then
  gcloud compute instances create $NAME --zone=$ZONE --machine-type=e2-micro \
    --image-family=ubuntu-2404-lts-amd64 --image-project=ubuntu-os-cloud \
    --boot-disk-size=30GB --boot-disk-type=pd-standard --tags=drivelog \
    --no-service-account --no-scopes \
    --metadata=drivelog-code="$CODE" --metadata-from-file=startup-script="$T" --quiet >/dev/null
  echo "만들었어요"
else
  gcloud compute instances add-metadata $NAME --zone=$ZONE --metadata=drivelog-code="$CODE" --metadata-from-file=startup-script="$T" --quiet >/dev/null
  # 다시 켜지면서 새 버전을 받는다. 주소(IP)는 그대로
  if [ "$STATUS" = RUNNING ]; then gcloud compute instances reset $NAME --zone=$ZONE --quiet >/dev/null
  else gcloud compute instances start $NAME --zone=$ZONE --quiet >/dev/null; fi
  echo "이미 있는 서버에 이 폰을 연결할 수 있게 하고, 새 버전으로 고치는 중이에요"
fi
rm -f "$T"
IP=$(gcloud compute instances describe $NAME --zone=$ZONE --format='value(networkInterfaces[0].accessConfigs[0].natIP)' --quiet)
URL="https://${IP//./-}.sslip.io"

say "6/6 서버가 켜질 때까지 기다리기 (처음엔 5~15분)"
OK=
# 버전 4 이상이 대답해야 끝 (다시 켜지는 동안 예전 버전이 잠깐 대답할 수 있음)
for _ in $(seq 1 120); do curl -fsS -m 8 "$URL/health" 2>/dev/null | grep -qE '"v":([4-9]|[1-9][0-9])' && { OK=1; break; }; printf .; sleep 10; done
[ -n "$OK" ] || die "아직 서버가 안 켜졌어요. 10분 뒤 같은 명령을 다시 붙여넣어 주세요. (서버 숫자: $IP)"

printf '\n\n\033[1;32m✅ 다 됐어요! DriveLog 앱으로 돌아가서 이 숫자를 넣으세요\033[0m\n\n        \033[1;33m%s\033[0m\n\n폰에서 보고 있다면 이 주소를 눌러도 돼요: %s/connect\n' "$IP" "$URL"
}
# 전부 내려받은 뒤에 실행 (중간에 끊겨 반만 실행되거나, 다른 명령이 이 글을 입력으로 먹지 않게)
main "$@" </dev/null
