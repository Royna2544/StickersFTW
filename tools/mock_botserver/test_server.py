"""Exercise the mock through the same HTTP routes as Android."""

import json
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection

if __package__:
    from .server import MockServer
else:
    from server import MockServer


class MockServerTest(unittest.TestCase):
    def setUp(self):
        self.server = MockServer(0)
        thread = threading.Thread(target=self.server.serve_forever, args=(0.02,))
        thread.start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(thread.join)
        self.addCleanup(self.server.shutdown)

    def request(self, path, status=200, method="GET"):
        conn = HTTPConnection(*self.server.server_address, timeout=4)
        try:
            conn.request(method, path)
            response = conn.getresponse()
            data = response.read()
            self.assertEqual(response.status, status, (path, data))
            if response.getheader("Content-Type") == "image/webp":
                return data
            self.assertEqual(response.getheader("Content-Type"), "application/json")
            body = json.loads(data)
            if status >= 400:
                self.assertEqual(body["error_code"], status)
                self.assertTrue(body["description"])
            return body
        finally:
            conn.close()

    def control(self, action):
        self.assertEqual(self.request("/_mock/" + action, method="POST"), {"ok": True})

    def test_identity_and_errors(self):
        self.assertEqual(self.request("/v1/bot/"), {"username": "mock_ftw_bot"})
        self.assertTrue(self.request("/v1/user/12345/verify")["started"])
        self.assertFalse(self.request("/v1/user/23456/verify")["started"])
        self.request("/v1/set/MissingPack", 404)
        self.request("/v1/set/MockPack/yellow", 404)
        self.request("/v1/set/MockPack/thumb_red", 404)

    def test_import_and_partial_failures(self):
        for name, count, available in (
            ("MockPack", 3, 3), ("BrokenPack", 3, 0), ("PartialPack", 4, 3), ("ShortPack", 3, 2),
        ):
            path = "/v1/set/" + name
            pack = self.request(path + "/?force=false")
            self.assertEqual(pack["name"], name)
            self.assertEqual(len(pack["stickers"]), count)
            for i, sticker in enumerate(pack["stickers"]):
                url = path + "/" + sticker["id"]
                image = self.request(url + "/thumbnail")
                self.assertEqual(image[:4], b"RIFF")
                self.assertEqual(image[8:16], b"WEBPVP8L")
                self.assertEqual(len(image), sticker["size"])
                # VP8L stores width-1 and height-1 in adjacent 14-bit fields.
                dimensions = int.from_bytes(image[21:25], "little")
                self.assertEqual((dimensions & 0x3FFF) + 1, sticker["width"])
                self.assertEqual(((dimensions >> 14) & 0x3FFF) + 1, sticker["height"])
                if i < available:
                    self.assertEqual(self.request(url), image)
                else:
                    self.request(url, 404)

    def wait_for(self, key):
        deadline = time.monotonic() + 2
        while time.monotonic() < deadline:
            if self.request("/_mock/state")[key]:
                return
            time.sleep(0.01)
        self.fail(f"No request reached {key}")

    def test_stale_preview_and_download_holds(self):
        path = "/v1/set/MockPack"
        self.control("hold-preview")
        self.control("hold")
        with ThreadPoolExecutor(max_workers=2) as pool:
            try:
                preview = pool.submit(self.request, path)
                self.wait_for("waitingPreview")
                self.control("update")
                fresh = self.request(path + "?force=true")
                self.assertEqual(len(fresh["stickers"]), 4)
                self.request(path + "/red/thumbnail")
                download = pool.submit(self.request, path + "/red")
                self.wait_for("waitingDownload")
                self.assertFalse(preview.done())
                self.assertFalse(download.done())
            finally:
                self.control("release")
            self.assertEqual(preview.result()["stickers"], fresh["stickers"][:3])
            self.assertEqual(download.result(), self.request(path + "/red"))
        self.control("reset")
        self.assertEqual(self.request(path), preview.result())


if __name__ == "__main__":
    unittest.main()
