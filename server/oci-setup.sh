#!/usr/bin/env bash
# Oracle Cloud Shell에서 실행: 무료 서버(Always Free) + 네트워크 + 1달러 예산 알림을 한 번에 만듦
#   curl -fsSL https://raw.githubusercontent.com/silkmini9012-bit/drivelog-standalone/main/server/oci-setup.sh | bash -s -- <이메일>
# 서버 출입키는 Cloud Shell 안에 만들어 둠 (Cloud Shell에서 ssh ubuntu@IP 로 점검 가능)
# 유료 자원은 만들지 않음 (VM.Standard.E2.1.Micro = Always Free, 부트 디스크 50GB = 무료 200GB 안)
set -euo pipefail
EMAIL="${1:-}"
[ -f ~/.ssh/id_rsa ] || ssh-keygen -q -t rsa -b 3072 -N "" -f ~/.ssh/id_rsa
SSH_KEY=$(cat ~/.ssh/id_rsa.pub)
T="${OCI_TENANCY:?Cloud Shell에서 실행하세요}"
NAME=drivelog
SHAPE=VM.Standard.E2.1.Micro
say() { printf '\n\033[1;34m▶ %s\033[0m\n' "$*"; }
q() { oci "$@" 2>/dev/null; }

say "1/6 가용 영역"
AD=$(oci iam availability-domain list -c "$T" --query 'data[0].name' --raw-output)
echo "$AD"

say "2/6 네트워크 (VCN, 인터넷 게이트웨이, 방화벽 22·80·443·8443)"
VCN=$(q network vcn list -c "$T" --display-name $NAME-vcn --query 'data[0].id' --raw-output || true)
if [ -z "$VCN" ] || [ "$VCN" = "None" ]; then
  VCN=$(oci network vcn create -c "$T" --cidr-block 10.0.0.0/16 --display-name $NAME-vcn --dns-label drivelog --wait-for-state AVAILABLE --query data.id --raw-output)
fi
IGW=$(q network internet-gateway list -c "$T" --vcn-id "$VCN" --query 'data[0].id' --raw-output || true)
if [ -z "$IGW" ] || [ "$IGW" = "None" ]; then
  IGW=$(oci network internet-gateway create -c "$T" --vcn-id "$VCN" --is-enabled true --display-name $NAME-igw --wait-for-state AVAILABLE --query data.id --raw-output)
fi
RT=$(oci network vcn get --vcn-id "$VCN" --query 'data."default-route-table-id"' --raw-output)
oci network route-table update --rt-id "$RT" --force --route-rules "[{\"destination\":\"0.0.0.0/0\",\"destinationType\":\"CIDR_BLOCK\",\"networkEntityId\":\"$IGW\"}]" >/dev/null
SL=$(oci network vcn get --vcn-id "$VCN" --query 'data."default-security-list-id"' --raw-output)
rule() { echo "{\"source\":\"0.0.0.0/0\",\"protocol\":\"6\",\"isStateless\":false,\"tcpOptions\":{\"destinationPortRange\":{\"min\":$1,\"max\":$1}}}"; }
oci network security-list update --security-list-id "$SL" --force \
  --ingress-security-rules "[$(rule 22),$(rule 80),$(rule 443),$(rule 8443)]" \
  --egress-security-rules '[{"destination":"0.0.0.0/0","protocol":"all","isStateless":false}]' >/dev/null
SUB=$(q network subnet list -c "$T" --vcn-id "$VCN" --query 'data[0].id' --raw-output || true)
if [ -z "$SUB" ] || [ "$SUB" = "None" ]; then
  SUB=$(oci network subnet create -c "$T" --vcn-id "$VCN" --cidr-block 10.0.0.0/24 --display-name $NAME-subnet --dns-label pub --wait-for-state AVAILABLE --query data.id --raw-output)
fi
echo "네트워크 준비 완료"

say "3/6 1달러 예산 알림 (1센트라도 쓰이면 메일)"
B=$(oci budgets budget budget list -c "$T" --all --query "data[?\"display-name\"=='$NAME-1usd'].id | [0]" --raw-output 2>/dev/null || true)
if [ -z "$B" ] || [ "$B" = "None" ] || [ "$B" = "null" ]; then
  B=$(oci budgets budget budget create -c "$T" --target-type COMPARTMENT --targets "[\"$T\"]" --amount 1 --reset-period MONTHLY --display-name $NAME-1usd --query data.id --raw-output)
  echo "예산 만듦"
fi
if [ -n "$EMAIL" ] && [ "$(oci budgets budget alert-rule list --budget-id "$B" --query 'length(data)' --raw-output 2>/dev/null || echo 0)" = "0" ]; then
  oci budgets budget alert-rule create --budget-id "$B" --type ACTUAL --threshold 1 --threshold-type PERCENTAGE --recipients "$EMAIL" --display-name any-spend --message "Oracle 요금이 발생했어요. 확인해 주세요." >/dev/null
  echo "알림 메일: $EMAIL"
fi
oci budgets budget alert-rule list --budget-id "$B" --query 'data[].{"기준(%)":threshold,"받는사람":recipients}' --output table

say "4/6 Ubuntu 이미지 (인텔/AMD용, ARM용)"
img() { oci compute image list -c "$T" --operating-system "Canonical Ubuntu" --operating-system-version "24.04" --shape "$1" --sort-by TIMECREATED --sort-order DESC \
  --query "data[?!contains(\"display-name\",'Minimal')] | [0].id" --raw-output; }
IMG_X86=$(img VM.Standard.E2.1.Micro)
IMG_ARM=$(img VM.Standard.A1.Flex)
oci compute image get --image-id "$IMG_X86" --query 'data."display-name"' --raw-output
oci compute image get --image-id "$IMG_ARM" --query 'data."display-name"' --raw-output

say "5/6 무료 서버 만들기 (Always Free: E2.1.Micro 또는 A1.Flex 1코어 6GB, 빈자리 나는 쪽)"
INST=$(q compute instance list -c "$T" --display-name $NAME --lifecycle-state RUNNING --query 'data[0].id' --raw-output || true)
if [ -z "$INST" ] || [ "$INST" = "None" ]; then
  UD=$(printf '#!/bin/bash\ncurl -fsSL https://raw.githubusercontent.com/silkmini9012-bit/drivelog-standalone/main/server/install.sh | bash -s -- %s > /var/log/drivelog-install.log 2>&1\n' "$EMAIL" | base64 -w0)
  META=$(python3 -c 'import json,sys; print(json.dumps({"ssh_authorized_keys": sys.argv[1], "user_data": sys.argv[2]}))' "$SSH_KEY" "$UD")
  for i in $(seq 1 60); do
    if [ $((i % 2)) -eq 1 ]; then SHAPE=VM.Standard.E2.1.Micro; IMG=$IMG_X86; CFG=(); else SHAPE=VM.Standard.A1.Flex; IMG=$IMG_ARM; CFG=(--shape-config '{"ocpus":1,"memoryInGBs":6}'); fi
    if OUT=$(oci compute instance launch -c "$T" --availability-domain "$AD" --shape $SHAPE "${CFG[@]}" --subnet-id "$SUB" --image-id "$IMG" \
      --assign-public-ip true --display-name $NAME --metadata "$META" --wait-for-state RUNNING --query data.id --raw-output 2>&1); then
      INST=$(echo "$OUT" | grep -o 'ocid1.instance[^" ]*' | head -1); break
    fi
    if echo "$OUT" | grep -q -E 'TooManyRequests|Out of host capacity|InternalError'; then
      echo "$(date +%H:%M) $SHAPE: $(echo "$OUT" | grep -o -E 'TooManyRequests|Out of host capacity|InternalError' | head -1) → 잠시 뒤 다시 ($i/60)"; sleep 30
    else
      echo "$OUT"; echo "❌ 서버를 못 만들었어요"; exit 1
    fi
  done
  [ -n "${INST:-}" ] || { echo "❌ 1시간 동안 빈자리가 안 났어요. 나중에 다시 실행하세요."; exit 1; }
fi

say "6/6 공인 IP"
IP=$(oci compute instance list-vnics --instance-id "$INST" --query 'data[0]."public-ip"' --raw-output)
echo "SERVER_IP=$IP"
echo "SERVER_URL=https://${IP//./-}.sslip.io"
echo "✅ 끝. 서버 프로그램은 5~10분 안에 자동 설치돼요."
