#!/usr/bin/env python3
"""Loopback-only StickersFTW_BotServer import fixtures. No Telegram access."""

import argparse
import json
import re
import threading
from base64 import b64decode
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit

# Lossless 512x512 WebPs, each a different 448px square with transparent padding.
# Use the actual Android decoder and conversion path without host codec dependencies.
WEBP = {
    "red": b64decode("UklGRjgAAABXRUJQVlA4TCsAAAAv/8F/EA8wOmM+OvMf8CAThtC/tAB+i+j/BOQC7Cz/8R//8R//aZ77PYABAA=="),
    "green": b64decode("UklGRjgAAABXRUJQVlA4TCsAAAAv/8F/EA8wqgMxXfMf8CAThtC/tAB+i+j/BOQC7Cz/8R//8R//aZ77PYABAA=="),
    "blue": b64decode("UklGRjgAAABXRUJQVlA4TCsAAAAv/8F/EA8wa6Mx9PMf8CAThtC/tAB+i+j/BOQC7Cz/8R//8R//aZ77PYABAA=="),
    "yellow": b64decode("UklGRjgAAABXRUJQVlA4TCsAAAAv/8F/EA8wwPM/FfMf8CAThtC/tAB+i+j/BOQC7Cz/8R//8R//aZ77PYABAA=="),
}
STICKERS = [
    dict(id=key, width=512, height=512, size=len(data), thumb=f"thumb_{key}", emoji=emoji)
    for (key, data), emoji in zip(WEBP.items(), "🟥🟩🟦🟨")
]

# Title, metadata count, number of successful full downloads. Thumbnails always work.
PACKS = {
    "MockPack": ("Mock Pack", 3, 3),
    "BrokenPack": ("Broken Pack", 3, 0),
    "PartialPack": ("Partial Pack", 4, 3),
    "ShortPack": ("Short Pack", 3, 2),
}


class MockServer(ThreadingHTTPServer):
    def __init__(self, port):
        self.packs = PACKS.copy()
        self.lock = threading.Lock()
        # A missing key passes through. None arms one request. An Event holds it
        # until release, while subsequent requests can complete out of order.
        self.holds: dict[str, threading.Event | None] = {}
        super().__init__(("127.0.0.1", port), Handler)

    def control(self, path):
        with self.lock:
            if path == "/_mock/update":
                self.packs["MockPack"] = ("Mock Pack", 4, 4)
            elif path == "/_mock/hold":
                self.holds.setdefault("download", None)
            elif path == "/_mock/hold-preview":
                self.holds.setdefault("preview", None)
            elif path in ("/_mock/release", "/_mock/reset"):
                if path == "/_mock/reset":
                    self.packs = PACKS.copy()
                for event in self.holds.values():
                    if event:
                        event.set()
                self.holds.clear()
            else:
                return False
        return True

    def snapshot(self, name, kind):
        with self.lock:
            pack = self.packs.get(name)
            if not pack or kind not in self.holds or self.holds[kind] is not None:
                return pack, None
            event = self.holds[kind] = threading.Event()
            return pack, event


class Handler(BaseHTTPRequestHandler):
    server: MockServer

    def reply(self, body, status=200, hold=None):
        is_webp = isinstance(body, bytes)
        data = body if is_webp else json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "image/webp" if is_webp else "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            if hold:
                # Keep OkHttp's read timeout independent of emulator speed.
                # Send one byte every three seconds, at most 90 seconds.
                for _ in range(min(30, len(data) - 1)):
                    if hold.wait(3):
                        break
                    self.wfile.write(data[:1])
                    data = data[1:]
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass  # The app may cancel a pending preview when the input changes.
        finally:
            if hold:
                with self.server.lock:
                    for kind, event in list(self.server.holds.items()):
                        if event is hold:
                            del self.server.holds[kind]

    def error(self, status, message, hold=None):
        self.reply({"error_code": status, "description": message}, status, hold)

    def do_POST(self):
        if self.server.control(urlsplit(self.path).path.rstrip("/")):
            self.reply({"ok": True})
        else:
            self.error(404, "Unknown mock control")

    def do_GET(self):
        path = urlsplit(self.path).path.rstrip("/")
        if path == "/_mock/state":
            with self.server.lock:
                state = {
                    "waitingPreview": self.server.holds.get("preview") is not None,
                    "waitingDownload": self.server.holds.get("download") is not None,
                }
            return self.reply(state)
        if path == "/v1/bot":
            return self.reply({"username": "mock_ftw_bot"})
        user = re.fullmatch(r"/v1/user/([0-9]+)/verify", path)
        if user:
            return self.reply({"started": user[1] == "12345"})

        route = re.fullmatch(r"/v1/set/([^/]+)(?:/([^/]+)(/thumbnail)?)?", path)
        if not route:
            return self.error(404, "Unknown route")
        name, sticker, thumbnail = route.groups()
        kind = "thumbnail" if thumbnail else "download" if sticker else "preview"
        pack, hold = self.server.snapshot(name, kind)
        if not pack:
            return self.error(404, "STICKERSET_INVALID")
        title, count, available = pack
        if not sticker:
            return self.reply({"name": name, "title": title, "stickers": STICKERS[:count]}, hold=hold)
        if sticker not in list(WEBP)[:count if thumbnail else available]:
            return self.error(404, "Sticker not found in this set.", hold)
        self.reply(WEBP[sticker], hold=hold)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8080)
    with MockServer(parser.parse_args().port) as server:
        print(f"Mock server listening on http://127.0.0.1:{server.server_port}", flush=True)
        server.serve_forever()
