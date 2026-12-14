# /// script
# requires-python = ">=3.9"
# dependencies = []
# ///
"""Throwaway local receiver for the Live Updater ingest contract v2.

Logs every batch, dedupes on eventId, validates the envelope and each event, and can be told to
return any status code on demand so you can exercise retries, pauses and splits.

Run:
    uv run tools/test_receiver.py --port 8080 --token dev-token

Then set the plugin's endpoint to http://127.0.0.1:8080 and its token to dev-token.

Force the next N responses to POST /v1/events:
    curl -X POST 'http://127.0.0.1:8080/_control/next?code=503&times=3'
    curl -X POST 'http://127.0.0.1:8080/_control/next?code=429&retry_after=20'
    curl -X POST 'http://127.0.0.1:8080/_control/reset'
"""

import argparse
import gzip
import json
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

MAX_BODY = 256 * 1024
MAX_EVENTS = 500
SUPPORTED_SCHEMA = {2}
KNOWN_TYPES = {
    "STATS_SNAPSHOT", "XP", "LEVEL", "LOOT", "KILL_COUNT",
    "COLLECTION_LOG", "PET", "QUEST", "DEATH",
    "COMBAT_ACHIEVEMENT", "ACHIEVEMENT_DIARY", "SLAYER_TASK", "CLUE",
}
REQUIRED_DATA = {
    "XP": ["skill", "gained", "xp", "level"],
    "LEVEL": ["skill", "level"],
    "LOOT": ["source", "items"],
    "KILL_COUNT": ["name", "count"],
    "COLLECTION_LOG": ["itemName"],
    "QUEST": ["name"],
    "STATS_SNAPSHOT": ["skills"],
    "COMBAT_ACHIEVEMENT": ["tier", "task", "points"],
    "ACHIEVEMENT_DIARY": ["area", "difficulty"],
    "SLAYER_TASK": ["monster", "killed"],
    "CLUE": ["tier", "count"],
}

lock = threading.Lock()
seen_event_ids = set()
forced = []  # list of (code, retry_after)


def error_body(code, message):
    return {"error": {"code": code, "message": message}}


def validate_event(event):
    if not isinstance(event, dict):
        return "invalid_field", "event", "must be an object"
    for field in ("eventId", "type", "occurredAt", "data"):
        if field not in event:
            return "missing_field", field, "required"
    if event["type"] not in KNOWN_TYPES:
        return "unknown_type", "type", f"unknown type {event['type']}"
    if not isinstance(event["data"], dict):
        return "invalid_field", "data", "must be an object"
    for field in REQUIRED_DATA.get(event["type"], []):
        if field not in event["data"]:
            return "missing_field", f"data.{field}", "required"
    if event["type"] == "XP" and not event["data"]["gained"] > 0:
        return "invalid_field", "data.gained", "must be > 0"
    return None


class Handler(BaseHTTPRequestHandler):
    token = None

    def send_json(self, status, body, headers=None):
        raw = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(raw)

    def authorized(self):
        if self.token is None:
            return True
        return self.headers.get("Authorization") == f"Bearer {self.token}"

    def do_GET(self):
        if urlparse(self.path).path.rstrip("/").endswith("/v1/ping"):
            if not self.authorized():
                return self.send_json(401, error_body("invalid_token", "Token missing or invalid"))
            return self.send_json(200, {"ok": True, "label": "local test receiver"})
        self.send_json(404, error_body("not_found", self.path))

    def do_POST(self):
        url = urlparse(self.path)
        if url.path == "/_control/next":
            query = parse_qs(url.query)
            code = int(query.get("code", ["503"])[0])
            times = int(query.get("times", ["1"])[0])
            retry_after = query.get("retry_after", ["10"])[0]
            with lock:
                forced.extend([(code, retry_after)] * times)
            return self.send_json(200, {"queued": len(forced)})
        if url.path == "/_control/reset":
            with lock:
                forced.clear()
                seen_event_ids.clear()
            return self.send_json(200, {"ok": True})
        if not url.path.rstrip("/").endswith("/v1/events"):
            return self.send_json(404, error_body("not_found", self.path))

        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length)

        with lock:
            next_forced = forced.pop(0) if forced else None
        if next_forced:
            code, retry_after = next_forced
            headers = {"Retry-After": retry_after} if code == 429 else None
            print(f"-> forced {code} for batch {self.headers.get('Idempotency-Key')}")
            return self.send_json(code, error_body("forced", f"forced {code}"), headers)

        if not self.authorized():
            return self.send_json(401, error_body("invalid_token", "Token missing or invalid"))

        encoding = self.headers.get("Content-Encoding")
        if encoding not in (None, "gzip"):
            return self.send_json(415, error_body("unsupported_encoding", encoding))
        if encoding == "gzip":
            try:
                raw = gzip.decompress(raw)
            except OSError:
                return self.send_json(400, error_body("bad_gzip", "could not decompress"))
        if len(raw) > MAX_BODY:
            return self.send_json(413, error_body("too_large", f"{len(raw)} bytes"))
        try:
            batch = json.loads(raw)
        except ValueError:
            return self.send_json(400, error_body("bad_json", "body is not JSON"))

        if batch.get("schemaVersion") not in SUPPORTED_SCHEMA:
            return self.send_json(422, error_body("unsupported_schema", str(batch.get("schemaVersion"))))
        for field in ("batchId", "sentAt", "client", "account", "events"):
            if field not in batch:
                return self.send_json(400, error_body("missing_field", field))
        events = batch["events"]
        if not isinstance(events, list) or not 1 <= len(events) <= MAX_EVENTS:
            return self.send_json(400, error_body("bad_events", "1 to 500 events required"))

        accepted, duplicates, rejected = 0, 0, []
        with lock:
            for event in events:
                problem = validate_event(event)
                if problem:
                    code, field, message = problem
                    rejected.append({"eventId": (event or {}).get("eventId"), "code": code,
                                     "field": field, "message": message})
                elif event["eventId"] in seen_event_ids:
                    duplicates += 1
                else:
                    seen_event_ids.add(event["eventId"])
                    accepted += 1

        account = batch["account"]
        print(f"batch {batch['batchId']} account={account.get('rsn')} ({account.get('accountId')}) "
              f"events={len(events)} accepted={accepted} duplicates={duplicates} rejected={len(rejected)} "
              f"gzip={encoding == 'gzip'}")
        for event in events:
            print(f"  {event.get('type'):<15} {json.dumps(event.get('data'))}")
        self.send_json(202, {"batchId": batch["batchId"], "accepted": accepted,
                             "duplicates": duplicates, "rejected": rejected})

    def log_message(self, fmt, *args):
        pass


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--token", default=None, help="require this Bearer token (default: accept any)")
    args = parser.parse_args()
    sys.stdout.reconfigure(line_buffering=True)
    Handler.token = args.token
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    print(f"Listening on http://127.0.0.1:{args.port}")
    server.serve_forever()


if __name__ == "__main__":
    main()
