#!/usr/bin/env python3
"""Step 0 caller without a second phone.

Plays the caller's part from a computer: prints a LiveKit Meet link for a
fresh room (open it in a browser: that browser is the caller's end of the
call) and sends the callee's wake-up message over FCM, exactly as the caller
app does.

Usage:
  step0-caller.py                 link, wait for Enter, then send the wake-up
  step0-caller.py --link-only     print a link for a new room and exit
  step0-caller.py --room R        send the wake-up for room R (link printed too)
  step0-caller.py --ping          send a self-test ping instead of a call
  step0-caller.py --alarm 180     simulate a fallen phone: send an alarm to
                                  every phone in the role "Anrufer" (topic
                                  step0-<code>-b) and report who joins the
                                  shared call room, for up to 180 s
  step0-caller.py --watch 60      unattended: no link; send the wake-up, ask
                                  LiveKit when the phone joins (up to 60 s),
                                  report the time, then close the room

Credentials: the folder in FAMRUF_SECRETS_DIR, or secrets/ in the repository
root (see docs/step0.md). Needs python3 and openssl; prints no secret except
the room token inside the Meet link (valid for one hour, this room only).
"""
import argparse
import base64
import hashlib
import hmac
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SECRETS = os.environ.get("FAMRUF_SECRETS_DIR", os.path.join(ROOT, "secrets"))


def b64(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def jwt(header: dict, claims: dict, sign) -> str:
    inp = b64(json.dumps(header).encode()) + "." + b64(json.dumps(claims).encode())
    return inp + "." + b64(sign(inp.encode()))


def post(url: str, data: bytes, headers: dict):
    req = urllib.request.Request(url, data=data, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, r.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def load_livekit() -> dict:
    env = {}
    with open(os.path.join(SECRETS, "livekit.env"), encoding="utf-8") as f:
        for line in f:
            if "=" in line and not line.lstrip().startswith("#"):
                k, v = line.strip().split("=", 1)
                env[k] = v
    return env


def livekit_token(lk: dict, identity: str, room: str) -> str:
    now = int(time.time())
    claims = {"iss": lk["LIVEKIT_API_KEY"], "sub": identity, "name": identity,
              "nbf": now - 10, "exp": now + 3600,
              "video": {"room": room, "roomJoin": True, "canPublish": True, "canSubscribe": True}}
    secret = lk["LIVEKIT_API_SECRET"].encode()
    return jwt({"alg": "HS256", "typ": "JWT"}, claims,
               lambda m: hmac.new(secret, m, hashlib.sha256).digest())


def admin_token(lk: dict, room: str) -> str:
    now = int(time.time())
    claims = {"iss": lk["LIVEKIT_API_KEY"], "sub": "step0-watch", "nbf": now - 10, "exp": now + 600,
              "video": {"room": room, "roomAdmin": True, "roomList": True, "roomCreate": True}}
    secret = lk["LIVEKIT_API_SECRET"].encode()
    return jwt({"alg": "HS256", "typ": "JWT"}, claims,
               lambda m: hmac.new(secret, m, hashlib.sha256).digest())


def room_service(lk: dict, room: str, method: str, body: dict):
    base = lk["LIVEKIT_URL"].replace("wss://", "https://").replace("ws://", "http://").rstrip("/")
    code, text = post(f"{base}/twirp/livekit.RoomService/{method}", json.dumps(body).encode(),
                      {"Authorization": "Bearer " + admin_token(lk, room),
                       "Content-Type": "application/json"})
    return code, (json.loads(text) if text.strip().startswith("{") else {})


def watch(lk: dict, room: str, sent: float, limit: int) -> int:
    seen = {}
    while time.time() - sent < limit:
        code, r = room_service(lk, room, "ListParticipants", {"room": room})
        if code == 200:
            for p in r.get("participants", []):
                ident = p.get("identity", "?")
                if ident not in seen:
                    seen[ident] = time.time() - sent
                    print(f"  joined: {ident} after {seen[ident]:.1f} s")
            if seen:
                break
        time.sleep(0.5)
    if not seen:
        print(f"RESULT: nobody joined within {limit} s")
    time.sleep(3)
    code, _ = room_service(lk, room, "DeleteRoom", {"room": room})
    print(f"Room closed (HTTP {code}).")
    return 0 if seen else 1


def watch_group(lk: dict, room: str, sent: float, limit: int) -> int:
    """Report every join and leave in the room until it is empty again or time runs out."""
    present = set()
    ever = set()
    while time.time() - sent < limit:
        code, r = room_service(lk, room, "ListParticipants", {"room": room})
        now = {p.get("identity", "?") for p in r.get("participants", [])} if code == 200 else set()
        for ident in sorted(now - present):
            print(f"  joined: {ident} after {time.time() - sent:.1f} s ({len(now)} in the call)")
        for ident in sorted(present - now):
            print(f"  left:   {ident} after {time.time() - sent:.1f} s ({len(now)} in the call)")
        present = now
        ever |= now
        if ever and not present:
            break
        time.sleep(1)
    print(f"RESULT: {len(ever)} phone(s) joined: {', '.join(sorted(ever)) or 'none'}")
    room_service(lk, room, "DeleteRoom", {"room": room})
    return 0 if ever else 1


def fcm_access_token(sa: dict) -> str:
    now = int(time.time())
    claims = {"iss": sa["client_email"], "scope": "https://www.googleapis.com/auth/firebase.messaging",
              "aud": "https://oauth2.googleapis.com/token", "iat": now - 10, "exp": now + 600}
    fd, keyfile = tempfile.mkstemp(prefix="famruf-sa-", suffix=".pem")
    try:
        with os.fdopen(fd, "w") as kf:
            kf.write(sa["private_key"])
        sign = lambda m: subprocess.run(["openssl", "dgst", "-sha256", "-sign", keyfile],  # noqa: E731
                                        input=m, capture_output=True, check=True).stdout
        assertion = jwt({"alg": "RS256", "typ": "JWT"}, claims, sign)
    finally:
        os.remove(keyfile)
    code, body = post("https://oauth2.googleapis.com/token",
                      urllib.parse.urlencode({"grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
                                              "assertion": assertion}).encode(),
                      {"Content-Type": "application/x-www-form-urlencoded"})
    if code != 200:
        sys.exit(f"Google OAuth failed: HTTP {code}")
    return json.loads(body)["access_token"]


def send(sa: dict, topic: str, data: dict, ttl: str = "30s") -> None:
    msg = {"message": {"topic": topic, "data": data, "android": {"priority": "HIGH", "ttl": ttl}}}
    code, body = post(f"https://fcm.googleapis.com/v1/projects/{sa['project_id']}/messages:send",
                      json.dumps(msg).encode(),
                      {"Authorization": "Bearer " + fcm_access_token(sa), "Content-Type": "application/json"})
    if code != 200:
        err = json.loads(body).get("error", {}).get("message", body[:200])
        sys.exit(f"FCM send failed: HTTP {code}: {err}")
    print(f"Wake-up sent to topic {topic} ({data['type']}).")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--code", default="test", help="pairing code set on the callee (default: test)")
    ap.add_argument("--room", help="room name (default: a new one)")
    ap.add_argument("--link-only", action="store_true", help="print the link and exit")
    ap.add_argument("--no-wait", action="store_true", help="send the wake-up without waiting for Enter")
    ap.add_argument("--ping", action="store_true", help="send a self-test ping instead of a call")
    ap.add_argument("--alarm", type=int, metavar="SECONDS",
                    help="simulate a fallen phone: alarm to all callers, report who joins")
    ap.add_argument("--name", default="", help="with --alarm: name spoken on the phones (default: none, „Jemand“)")
    ap.add_argument("--watch", type=int, metavar="SECONDS",
                    help="unattended: no link; wait up to SECONDS for the phone to join, then close the room")
    a = ap.parse_args()

    topic = "step0-" + re.sub(r"[^a-zA-Z0-9_.~-]", "_", a.code)
    with open(os.path.join(SECRETS, "firebase", "service-account.json"), encoding="utf-8") as f:
        sa = json.load(f)

    if a.ping:
        send(sa, topic, {"type": "ping", "sent": str(int(time.time() * 1000))})
        return

    lk = load_livekit()
    room = a.room or "step0-" + uuid.uuid4().hex[:8]
    if a.alarm:
        room = "alarm-" + uuid.uuid4().hex[:8]
        print(f"Room: {room}")
        sent = time.time()
        send(sa, topic + "-b", {"type": "alarm", "reason": "simulated", "room": room,
                                "caller": "Test (Sitzung)", "name": a.name,
                                "sent": str(int(sent * 1000))})
        sys.exit(watch_group(lk, room, sent, a.alarm))
    if a.watch:
        print(f"Room: {room}")
        sent = time.time()
        send(sa, topic, {"type": "call", "room": room, "caller": "watch",
                         "sent": str(int(sent * 1000))})
        sys.exit(watch(lk, room, sent, a.watch))
    link = "https://meet.livekit.io/custom?" + urllib.parse.urlencode(
        {"liveKitUrl": lk["LIVEKIT_URL"], "token": livekit_token(lk, "caller-desktop", room)})
    print(f"Room: {room}")
    print(f"Open in a browser (allow the microphone), then join:\n\n{link}\n")
    if a.link_only:
        return
    if not a.no_wait and not a.room:
        input("Press Enter once you have joined in the browser … ")
    send(sa, topic, {"type": "call", "room": room, "caller": "desktop",
                     "sent": str(int(time.time() * 1000))})


if __name__ == "__main__":
    main()
