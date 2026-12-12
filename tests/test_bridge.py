import json
import os
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"))
from mlb_android import bridge


class ProgressProbe:
    def __init__(self, cancel_after=None):
        self.current = 0
        self.total = 0
        self.cancel_after = cancel_after

    def onProgress(self, current, total):
        self.current = int(current)
        self.total = int(total)

    def isCancelled(self):
        return self.cancel_after is not None and self.current >= self.cancel_after


class RangeHandler(BaseHTTPRequestHandler):
    body = (b"mlb-resumable-download-" * 40000)
    seen_ranges = []

    def do_GET(self):
        range_header = self.headers.get("Range")
        if range_header:
            self.__class__.seen_ranges.append(range_header)
            start = int(range_header.split("=")[1].split("-")[0])
            if start >= len(self.body):
                self.send_response(416)
                self.send_header("Content-Range", "bytes */%d" % len(self.body))
                self.send_header("ETag", '"mlb-test-v1"')
                self.end_headers()
                return
            payload = self.body[start:]
            self.send_response(206)
            self.send_header("Content-Range", "bytes %d-%d/%d" % (start, len(self.body) - 1, len(self.body)))
        else:
            payload = self.body
            self.send_response(200)
        self.send_header("Content-Length", str(len(payload)))
        self.send_header("ETag", '"mlb-test-v1"')
        self.end_headers()
        try:
            self.wfile.write(payload)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, *_args):
        pass


class BridgeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        RangeHandler.seen_ranges = []
        cls.server = HTTPServer(("127.0.0.1", 0), RangeHandler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.url = "http://127.0.0.1:%d/asset.bin" % cls.server.server_port

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=2)

    def test_parse_public_telegram_message_link(self):
        self.assertEqual(
            bridge._parse_telegram_message_link("https://t.me/pulmo_channel/42"),
            ("pulmo_channel", 42),
        )

    def test_parse_private_telegram_message_link(self):
        self.assertEqual(
            bridge._parse_telegram_message_link("https://t.me/c/123456/789"),
            (-100123456, 789),
        )

    def test_parse_telegram_preview_link(self):
        self.assertEqual(
            bridge._parse_telegram_message_link("https://t.me/s/pulmo_channel/42"),
            ("pulmo_channel", 42),
        )

    def test_safe_filename_removes_path_components(self):
        cleaned = bridge._safe_filename("../../folder\\bad:name.mp4")
        self.assertNotIn("..", cleaned)
        self.assertNotIn("/", cleaned)
        self.assertNotIn("\\", cleaned)

    def test_complete_partial_download_recovers_from_http_416(self):
        with tempfile.TemporaryDirectory() as destination:
            target = os.path.join(destination, "asset.bin")
            partial = target + ".part"
            metadata = partial + ".json"
            with open(partial, "wb") as partial_file:
                partial_file.write(RangeHandler.body)
            with open(metadata, "w", encoding="utf-8") as metadata_file:
                json.dump({
                    "url": self.url,
                    "etag": '"mlb-test-v1"',
                    "last_modified": None,
                }, metadata_file)

            result = json.loads(bridge.download_direct_url(self.url, destination))
            self.assertTrue(result["ok"], result.get("error"))
            self.assertEqual(result["bytes"], len(RangeHandler.body))
            self.assertEqual(result["resumed_from"], len(RangeHandler.body))
            with open(target, "rb") as downloaded:
                self.assertEqual(downloaded.read(), RangeHandler.body)
            self.assertFalse(os.path.exists(partial))
            self.assertFalse(os.path.exists(metadata))

    def test_cancelled_direct_download_resumes_using_range(self):
        RangeHandler.seen_ranges = []
        with tempfile.TemporaryDirectory() as destination:
            probe = ProgressProbe(cancel_after=300 * 1024)
            first = json.loads(bridge.download_direct_url(self.url, destination, probe))
            self.assertFalse(first["ok"])

            target = os.path.join(destination, "asset.bin")
            partial = target + ".part"
            metadata = partial + ".json"
            self.assertTrue(os.path.isfile(partial))
            partial_size = os.path.getsize(partial)
            self.assertGreater(partial_size, 0)
            self.assertLess(partial_size, len(RangeHandler.body))
            self.assertTrue(os.path.isfile(metadata))

            second = json.loads(bridge.download_direct_url(self.url, destination))
            self.assertTrue(second["ok"], second.get("error"))
            self.assertEqual(second["resumed_from"], partial_size)
            self.assertEqual(second["bytes"], len(RangeHandler.body))
            with open(target, "rb") as result_file:
                self.assertEqual(result_file.read(), RangeHandler.body)
            self.assertFalse(os.path.exists(partial))
            self.assertFalse(os.path.exists(metadata))
            self.assertIn("bytes=%d-" % partial_size, RangeHandler.seen_ranges)


if __name__ == "__main__":
    unittest.main()
