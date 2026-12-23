#!/usr/bin/env python3
"""Reach a Windows ACE-Step bridge via WSL interop when NAT blocks host access."""

import argparse
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import subprocess
from urllib.parse import urlsplit


def curl_option(name, value):
    quoted = value.replace("\\", "\\\\").replace('"', '\\"').replace("\r", "\\r").replace("\n", "\\n")
    return f'{name} = "{quoted}"\n'


def handler_for(base_url):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if urlsplit(self.path).path not in {"/health", "/v1/audio"}:
                self.send_error(HTTPStatus.NOT_FOUND)
                return
            self.forward()

        def do_POST(self):
            if self.path not in {"/release_task", "/query_result"}:
                self.send_error(HTTPStatus.NOT_FOUND)
                return
            self.forward()

        def forward(self):
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 <= length <= 16_384:
                    raise ValueError
                config = curl_option("url", base_url + self.path)
                authorization = self.headers.get("Authorization")
                if authorization:
                    config += curl_option("header", f"Authorization: {authorization}")
                if self.command == "POST":
                    config += curl_option("header", "Content-Type: application/json")
                    config += curl_option("data-raw", self.rfile.read(length).decode("utf-8"))
            except (ValueError, UnicodeError):
                self.send_error(HTTPStatus.BAD_REQUEST)
                return
            try:
                response = subprocess.run(
                    ["curl.exe", "-q", "--silent", "--noproxy", "*", "--max-time", "25",
                     "--max-filesize", "32000000", "--write-out", "%{stderr}%{http_code}\n%{content_type}",
                     "--config", "-"],
                    input=config.encode("utf-8"), capture_output=True, timeout=27, check=True,
                )
                status, content_type = response.stderr.decode("ascii").split("\n", 1)
                status = HTTPStatus(int(status))
            except (OSError, ValueError, subprocess.SubprocessError):
                self.send_error(HTTPStatus.BAD_GATEWAY)
                return
            self.send_response(status)
            if content_type:
                self.send_header("Content-Type", content_type.strip())
            self.send_header("Content-Length", str(len(response.stdout)))
            self.end_headers()
            self.wfile.write(response.stdout)

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--windows-port", type=int, default=18001)
    parser.add_argument("--port", type=int, default=8001)
    args = parser.parse_args()
    url = f"http://127.0.0.1:{args.windows_port}"
    with ThreadingHTTPServer(("127.0.0.1", args.port), handler_for(url)) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
