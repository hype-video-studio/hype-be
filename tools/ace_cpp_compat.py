#!/usr/bin/env python3
"""Expose the Hype ACE-Step endpoints for a local acestep.cpp 1.5 server."""

import argparse
from email import policy
from email.parser import BytesParser
import hmac
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import subprocess
from threading import Lock
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid


TICKET_PREFIX = "e8de19b64acc4e93"
PLAN_PREFIX = "e8de19b64acc4e94"
MAX_RESULT_BYTES = 32_000_000


def music_request(caption, lyrics, language, seed=None):
    payload = {
        "caption": caption, "lyrics": lyrics, "vocal_language": language,
        "duration": 30, "inference_steps": 8, "output_format": "mp3",
    }
    if seed is not None:
        payload["seed"] = seed
    return payload


def submit_job(base, path, payload):
    request = urllib.request.Request(base + path, json.dumps(payload).encode(),
                                     {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=10) as response:
        identifier = json.load(response)["id"]
    if not isinstance(identifier, str) or not re.fullmatch(r"[a-f0-9]{16}", identifier):
        raise OSError("Invalid ACE-Step job ID")
    return identifier


def submit(base, caption, lyrics, language, seed=None):
    return submit_job(base, "/synth", music_request(caption, lyrics, language, seed))


def job_status(base, identifier):
    try:
        with urllib.request.urlopen(f"{base}/job?id={identifier}", timeout=10) as response:
            return json.load(response)["status"]
    except urllib.error.HTTPError as error:
        if error.code == 404:
            return "failed"
        raise


def download(base, identifier):
    with urllib.request.urlopen(f"{base}/job?id={identifier}&result=1", timeout=25) as response:
        headers = f"Content-Type: {response.headers['Content-Type']}\r\nMIME-Version: 1.0\r\n\r\n"
        body = response.read(MAX_RESULT_BYTES + 1)
    if len(body) > MAX_RESULT_BYTES:
        raise OSError("ACE-Step response exceeds the size limit")
    message = BytesParser(policy=policy.default).parsebytes(headers.encode("ascii") + body)
    for part in message.iter_parts():
        if part.get_content_type() in {"audio/mpeg", "audio/mp3"}:
            content = part.get_payload(decode=True)
            if content:
                return content
    raise OSError("ACE-Step response did not include MP3 audio")


def wait_download(base, identifier, timeout=900):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        state = job_status(base, identifier)
        if state == "done":
            return download(base, identifier)
        if state in {"failed", "cancelled"}:
            raise OSError(f"ACE-Step job {state}")
        time.sleep(2)
    raise TimeoutError("ACE-Step generation is still pending")


class VocalPlans:
    def __init__(self, upstream, directory):
        self.upstream = upstream
        self.directory = directory
        self.directory.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.lock = Lock()

    def start(self, payload):
        payload.update(lm_mode="generate", use_cot_caption=False)
        identifier = submit_job(self.upstream, "/lm", payload)
        self.save(self.directory / f"{identifier}.json", {"phase": "planning"})
        return identifier

    @staticmethod
    def save(path, state):
        temporary = path.with_suffix(".tmp")
        temporary.write_text(json.dumps(state), "utf-8")
        temporary.replace(path)

    def resolve(self, identifier, can_start_synthesis):
        with self.lock:
            path = self.directory / f"{identifier}.json"
            try:
                state = json.loads(path.read_text("utf-8"))
            except FileNotFoundError:
                return "failed", None
            if state["phase"] == "rendering":
                synth = state["id"]
                return job_status(self.upstream, synth), synth
            if state["phase"] != "planning":
                return "failed", None
            status = job_status(self.upstream, identifier)
            if status != "done":
                return status, None
            if not can_start_synthesis():
                return "pending", None
            with urllib.request.urlopen(f"{self.upstream}/job?id={identifier}&result=1", timeout=10) as response:
                planned = json.load(response)
            if not isinstance(planned, list) or not planned or not planned[0].get("audio_codes"):
                self.save(path, {"phase": "failed"})
                return "failed", None
            # If the acknowledgement is lost, do not submit the same synthesis again.
            self.save(path, {"phase": "submitting"})
            synth = submit_job(self.upstream, "/synth", planned)
            self.save(path, {"phase": "rendering", "id": synth})
            return "pending", None


def upstream_ready(upstream):
    try:
        with urllib.request.urlopen(upstream + "/health", timeout=3) as response:
            return response.status == HTTPStatus.OK
    except OSError:
        return False


def free_vram_at_least(required_mib):
    if required_mib == 0:
        return True
    try:
        command = ["nvidia-smi", "-i", "0", "--query-gpu=memory.free", "--format=csv,noheader,nounits"]
        options = {"creationflags": subprocess.CREATE_NO_WINDOW} if os.name == "nt" else {}
        result = subprocess.check_output(command, text=True, timeout=3, **options)
        return int(result.strip()) >= required_mib
    except (OSError, ValueError, subprocess.SubprocessError):
        return False


def handler_for(upstream, key, plans, minimum_vram_mib=0):
    def resolve(raw, start_synthesis=False):
        ticket = uuid.UUID(raw).hex
        prefix, identifier = ticket[:16], ticket[16:]
        if prefix == PLAN_PREFIX:
            return plans.resolve(identifier, lambda: start_synthesis and free_vram_at_least(minimum_vram_mib))
        if prefix == TICKET_PREFIX:
            return job_status(upstream, identifier), identifier
        raise ValueError("Invalid Hype ACE-Step ticket")

    class Handler(BaseHTTPRequestHandler):
        def respond(self, status, body, content_type="application/json"):
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def send_data(self, status, data=None):
            self.respond(status, json.dumps({"code": status, "data": data}).encode())

        def authorized(self):
            authorization = self.headers.get("Authorization", "")
            if not key or hmac.compare_digest(authorization.encode(), ("Bearer " + key).encode()):
                return True
            self.send_data(HTTPStatus.UNAUTHORIZED)
            return False

        def do_POST(self):
            if not self.authorized():
                return
            try:
                size = int(self.headers.get("Content-Length", 0))
                if size < 1 or size > 16_384:
                    raise ValueError
                data = json.loads(self.rfile.read(size))
                if self.path == "/release_task":
                    arguments = [data[field] for field in ("prompt", "lyrics", "vocal_language")]
                    if data["audio_duration"] != 30 or data["audio_format"] != "mp3":
                        raise ValueError
                    if not all(isinstance(value, str) and value.strip() for value in arguments):
                        raise ValueError
                    if not upstream_ready(upstream):
                        self.send_data(HTTPStatus.SERVICE_UNAVAILABLE, {"reason": "ACE_BRIDGE_NOT_READY"})
                        return
                    if not free_vram_at_least(minimum_vram_mib):
                        self.send_data(HTTPStatus.TOO_MANY_REQUESTS)
                        return
                    caption, lyrics, language = arguments
                    if lyrics == "[Instrumental]":
                        prefix, identifier = TICKET_PREFIX, submit(upstream, caption, lyrics, language)
                    else:
                        prompt = caption + " Put the singing in the foreground with quieter instrumental backing."
                        payload = music_request(prompt, lyrics, language)
                        prefix, identifier = PLAN_PREFIX, plans.start(payload)
                    self.send_data(HTTPStatus.OK, {"task_id": str(uuid.UUID(hex=prefix + identifier))})
                elif self.path == "/query_result":
                    result = []
                    for raw in data["task_id_list"]:
                        state, _ = resolve(raw, start_synthesis=True)
                        record = {"status": 0}
                        if state == "done":
                            record = {"status": 1, "result": json.dumps([{"file": f"/v1/audio?id={raw}"}])}
                        elif state in {"cancelled", "failed"}:
                            record = {"status": 2}
                        result.append(record)
                    self.send_data(HTTPStatus.OK, result)
                else:
                    self.send_data(HTTPStatus.NOT_FOUND)
            except (KeyError, AttributeError, TypeError, ValueError):
                self.send_data(HTTPStatus.BAD_REQUEST)
            except OSError:
                self.send_data(HTTPStatus.BAD_GATEWAY)

        def do_GET(self):
            if not self.authorized():
                return
            url = urllib.parse.urlsplit(self.path)
            if url.path == "/health":
                if not upstream_ready(upstream):
                    self.send_data(HTTPStatus.SERVICE_UNAVAILABLE)
                elif not free_vram_at_least(minimum_vram_mib):
                    self.send_data(HTTPStatus.TOO_MANY_REQUESTS)
                else:
                    self.send_data(HTTPStatus.OK)
                return
            if url.path != "/v1/audio":
                self.send_data(HTTPStatus.NOT_FOUND)
                return
            try:
                state, identifier = resolve(urllib.parse.parse_qs(url.query)["id"][0])
                if state != "done":
                    self.send_data(HTTPStatus.NOT_FOUND)
                    return
                self.respond(HTTPStatus.OK, download(upstream, identifier), "audio/mpeg")
            except (KeyError, ValueError):
                self.send_data(HTTPStatus.NOT_FOUND)
            except urllib.error.HTTPError as error:
                self.send_data(HTTPStatus.NOT_FOUND if error.code == 404 else HTTPStatus.BAD_GATEWAY)
            except OSError:
                self.send_data(HTTPStatus.BAD_GATEWAY)

    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--upstream", default="http://127.0.0.1:18137")
    parser.add_argument("--port", type=int, default=8001)
    parser.add_argument("--minimum-vram-mib", type=int, default=0)
    parser.add_argument("--state-dir", type=Path, default=Path.home() / ".cache/hype-toolchain/ace-gguf/bridge")
    args = parser.parse_args()
    os.umask(0o077)
    key = os.environ.get("ACESTEP_API_KEY", "")
    if args.minimum_vram_mib < 0:
        parser.error("--minimum-vram-mib must be non-negative")
    plans = VocalPlans(args.upstream, args.state_dir)
    with ThreadingHTTPServer(("127.0.0.1", args.port), handler_for(
        args.upstream, key, plans, args.minimum_vram_mib
    )) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
