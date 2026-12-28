"""Exercise the normal inference contract and record runtime reachability evidence."""

import errno
import hashlib
import json
import os
from importlib.metadata import version
from pathlib import Path, PurePosixPath
import sqlite3
import stat
import subprocess
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

URL = "http://127.0.0.1:8000"

TOOLS = {"infocmp", "nsenter", "systemd-homed", "homectl", "systemd-homework"}
HOME_FILES = {"systemd-homed.service", "systemd-homed-activate.service", "systemd-homed-firstboot.service",
              "org.freedesktop.home1.service", "org.freedesktop.home1.conf"}
CONVENTIONAL_PATHS = {f"{directory}/{name}" for directory in ("/usr/bin", "/usr/sbin", "/usr/lib/systemd")
                      for name in TOOLS}
CONVENTIONAL_PATHS.update({"/var/lib/systemd/home", "/run/systemd/home", "/run/systemd/userdb/io.systemd.Home"})


def forbidden_name(path):
    name = path.name.removesuffix(".distrib")
    return (name in TOOLS or name in HOME_FILES
            or (path.parent.name == "Archive" and name == "Tar.pm"))


def runtime_artifacts(root):
    database = root / "var/lib/dpkg/diversions"
    entries = database.read_text().splitlines() if database.is_file() else []
    if len(entries) % 3:
        raise ValueError("Invalid dpkg diversions database")
    diversions = []
    paths = CONVENTIONAL_PATHS | {f"{path}.distrib" for path in CONVENTIONAL_PATHS}
    for original, diverted, owner in zip(entries[::3], entries[1::3], entries[2::3]):
        if forbidden_name(Path(original)) or forbidden_name(Path(diverted)):
            if not all(PurePosixPath(p).is_absolute() and ".." not in PurePosixPath(p).parts
                       for p in (original, diverted)):
                raise ValueError("Invalid relevant dpkg diversion path")
            diversions.append({"original": original, "diverted": diverted, "registeredBy": owner})
            paths.update((original, diverted))
    for prefix in ("usr", "etc", "run/systemd", "var/lib/systemd", "app", "opt", "bin", "sbin", "lib"):
        for directory, subdirs, files in os.walk(root / prefix, followlinks=False):
            subdirs[:] = [name for name in subdirs if name not in {"doc", "man", "info", "locale", "__pycache__"}]
            if Path(directory) == root / "usr/share":
                subdirs[:] = [name for name in subdirs if name != "bash-completion"]
            for name in (*subdirs, *files):
                path = Path(directory) / name
                if forbidden_name(path):
                    paths.add("/" + path.relative_to(root).as_posix())
    present = sorted(path for path in paths if os.path.lexists(root / path.lstrip("/")))
    return {"diversions": diversions, "present": present}


def verify_runtime_artifacts(root):
    result = runtime_artifacts(root)
    if result["present"]:
        raise ValueError("Forbidden runtime artifact present: " + ", ".join(result["present"]))
    if root == Path("/"):
        paths = {"/usr/bin/infocmp", "/usr/bin/nsenter", "/usr/lib/systemd/systemd-homed", "/usr/bin/homectl"}
        paths.update(entry[key] for entry in result["diversions"] for key in ("original", "diverted"))
        owners = {}
        for path in sorted(paths):
            query = subprocess.run(["dpkg-query", "-S", path], capture_output=True, text=True, check=False)
            if query.returncode not in (0, 1):
                raise ValueError(f"dpkg ownership lookup failed for {path}")
            owners[path] = query.stdout.splitlines()
        result["packageOwnershipRecords"] = owners
    return result


def apk_ownership(path):
    observed = Path(path)
    # Resolve the complete path: the executable itself may be a symlink
    # (for example, /usr/bin/nsenter -> /usr/bin/busybox), not just its parent.
    installed = observed.resolve(strict=True)
    result = subprocess.run(["apk", "info", "--who-owns", str(installed)],
                            capture_output=True, text=True, check=False)
    ownership = [line for line in result.stdout.splitlines() if line.strip()]
    if result.returncode not in (0, 1):
        raise ValueError(
            f"APK ownership lookup failed for observed path {path} "
            f"(resolved to {installed}, exit={result.returncode}): {result.stderr.strip()}"
        )
    # apk returns exit 1 when a filesystem entry is not in its package file
    # index (for example, an image-created alias). Preserve that as explicit
    # evidence instead of aborting the entire runtime inventory. This is not
    # treated as proof that the artifact is safe or absent.
    return {
        "observedPath": str(observed),
        "resolvedPath": str(installed),
        "ownershipLookup": "PACKAGE_OWNED" if result.returncode == 0 and ownership else "NOT_REPORTED_BY_APK",
        "ownership": ownership,
        "lookupExitCode": result.returncode,
        "lookupStderr": (result.stderr or "").strip(),
    }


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


def tree_usage(root):
    root = Path(root)
    if not root.exists():
        return {"bytes": 0, "files": 0, "largestFiles": []}
    total = 0
    files = []
    for directory, _, names in os.walk(root, followlinks=False):
        for name in names:
            path = Path(directory) / name
            try:
                if path.is_symlink() or not path.is_file():
                    continue
                size = path.stat().st_size
            except OSError:
                continue
            total += size
            files.append({"path": str(path), "bytes": size})
    files.sort(key=lambda item: item["bytes"], reverse=True)
    return {"bytes": total, "files": len(files), "largestFiles": files[:10]}


def process_status():
    status = dict(line.split(":", 1) for line in Path("/proc/1/status").read_text().splitlines())
    result = {key: status[key].strip() for key in ("Uid", "CapEff", "CapPrm", "CapBnd", "NoNewPrivs", "Seccomp")}
    assert os.geteuid() == 10001 and all(uid == "10001" for uid in result["Uid"].split())
    assert all(int(result[key], 16) == 0 for key in ("CapEff", "CapPrm", "CapBnd"))
    assert result["NoNewPrivs"] == "1" and result["Seccomp"] == "2"
    return result


def mounts(embedded_cache=False):
    wanted = {"/", "/app/model", "/cache/huggingface"}
    if embedded_cache:
        wanted.add("/tmp")
    selected = {}
    for line in Path("/proc/1/mountinfo").read_text().splitlines():
        fields = line.split()
        if fields[4] in wanted:
            selected[fields[4]] = fields[5].split(",")
    if embedded_cache:
        assert set(selected) == {"/", "/tmp"} and "ro" in selected["/"] and "rw" in selected["/tmp"]
        tmp = Path("/tmp/teamai-wolfi-probe")
        tmp.touch(exist_ok=False)
        tmp.unlink()
        try:
            Path("/app/teamai-wolfi-probe").touch(exist_ok=False)
        except OSError as error:
            assert error.errno == errno.EROFS
        else:
            raise AssertionError("Container root filesystem accepted a write")
    else:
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


def artifact_hashes(identity):
    manifest = Path("artifact-manifest.json")
    paths = ("model/model.onnx", "model/model_config.json", str(manifest))
    hashes = {path: hashlib.sha256(Path(path).read_bytes()).hexdigest() for path in paths}
    expected = json.loads(manifest.read_bytes())["files"]
    assert hashes[str(manifest)] == identity["bundleSha256"]
    assert hashes["model/model.onnx"] == identity["artifactSha256"]
    assert all(hashes[path] == expected[path] for path in paths[:2])
    return hashes


def main(observe_wolfi_artifacts=False):
    sys.path.insert(0, "/app")
    from app import Pair, app
    from model_identity import MODEL, THRESHOLD

    process = process_status()
    mounted = mounts(embedded_cache=observe_wolfi_artifacts)
    nli_verified = None
    if observe_wolfi_artifacts:
        os_release = dict(line.split("=", 1) for line in Path("/etc/os-release").read_text().splitlines()
                          if "=" in line and not line.startswith("#"))
        if os_release.get("ID", "").strip('"') != "wolfi":
            raise ValueError("Wolfi artifact inventory requires a Wolfi runtime")
        runtime_artifact_evidence = runtime_artifacts(Path("/"))
        runtime_artifact_evidence["packageOwnershipRecords"] = {
            path: apk_ownership(path)
            for path in runtime_artifact_evidence["present"]
        }
        from huggingface_hub import snapshot_download
        from model_identity import NLI_CHECKSUMS, NLI_REPO, NLI_REVISION
        from runtime import verify_nli_snapshot

        assert os.getegid() == 10001
        assert set(os.listdir("/sys/class/net")) == {"lo"}
        snapshot = Path(snapshot_download(NLI_REPO, revision=NLI_REVISION,
                                          allow_patterns=list(NLI_CHECKSUMS), local_files_only=True))
        assert snapshot.resolve().is_relative_to("/cache/huggingface")
        verify_nli_snapshot(snapshot)
        nli_verified = {"revision": NLI_REVISION, "files": len(NLI_CHECKSUMS)}
    else:
        runtime_artifact_evidence = verify_runtime_artifacts(Path("/"))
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
    artifacts = artifact_hashes(identity)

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
    if observe_wolfi_artifacts:
        libraries += ("libc.so", "libstdc++.so", "libgomp", "libuuid.so", "libncursesw.so")
        probe_maps = Path("/proc/self/maps").read_text().splitlines()
        nli_verified["probeSqliteLinkage"] = sorted({line.split()[-1] for line in probe_maps if "libsqlite3.so" in line})
        assert nli_verified["probeSqliteLinkage"]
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
        "process": process, "mounts": mounted, "runtimeArtifacts": runtime_artifact_evidence,
        **({"embeddedNli": nli_verified} if observe_wolfi_artifacts else {}),
        "configDigest": sys.argv[1] if len(sys.argv) > 1 else None, "executablesAndLibraries": {str(path): file_metadata(path) for path in paths},
        "suidOrSgid": suid, "servingProcessMaps": {lib: sorted({line.split()[-1] for line in maps if lib in line}) for lib in libraries},
        **({"diskUsage": {str(path): tree_usage(path) for path in
             (Path("/opt/venv"), Path("/cache/huggingface"), Path("/app/model"), Path("/usr/lib"))}
            } if observe_wolfi_artifacts else {}),
        "sqliteVersionInProbeProcess": sqlite3.sqlite_version,
        "sqliteOptionsInProbeProcess": [row[0] for row in sqlite3.connect(":memory:").execute("PRAGMA compile_options")],
    }, indent=2, sort_keys=True))


if __name__ == "__main__":
    if sys.argv[1:2] == ["--filesystem-only"]:
        sys.path.insert(0, "/app")
        from model_identity import MODEL

        print(json.dumps({"configDigest": sys.argv[2], "embeddedArtifactHashes": artifact_hashes(MODEL),
                          **verify_runtime_artifacts(Path("/"))}, indent=2))
    elif sys.argv[2:] == ["--wolfi-inventory"]:
        main(observe_wolfi_artifacts=True)
    elif len(sys.argv) <= 2:
        main()
    else:
        raise SystemExit("Expected a config digest and optionally --wolfi-inventory")
