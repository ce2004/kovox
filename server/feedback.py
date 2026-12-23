"""Kovox feedback: receives messages from the app, and shows them on a private page.

Two listeners, set by the environment:
  RECEIVE=127.0.0.1:port   POST only; put it behind an HTTPS web server that sets X-Real-IP
  READ=address:port        the messages; give it an address only the owner can reach
  STATE_DIRECTORY          where messages are kept, one JSON file each (systemd sets this)

Messages are deleted after KEEP_DAYS. Senders' addresses are only held in memory, for limits.
"""
import html
import json
import os
import secrets
import socket
import threading
import time
from collections import defaultdict, deque
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

STORE = Path(os.environ["STATE_DIRECTORY"])
TYPES = {"feedback": "Feedback", "bug": "Bug report", "other": "Other"}
MAX_BODY = 32 * 1024
MAX_MESSAGE, MAX_REPLY, MAX_DETAILS = 5000, 200, 300
PER_SENDER_HOUR, PER_DAY, KEEP_DAYS = 10, 300, 90

lock = threading.Lock()
by_sender = defaultdict(deque)
today = deque()


def allowed(sender):
    now = time.time()
    with lock:
        for key in [k for k, q in by_sender.items() if not q or q[-1] < now - 3600]:
            del by_sender[key]
        while today and today[0] < now - 86400:
            today.popleft()
        mine = by_sender[sender]
        while mine and mine[0] < now - 3600:
            mine.popleft()
        if len(mine) >= PER_SENDER_HOUR or len(today) >= PER_DAY:
            return False
        mine.append(now)
        today.append(now)
        return True


def clean(value, limit):
    if not isinstance(value, str):
        return ""
    return "".join(c for c in value if c == "\n" or c.isprintable()).strip()[:limit]


def save(data):
    now = datetime.now(timezone.utc)
    name = f"{now:%Y%m%dT%H%M%S}-{secrets.token_hex(4)}"
    part = STORE / (name + ".part")
    part.write_text(json.dumps({"at": now.isoformat(timespec="seconds"), **data}, ensure_ascii=False), "utf-8")
    part.rename(STORE / (name + ".json"))


def delete_old():
    while True:
        for f in STORE.glob("*.json"):
            if f.stat().st_mtime < time.time() - KEEP_DAYS * 86400:
                f.unlink(missing_ok=True)
        time.sleep(3600)


class Base(BaseHTTPRequestHandler):
    timeout = 20
    server_version, sys_version = "Kovox", ""

    def answer(self, status, body, kind="application/json"):
        raw = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", kind + "; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'")
        self.end_headers()
        self.wfile.write(raw)

    def log_message(self, *args):
        pass


class Receive(Base):
    def do_POST(self):
        try:
            size = int(self.headers.get("Content-Length", ""))
        except ValueError:
            size = 0
        if not 0 < size <= MAX_BODY:
            return self.answer(413, '{"ok":false}')
        try:
            data = json.loads(self.rfile.read(size))
            kind = data["type"]
            message = clean(data["message"], MAX_MESSAGE)
        except (ValueError, KeyError, TypeError, RecursionError):
            return self.answer(400, '{"ok":false}')
        if not isinstance(kind, str) or kind not in TYPES or not message:
            return self.answer(400, '{"ok":false}')
        if not allowed(self.headers.get("X-Real-IP", "")):
            return self.answer(429, '{"ok":false}')
        save({"type": kind, "message": message, "reply": clean(data.get("reply"), MAX_REPLY),
              "details": clean(data.get("details"), MAX_DETAILS)})
        self.answer(200, '{"ok":true}')


class Read(Base):
    def do_GET(self):
        if self.path != "/":
            return self.answer(404, "Not found", "text/plain")
        items = []
        for f in sorted(STORE.glob("*.json"), reverse=True):
            try:
                m = json.loads(f.read_text("utf-8"))
            except (OSError, ValueError):
                continue
            when = datetime.fromisoformat(m["at"]).astimezone()
            text = "".join(f"<p>{html.escape(p)}</p>" for p in m["message"].split("\n") if p.strip())
            extra = "".join(f"<p>{label}: {html.escape(m[key])}</p>"
                            for key, label in (("reply", "Reply to"), ("details", "Phone")) if m.get(key))
            items.append(f"<h2>{TYPES.get(m['type'], 'Other')}, {when:%B} {when.day}, "
                         f"{when:%I:%M %p}</h2>{text}{extra}")
        count = f"{len(items)} message" + ("" if len(items) == 1 else "s")
        self.answer(200, "<!DOCTYPE html><html lang=en><meta charset=utf-8>"
                    "<meta name=viewport content='width=device-width'><title>Kovox feedback</title>"
                    "<style>body{font:1.1em sans-serif;max-width:45em;margin:1em auto;padding:0 1em}</style>"
                    f"<h1>Kovox feedback</h1><p>{count}, newest first. Kept for {KEEP_DAYS} days.</p>"
                    + "".join(items), "text/html")


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def server_bind(self):
        # the private network may come up after this does at boot
        self.socket.setsockopt(socket.IPPROTO_IP, 15, 1)  # IP_FREEBIND
        super().server_bind()


def serve(variable, handler):
    host, port = os.environ[variable].rsplit(":", 1)
    return Server((host, int(port)), handler)


if __name__ == "__main__":
    receive, read = serve("RECEIVE", Receive), serve("READ", Read)
    threading.Thread(target=delete_old, daemon=True).start()
    threading.Thread(target=read.serve_forever, daemon=True).start()
    receive.serve_forever()
