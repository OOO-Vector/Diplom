"""Exercise the normal inference contract and record runtime reachability evidence."""

import hashlib
import json
import os
from importlib.metadata import version
from pathlib import Path
import sqlite3
import stat
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

sys.path.insert(0, "/app")
from app import Pair, app  # noqa: E402
from model_identity import MODEL, THRESHOLD  # noqa: E402

URL = "http://127.0.0.1:8000"


def request(path, payload=None, content_type="application/json"):
    raw = json.dumps(payload).encode() if payload is not None else None
    call = Request(URL + path, data=raw, headers={"Content-Type": content_type})
    try:
        response = urlopen(call, timeout=15)
    except HTTPError as error:
        response = error
    with response:
        return response.status, json.load(response)


def file_metadata(path):
    if not path.exists():
        return {"present": False}
    metadata = path.stat()
    return {"present": True, "path": str(path.resolve()), "mode": oct(stat.S_IMODE(metadata.st_mode)),
            "owner": metadata.st_uid, "group": metadata.st_gid}


def process_status():
    status = dict(line.split(":", 1) for line in Path("/proc/1/status").read_text().splitlines())
    result = {key: status[key].strip() for key in ("Uid", "CapEff", "CapPrm", "CapBnd", "NoNewPrivs", "Seccomp")}
    assert os.geteuid() == 10001 and all(uid == "10001" for uid in result["Uid"].split())
    assert all(int(result[key], 16) == 0 for key in ("CapEff", "CapPrm", "CapBnd"))
    assert result["NoNewPrivs"] == "1" and result["Seccomp"] == "2"
    return result


def mounts():
    wanted = {"/", "/app/model", "/cache/huggingface"}
    selected = {}
    for line in Path("/proc/1/mountinfo").read_text().splitlines():
        fields = line.split()
        if fields[4] in wanted:
            selected[fields[4]] = fields[5].split(",")
    assert set(selected) == wanted
    assert all("ro" in flags for flags in selected.values())
    return selected


def installed_dependencies():
    dependencies = {}
    for lock in ("requirements.lock", "requirements-torch.lock"):
        for line in (Path("/app") / lock).read_text().splitlines():
            if line and not line.startswith("#"):
                name, expected = line.split("==", 1)
                actual = version(name)
                assert actual == expected, (name, actual, expected)
                dependencies[name] = actual
    dependencies["torch"] = version("torch")
    assert dependencies["torch"] == "2.14.1+cpu"
    assert sys.version_info[:2] == (3, 13)
    return dict(sorted(dependencies.items()))


process = process_status()
mounted = mounts()
dependencies = installed_dependencies()
deadline = time.monotonic() + 210
while True:
    try:
        health_status, health_body = request("/health")
        ready_status, identity = request("/ready")
        if ready_status == 200:
            break
    except URLError:
        pass
    if time.monotonic() >= deadline:
        raise TimeoutError("Pinned NLI and ONNX runtime did not become ready")
    time.sleep(2)

assert health_status == 200 and health_body == {"status": "live"}
assert identity == MODEL
artifacts = {
    path: hashlib.sha256(Path(path).read_bytes()).hexdigest()
    for path in ("model/model.onnx", "model/model_config.json", "artifact-manifest.json")
}
assert artifacts["model/model.onnx"] == identity["artifactSha256"]

dimensions = identity["embeddingDimensions"]
first = [1.0, 0.1] + [0.0] * (dimensions - 2)
second = [0.1, 1.0] + [0.0] * (dimensions - 2)
decision = "Room reservations require approval from university facility administrators."
contradiction = "Room reservations are confirmed automatically without administrator approval."
pairs = {
    "contradiction": (decision, contradiction, first, second),
    "matching": (decision, decision, first, first),
    "unicode": ("Подтверждение бронирования требуется.", "Подтверждение бронирования не требуется.", first, second),
}
predictions = {}
for name, (a, b, va, vb) in pairs.items():
    payload = {"model": identity, "decisionA": a, "decisionB": b,
               "projectContext": "University campus room booking.", "vectorA": va, "vectorB": vb}
    status, prediction = request("/predict", payload)
    assert status == 200 and prediction["model"] == identity and prediction["threshold"] == THRESHOLD
    assert 0 <= prediction["score"] <= 1
    expected = "conflict" if prediction["score"] >= THRESHOLD else "no_conflict"
    assert prediction["predictedClass"] == expected
    predictions[name] = prediction

# Benign shape and type probes verify the HTTP boundary without invoking OS utilities.
rejections = {}
for field in ("database", "sql", "changeset", "path", "mountOptions", "acl"):
    code, body = request("/predict", {**payload, field: "probe"})
    assert code == 400 and body["code"] == "ML_INVALID_INPUT"
    rejections[field] = code
for content_type in ("application/vnd.sqlite3", "application/octet-stream", "application/x-tar"):
    code, body = request("/predict", payload, content_type)
    assert code == 415 and body["code"] == "ML_UNSUPPORTED_MEDIA_TYPE"
    rejections[content_type] = code

maps = Path("/proc/1/maps").read_text().splitlines()
libraries = ("libacl.so", "libmount.so", "libsqlite3.so", "libsystemd.so", "libudev.so")
paths = [Path("/usr/bin") / name for name in ("mount", "umount", "findmnt", "nsenter", "setfacl", "getfacl", "sqlite3")]
paths.extend(Path("/usr/lib/x86_64-linux-gnu") / name for name in ("libacl.so.1", "libmount.so.1", "libsqlite3.so.0"))
suid = {}
for directory in (Path("/usr/bin"), Path("/usr/sbin")):
    for path in directory.iterdir():
        if not path.is_symlink() and path.is_file() and path.stat().st_mode & (stat.S_ISUID | stat.S_ISGID):
            suid[str(path)] = file_metadata(path)

print(json.dumps({
    "python": sys.version.split()[0], "dependencies": dependencies, "health": health_body,
    "readiness": identity, "artifactHashes": artifacts, "predictions": predictions,
    "routeContract": sorted([sorted(route.methods), route.path] for route in app.routes),
    "predictionFields": sorted(Pair.model_fields), "rejectedInputs": rejections,
    "process": process, "mounts": mounted, "executablesAndLibraries": {str(path): file_metadata(path) for path in paths},
    "suidOrSgid": suid, "servingProcessMaps": {lib: sorted({line.split()[-1] for line in maps if lib in line}) for lib in libraries},
    "sqliteVersionInProbeProcess": sqlite3.sqlite_version,
    "sqliteOptionsInProbeProcess": [row[0] for row in sqlite3.connect(":memory:").execute("PRAGMA compile_options")],
}, indent=2, sort_keys=True))
