#!/usr/bin/env python3
"""
Demo webhook receiver for clocksmith's HTTP JobHandler.

Stdlib only, no deps. Three routes cover every outcome the demo needs:
  POST /ok    -> 200          (a Run reaching SUCCEEDED)
  POST /fail  -> 500          (a Run reaching FAILED, error "HTTP 500 from ...")
  POST /slow  -> 200 after 2s (a visible non-trivial durationMs)

Run: python3 demo/webhook-receiver.py
Stop: Ctrl-C
"""
import time
from http.server import BaseHTTPRequestHandler, HTTPServer

PORT = 9999

ROUTES = {
    "/ok": 200,
    "/fail": 500,
    "/slow": 200,
}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass  # silence the default two-line access log; we print our own single line

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        if length:
            self.rfile.read(length)  # drain the body so the client never sees a broken pipe

        if self.path == "/slow":
            time.sleep(2)

        status = ROUTES.get(self.path, 404)
        self.send_response(status)
        self.end_headers()

        ts = time.strftime("%H:%M:%S")
        print(f"[{ts}] POST {self.path:<8} -> {status}", flush=True)


def main():
    print(f"webhook receiver listening on http://localhost:{PORT}", flush=True)
    print("routes:", flush=True)
    print(f"  POST /ok    -> 200", flush=True)
    print(f"  POST /fail  -> 500", flush=True)
    print(f"  POST /slow  -> 200 (after ~2s)", flush=True)
    print("waiting for requests... (Ctrl-C to stop)\n", flush=True)
    HTTPServer(("localhost", PORT), Handler).serve_forever()


if __name__ == "__main__":
    main()
