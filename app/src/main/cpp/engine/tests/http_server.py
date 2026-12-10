"""Controlled origin for the native integration test."""

from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import re
import subprocess
import sys
import tempfile
from threading import Lock, Thread
import time

SMALL, LARGE = 62391, 1536001
PAYLOAD = bytes((i * 13 + 19) % 251 for i in range(LARGE))
CHANGED = bytes((i + 7) % 251 for i in PAYLOAD)
COUNTS = Counter()
RETRY_TIMES = []
LOCK = Lock()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        try:
            self.serve()
        except (BrokenPipeError, ConnectionResetError):
            pass

    def serve(self):
        path = self.path
        range_header = self.headers.get("Range")
        if_range = self.headers.get("If-Range")
        with LOCK:
            COUNTS[(path, range_header)] += 1
            count = COUNTS[(path, range_header)]
        if path == "/redirect":
            if self.headers.get("X-Octet-Test") != "test-token":
                self.send_error(403)
                return
            self.send_response(302)
            self.send_header("Location", "/redirected")
            self.end_headers()
            self.wfile.write(b"redirect")
            return
        if path == "/redirected" and self.headers.get("X-Octet-Test") is not None:
            self.send_error(403)
            return
        if path == "/missing" or (path == "/manual" and count == 1):
            self.send_error(404)
            return
        if path == "/retry" and range_header == "bytes=0-384000":
            RETRY_TIMES.append(time.monotonic())
            if count == 1:
                self.send_response(503)
                self.send_header("Retry-After", "1")
                self.end_headers()
                return
        size = LARGE if path in ("/range", "/redirected", "/invalid", "/retry", "/resume", "/changed", "/slow") else SMALL
        if path == "/empty":
            size = 0
        changed = path == "/changed" and (range_header is None or (
            range_header != "bytes=0-0" and range_header not in {
                "bytes=0-384000", "bytes=384001-768000", "bytes=768001-1152000", "bytes=1152001-1536000"
            }
        ))
        tag = '"v2"' if changed else '"v1"'
        source = CHANGED if changed else PAYLOAD
        use_range = range_header and path not in ("/ignored", "/single", "/unknown", "/chunked")
        begin, end = 0, size - 1
        if use_range:
            if if_range and if_range != tag:
                use_range = False
            elif size == 0:
                self.send_response(416)
                self.send_header("Content-Range", "bytes */0")
                self.end_headers()
                return
            else:
                begin, end = map(int, re.fullmatch(r"bytes=(\d+)-(\d+)", range_header).groups())
        self.send_response(206 if use_range else 200)
        self.send_header("ETag", tag)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Disposition", "attachment; filename=fixture.bin")
        if use_range:
            claimed_end = end + 1 if path == "/invalid" and end else end
            self.send_header("Content-Range", f"bytes {begin}-{claimed_end}/{size}")
        if path == "/chunked":
            self.send_header("Transfer-Encoding", "chunked")
        elif path != "/unknown":
            self.send_header("Content-Length", str(end - begin + 1))
        self.end_headers()
        if path == "/chunked":
            for offset in range(0, size, 2048):
                chunk = source[offset:min(size, offset + 2048)]
                self.wfile.write(f"{len(chunk):x}\r\n".encode() + chunk + b"\r\n")
            self.wfile.write(b"0\r\n\r\n")
            return
        if path == "/interrupt" and range_header is None and count == 1:
            self.wfile.write(source[:2048])
            return
        if path in ("/resume", "/changed", "/slow") and range_header != "bytes=0-0":
            for offset in range(begin, end + 1, 8192):
                self.wfile.write(source[offset:min(offset + 8192, end + 1)])
                time.sleep(0.012)
        else:
            self.wfile.write(source[begin:end + 1])


if __name__ == "__main__":
    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server, tempfile.TemporaryDirectory() as output:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            origin = f"http://127.0.0.1:{server.server_port}"
            subprocess.run([sys.argv[1], origin, output], check=True)
            assert COUNTS["/retry", "bytes=0-384000"] == 2, COUNTS
            assert RETRY_TIMES[1] - RETRY_TIMES[0] >= 1, RETRY_TIMES
            assert COUNTS["/retry", "bytes=384001-768000"] == 1, COUNTS
            assert COUNTS["/interrupt", "bytes=2048-62390"] == 1, COUNTS
            assert COUNTS["/resume", None] == 0, COUNTS
            assert COUNTS["/changed", None] == 1, COUNTS
            assert COUNTS["/invalid", None] == 1, COUNTS
        finally:
            server.shutdown()
            thread.join()
