#!/usr/bin/env python3
"""Self-update for the step 0 test app: encrypt the APK, and announce it.

1. encrypt:  publish-update.py encrypt [--apk APK] [--out FILE]
   Writes the encrypted update file (format in UpdateBlob.kt:
   FRU1 | iv | AES-256-CTR(apk) | HMAC-SHA256) and prints the version and
   the authentication tag. Upload FILE somewhere the phones can download it.
2. announce: publish-update.py announce --url URL [--file FILE] [--code test]
   Sends an FCM message of type "update" (version, URL, tag) to both topics
   of the pairing code, so every phone, caller and callee, fetches it.

The key is UPDATE_KEY in <secrets>/update.env (64 bytes, hex): the same key
is built into the debug app. The version comes from output-metadata.json
next to the APK (written by the Android Gradle plugin). Needs openssl.
"""
import argparse
import hashlib
import hmac
import importlib.util
import json
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SECRETS = os.environ.get("FAMRUF_SECRETS_DIR", os.path.join(ROOT, "secrets"))
DEFAULT_APK = os.path.join(ROOT, "build", "android", "app", "outputs", "apk", "debug", "app-debug.apk")
DEFAULT_OUT = os.path.join(ROOT, "build", "update", "famruf-update.bin")
MAGIC = b"FRU1"


def load_key(key_hex: str | None) -> bytes:
    if key_hex is None:
        with open(os.path.join(SECRETS, "update.env"), encoding="utf-8") as f:
            key_hex = next(line.split("=", 1)[1].strip() for line in f if line.startswith("UPDATE_KEY="))
    key = bytes.fromhex(key_hex)
    if len(key) != 64:
        sys.exit("UPDATE_KEY must be 64 bytes")
    return key


def version_of(apk: str) -> tuple[int, str]:
    meta = os.path.join(os.path.dirname(apk), "output-metadata.json")
    with open(meta, encoding="utf-8") as f:
        el = json.load(f)["elements"][0]
    return int(el["versionCode"]), el["versionName"]


def encrypt(apk: str, out: str, key: bytes) -> str:
    iv = os.urandom(16)
    ct = subprocess.run(["openssl", "enc", "-aes-256-ctr", "-K", key[:32].hex(), "-iv", iv.hex(), "-in", apk],
                        capture_output=True, check=True).stdout
    body = MAGIC + iv + ct
    tag = hmac.new(key[32:], body, hashlib.sha256).digest()
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    with open(out, "wb") as f:
        f.write(body + tag)
    return tag.hex()


def tag_of(path: str) -> str:
    with open(path, "rb") as f:
        f.seek(-32, os.SEEK_END)
        return f.read().hex()


def caller_module():
    spec = importlib.util.spec_from_file_location("step0_caller", os.path.join(ROOT, "tools", "step0-caller.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    e = sub.add_parser("encrypt")
    e.add_argument("--apk", default=DEFAULT_APK)
    e.add_argument("--out", default=DEFAULT_OUT)
    e.add_argument("--key-hex", help="key for tests (default: UPDATE_KEY from the secrets)")
    a = sub.add_parser("announce")
    a.add_argument("--url", required=True, help="where the phones download the encrypted file")
    a.add_argument("--file", default=DEFAULT_OUT, help="the encrypted file (for its tag)")
    a.add_argument("--apk", default=DEFAULT_APK, help="the APK it was made from (for its version)")
    a.add_argument("--code", default="test", help="pairing code (default: test)")
    args = ap.parse_args()

    if args.cmd == "encrypt":
        key = load_key(args.key_hex)
        tag = encrypt(args.apk, args.out, key)
        try:
            vc, vn = version_of(args.apk)
            print(f"version {vn} ({vc})")
        except (OSError, KeyError, ValueError):
            pass
        print(f"wrote {args.out} ({os.path.getsize(args.out)} bytes), tag {tag}")
        return

    vc, vn = version_of(args.apk)
    tag = tag_of(args.file)
    caller = caller_module()
    with open(os.path.join(SECRETS, "firebase", "service-account.json"), encoding="utf-8") as f:
        sa = json.load(f)
    base = "step0-" + re.sub(r"[^a-zA-Z0-9_.~-]", "_", args.code)
    data = {"type": "update", "versionCode": str(vc), "versionName": vn, "url": args.url, "tag": tag}
    for topic in (base, base + "-b"):
        caller.send(sa, topic, data, ttl="86400s")
    print(f"announced {vn} ({vc}) to {base} and {base}-b")


if __name__ == "__main__":
    main()
