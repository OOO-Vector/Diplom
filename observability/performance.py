"""Run a bounded read workload against the disposable loopback Compose project."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import json
from math import ceil
import secrets
from statistics import median
from threading import Barrier
from time import perf_counter
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

ORIGIN = "https://localhost:3000"
USERS = 5
ROUNDS = 30


def request(base, path, headers=None, data=None):
    raw = None if data is None else json.dumps(data).encode()
    headers = dict(headers or {})
    if raw is not None:
        headers["Content-Type"] = "application/json"
    with urlopen(Request(base + path, data=raw, headers=headers), timeout=10) as response:
        return json.load(response), response.headers


def auth(base, operation, data):
    csrf, response_headers = request(base, "/api/v1/auth/csrf", {"Origin": ORIGIN})
    cookie = next(c.split(";", 1)[0] for c in response_headers.get_all("Set-Cookie")
                  if c.startswith("csrf_token="))
    return request(base, "/api/v1/auth/" + operation,
                   {"Origin": ORIGIN, "Cookie": cookie, csrf["headerName"]: csrf["token"]}, data)[0]


def scenario(base):
    login = {"email": f"load-{secrets.token_hex(8)}@example.test", "password": secrets.token_hex(24)}
    auth(base, "register", {**login, "displayName": "Performance Runner"})
    token = auth(base, "login", login)["accessToken"]
    headers = {"Authorization": f"Bearer {token}"}
    project, _ = request(base, "/api/v1/projects", headers, {"name": "Performance Smoke"})
    return headers, project["id"]


def measure(base):
    users = [scenario(base) for _ in range(USERS)]
    now = datetime.now(timezone.utc)
    dates = urlencode({
        "from": (now - timedelta(days=1)).isoformat().replace("+00:00", "Z"),
        "to": now.isoformat().replace("+00:00", "Z"),
    })
    started = []
    barrier = Barrier(USERS, action=lambda: started.append(perf_counter()), timeout=20)

    def worker(user):
        headers, project_id = user
        paths = {
            "me": "/api/v1/users/me",
            "projects": "/api/v1/projects",
            "analytics": f"/api/v1/projects/{project_id}/analytics?{dates}",
        }
        barrier.wait()
        samples = []
        for _ in range(ROUNDS):
            for name, path in paths.items():
                start = perf_counter()
                succeeded = True
                try:
                    request(base, path, headers)
                except (URLError, TimeoutError, ValueError):
                    succeeded = False
                samples.append((name, (perf_counter() - start) * 1000, succeeded))
        return samples

    with ThreadPoolExecutor(max_workers=USERS) as pool:
        samples = [row for result in pool.map(worker, users) for row in result]
    elapsed = perf_counter() - started[0]
    failures = sum(not ok for _, _, ok in samples)
    results = {}
    for route in ("me", "projects", "analytics"):
        values = sorted(ms for name, ms, ok in samples if name == route and ok)
        if values:
            results[route] = {
                "count": len(values),
                "p50Ms": round(median(values), 2),
                "p95Ms": round(values[ceil(0.95 * len(values)) - 1], 2),
                "maxMs": round(values[-1], 2),
            }
    print(json.dumps({
        "concurrentUsers": USERS,
        "requests": len(samples),
        "failures": failures,
        "errorRate": failures / len(samples),
        "elapsedSeconds": round(elapsed, 2),
        "requestsPerSecond": round(len(samples) / elapsed, 2),
        "routes": results,
    }), flush=True)
    return int(bool(failures))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    options = parser.parse_args()
    raise SystemExit(measure(f"http://127.0.0.1:{options.port}"))
