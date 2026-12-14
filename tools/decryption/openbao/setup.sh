#!/usr/bin/env bash
# Chuẩn bị OpenBao dev: bật Transit, tạo key, policy tách quyền writer/reader và token tương ứng.
# Dùng thuần HTTP API (curl) để cũng kiểm chứng đúng các endpoint mà adapter sẽ gọi.
# Token dev được ghi vào .dev-tokens.env (quyền 600, đã gitignore).
set -euo pipefail

BAO_ADDR="${BAO_ADDR:-http://127.0.0.1:8200}"
ROOT_TOKEN="${ROOT_TOKEN:-dev-root}"
MOUNT="${MOUNT:-transit}"
KEY="${KEY:-airbyte-pii-dev}"
OUT="$(cd "$(dirname "$0")" && pwd)/.dev-tokens.env"

api() { # api METHOD PATH [JSON]
  curl -sS -X "$1" -H "X-Vault-Token: $ROOT_TOKEN" -H 'Content-Type: application/json' \
    ${3:+--data "$3"} "$BAO_ADDR/v1/$2"
}

echo "== chờ OpenBao sẵn sàng"
for _ in $(seq 1 30); do
  curl -fsS "$BAO_ADDR/v1/sys/health" >/dev/null 2>&1 && break
  sleep 1
done
curl -fsS "$BAO_ADDR/v1/sys/health" >/dev/null || { echo "OpenBao không phản hồi tại $BAO_ADDR"; exit 1; }

echo "== bật Transit tại $MOUNT/"
if api GET sys/mounts | python3 -c "import sys,json; sys.exit(0 if '$MOUNT/' in json.load(sys.stdin).get('data',{}) else 1)"; then
  echo "đã bật"
else
  api POST "sys/mounts/$MOUNT" '{"type":"transit"}' >/dev/null
fi

echo "== tạo key $KEY (aes256-gcm96, derived=false, không exportable)"
api POST "$MOUNT/keys/$KEY" '{"type":"aes256-gcm96","derived":false,"exportable":false}' >/dev/null

echo "== tạo policy writer (chỉ encrypt) và reader (chỉ decrypt)"
python3 - "$BAO_ADDR" "$ROOT_TOKEN" "$MOUNT" "$KEY" <<'PY'
import json, sys, urllib.request
addr, tok, mount, key = sys.argv[1:5]
def put(name, cap_path):
    body = json.dumps({"policy": f'path "{cap_path}" {{ capabilities = ["update"] }}'}).encode()
    req = urllib.request.Request(f"{addr}/v1/sys/policies/acl/{name}", data=body, method="PUT",
                                 headers={"X-Vault-Token": tok, "Content-Type": "application/json"})
    urllib.request.urlopen(req).read()
put("airbyte-writer", f"{mount}/encrypt/{key}")
put("airbyte-reader", f"{mount}/decrypt/{key}")
PY

mk_token() { # mk_token POLICY -> in token ra stdout
  api POST auth/token/create "{\"policies\":[\"$1\"],\"no_default_policy\":true,\"ttl\":\"8h\"}" \
    | python3 -c "import sys,json; print(json.load(sys.stdin)['auth']['client_token'])"
}
WRITER_TOKEN="$(mk_token airbyte-writer)"
READER_TOKEN="$(mk_token airbyte-reader)"

umask 177
cat > "$OUT" <<EOF
BAO_ADDR=$BAO_ADDR
TRANSIT_MOUNT=$MOUNT
TRANSIT_KEY=$KEY
WRITER_TOKEN=$WRITER_TOKEN
READER_TOKEN=$READER_TOKEN
ROOT_TOKEN=$ROOT_TOKEN
EOF
echo "== xong. Token dev ghi tại $OUT (8 giờ, chỉ dùng cho local)"
