#!/usr/bin/env python3
"""Bước 0: xác minh hành vi OpenBao Transit mà adapter sẽ dựa vào.

Chạy sau setup.sh:  python3 tools/decryption/openbao/verify_transit.py
Chỉ dùng thư viện chuẩn. Thoát mã 0 nếu mọi kiểm tra đều đạt.
"""
import base64
import json
import os
import struct
import sys
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))


def load_env():
    env = {}
    with open(os.path.join(HERE, ".dev-tokens.env")) as f:
        for line in f:
            if "=" in line:
                k, v = line.strip().split("=", 1)
                env[k] = v
    return env


ENV = load_env()
ADDR, MOUNT, KEY = ENV["BAO_ADDR"], ENV["TRANSIT_MOUNT"], ENV["TRANSIT_KEY"]


def call(token, path, body=None, method="POST"):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(f"{ADDR}/v1/{path}", data=data, method=method,
                                 headers={"X-Vault-Token": token, "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=5) as r:
            return r.status, json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read() or b"{}")
        except Exception:
            return e.code, {}


def b64(b):
    return base64.b64encode(b).decode()


def enc(token, pt, aad=None):
    body = {"plaintext": b64(pt)}
    if aad is not None:
        body["associated_data"] = b64(aad)
    return call(token, f"{MOUNT}/encrypt/{KEY}", body)


def dec(token, ct, aad=None):
    body = {"ciphertext": ct}
    if aad is not None:
        body["associated_data"] = b64(aad)
    return call(token, f"{MOUNT}/decrypt/{KEY}", body)


# AAD nhị phân có tiền tố độ dài, giống keyset_aad trong repo (chứa byte không phải UTF-8).
def framed(*parts):
    return b"".join(struct.pack(">I", len(p)) + p for p in parts)


AAD = framed(b"io.airbyte.destination-s3-encrypted/keyset", struct.pack(">I", 1), b"profile-1") + b"\xff\x00\xfe"
OTHER_AAD = framed(b"io.airbyte.destination-s3-encrypted/keyset", struct.pack(">I", 1), b"profile-2")
KEYSET = os.urandom(120)  # kích thước gần với keyset Tink đã serialize

results = []


def check(name, ok, detail=""):
    results.append(ok)
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f"  ({detail})" if detail else ""))


W, R, ROOT = ENV["WRITER_TOKEN"], ENV["READER_TOKEN"], ENV["ROOT_TOKEN"]

# 1. encrypt có associated_data
st, resp = enc(W, KEYSET, AAD)
ct = resp.get("data", {}).get("ciphertext", "")
check("writer encrypt với associated_data nhị phân", st == 200 and bool(ct), f"HTTP {st}")
print(f"       ciphertext prefix: {ct.split(':')[0]}:{ct.split(':')[1] if ct.count(':') >= 2 else '?'}:...")

# 2. decrypt đúng AAD
st, resp = dec(R, ct, AAD)
pt = base64.b64decode(resp.get("data", {}).get("plaintext", "") or "")
check("reader decrypt với đúng AAD trả về plaintext gốc", st == 200 and pt == KEYSET, f"HTTP {st}")

# 3. sai AAD phải thất bại (đây là điểm quyết định có binding AAD thật hay không)
st, resp = dec(R, ct, OTHER_AAD)
check("decrypt với AAD SAI bị từ chối", st != 200, f"HTTP {st}")

# 4. thiếu AAD phải thất bại
st, resp = dec(R, ct, None)
check("decrypt KHÔNG gửi AAD bị từ chối", st != 200, f"HTTP {st}")

# 5. encrypt không AAD rồi decrypt có AAD phải thất bại (chống hạ cấp)
st, resp = enc(W, KEYSET, None)
ct_noaad = resp.get("data", {}).get("ciphertext", "")
st2, _ = dec(R, ct_noaad, AAD)
check("ciphertext tạo không AAD không giải mã được khi gửi AAD", st2 != 200, f"HTTP {st2}")

# 6. tách quyền
st, _ = dec(W, ct, AAD)
check("writer token KHÔNG decrypt được", st == 403, f"HTTP {st}")
st, _ = enc(R, KEYSET, AAD)
check("reader token KHÔNG encrypt được", st == 403, f"HTTP {st}")

# 7. xoay key: bản cũ vẫn giải mã, bản mới có version mới
st, _ = call(ROOT, f"{MOUNT}/keys/{KEY}/rotate")
check("xoay key (rotate)", st in (200, 204), f"HTTP {st}")
st, resp = dec(R, ct, AAD)
pt_old = base64.b64decode(resp.get("data", {}).get("plaintext", "") or "")
check("ciphertext cũ (v1) vẫn giải mã sau khi xoay", st == 200 and pt_old == KEYSET, f"HTTP {st}")
st, resp = enc(W, KEYSET, AAD)
ct_new = resp.get("data", {}).get("ciphertext", "")
check("ciphertext mới dùng version mới", ct_new.startswith("vault:v2:"), ct_new.split(":")[1] if ct_new.count(":") >= 2 else "?")

# 8. token sai
st, _ = enc("khong-hop-le", KEYSET, AAD)
check("token không hợp lệ bị từ chối", st == 403, f"HTTP {st}")

print()
print("KẾT QUẢ:", "TẤT CẢ ĐẠT" if all(results) else f"{results.count(False)} kiểm tra thất bại")
sys.exit(0 if all(results) else 1)
