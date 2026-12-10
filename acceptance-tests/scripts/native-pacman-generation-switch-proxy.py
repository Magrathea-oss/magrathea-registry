#!/usr/bin/env python3
"""Forward Pacman reads and publish a second release after forwarding the first database."""

from __future__ import annotations

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import threading
import urllib.error
import urllib.request


class GenerationSwitchProxy:
    def __init__(self, upstream: str, publication_url: str, package: Path, result_file: Path):
        self.upstream = upstream.rstrip("/")
        self.publication_url = publication_url
        self.package = package
        self.result_file = result_file
        self.switched = False
        self.request_lock = threading.Lock()

    def handler(self):
        owner = self

        class RequestHandler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.0"

            def do_GET(self):
                self.forward()

            def do_HEAD(self):
                self.forward()

            def forward(self):
                with owner.request_lock:
                    self.forward_serialized()

            def forward_serialized(self):
                headers = {
                    name: self.headers[name]
                    for name in ("Range", "If-Range", "If-None-Match", "If-Modified-Since")
                    if name in self.headers
                }
                request = urllib.request.Request(
                    owner.upstream + self.path, headers=headers, method=self.command
                )
                try:
                    response = urllib.request.urlopen(request, timeout=60)
                except urllib.error.HTTPError as error:
                    response = error
                upstream_status = response.status
                should_switch = (self.command == "GET"
                    and self.path.split("?", 1)[0].endswith("/pacman-releases.db"))
                with response:
                    body = response.read() if self.command != "HEAD" else b""
                    self.send_response(response.status)
                    for name in (
                        "Content-Type",
                        "Content-Length",
                        "Content-Range",
                        "Accept-Ranges",
                        "ETag",
                        "Last-Modified",
                    ):
                        value = response.headers.get(name)
                        if value is not None:
                            self.send_header(name, value)
                    self.end_headers()
                    if body:
                        self.wfile.write(body)
                        self.wfile.flush()

                print(f"PACMAN_PROXY_FORWARDED method={self.command} path={self.path} "
                    f"status={upstream_status} switch={should_switch} already_switched={owner.switched}",
                    flush=True)
                if should_switch and upstream_status == 200 and not owner.switched:
                    owner.publish_next_release()

            def log_message(self, format, *args):
                print("PACMAN_PROXY " + (format % args), flush=True)

        return RequestHandler

    def publish_next_release(self):
        self.switched = True
        body = self.package.read_bytes()
        request = urllib.request.Request(
            self.publication_url,
            data=body,
            headers={"Content-Type": "application/octet-stream"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(request, timeout=180) as response:
                result = f"{response.status}\n{response.read().decode('utf-8', errors='replace')}"
        except urllib.error.HTTPError as error:
            result = f"{error.code}\n{error.read().decode('utf-8', errors='replace')}"
        self.result_file.write_text(result, encoding="utf-8")
        print(f"PACMAN_PROXY_PUBLISHED_AFTER_DATABASE={result.splitlines()[0]}", flush=True)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--upstream", required=True)
    parser.add_argument("--publication-url", required=True)
    parser.add_argument("--package", type=Path, required=True)
    parser.add_argument("--result-file", type=Path, required=True)
    args = parser.parse_args()

    proxy = GenerationSwitchProxy(
        args.upstream, args.publication_url, args.package, args.result_file
    )
    server = ThreadingHTTPServer(("127.0.0.1", args.port), proxy.handler())
    server.serve_forever()


if __name__ == "__main__":
    main()
