#!/usr/bin/env python3
"""Bind signed Wolfi APKs to installed package records and upstream source fixes."""

from __future__ import annotations

import base64
import hashlib
import json
import re
import subprocess
import sys
import tarfile
import urllib.request
from pathlib import Path

EXPECTED = {
    "ncurses": {"version": "6.6.20261212-r0", "origin": "ncurses"},
    "sqlite-libs": {"version": "3.55.0-r0", "origin": "sqlite"},
}
SQLITE_PATCHES = {
    "CVE-2026-119373": "e1c9934f9f11a499029abb020ea715a08970da80",
    "CVE-2026-119374-a": "d9de6eedbe918c074c7556400fa21df5960704d9",
    "CVE-2026-119374-b": "68c0da6f66f6468aae09f7976ecf95cdeebca4e6",
    "CVE-2026-119379": "64459c87cc702d600704fb77ee40ca1782398a52",
}


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def parse_records(text: str) -> list[dict[str, str]]:
    records = []
    current: dict[str, str] = {}
    for line in text.splitlines() + [""]:
        if not line:
            if current:
                records.append(current)
                current = {}
            continue
        if ":" in line:
            key, value = line.split(":", 1)
            current[key] = value
    return records


def installed_records(path: Path) -> dict[str, dict[str, str]]:
    records = parse_records(path.read_text())
    found = {}
    for name in EXPECTED:
        matches = [r for r in records if r.get("P") == name]
        require(len(matches) == 1, f"Expected exactly one installed {name} package")
        found[name] = matches[0]
    return found


def index_records(paths: list[Path]) -> list[dict[str, str]]:
    records = []
    for path in paths:
        with tarfile.open(path, "r:gz") as archive:
            members = [m for m in archive.getmembers() if Path(m.name).name == "APKINDEX"]
            require(len(members) == 1, f"Missing unique APKINDEX in {path.name}")
            stream = archive.extractfile(members[0])
            require(stream is not None, f"Cannot read APKINDEX in {path.name}")
            records.extend(parse_records(stream.read().decode("utf-8")))
    return records


def run(args: list[str], cwd: Path | None = None) -> str:
    result = subprocess.run(args, cwd=cwd, check=True, text=True, capture_output=True)
    return result.stdout.strip()


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def show(repo: Path, commit: str, path: str) -> str:
    return run(["git", "show", f"{commit}:{path}"], cwd=repo)


def fetch_commit(repo: Path, commit: str) -> None:
    require(re.fullmatch(r"[0-9a-f]{40}", commit) is not None,
            f"Invalid Wolfi repository commit: {commit}")
    run(["git", "fetch", "--depth=1", "origin", commit], cwd=repo)
    run(["git", "cat-file", "-e", f"{commit}^{{commit}}"], cwd=repo)


def recipe_value(text: str, key: str) -> str:
    match = re.search(rf"(?m)^\s*{re.escape(key)}:\s*[\"']?([^\"'\n#]+)", text)
    require(match is not None, f"Missing {key} in source recipe")
    return match.group(1).strip()


def clone(repo_url: str, target: Path) -> None:
    run(["git", "clone", "--filter=blob:none", "--no-checkout", repo_url, str(target)])


def verify_upstream(provenance: dict, work: Path) -> dict:
    packages = provenance["packages"]
    wolfi_repo = work / "wolfi-os"
    clone("https://github.com/wolfi-dev/os.git", wolfi_repo)
    wolfi_commits = sorted({p["repositoryCommit"] for p in packages.values()})
    for commit in wolfi_commits:
        fetch_commit(wolfi_repo, commit)

    ncurses = packages["ncurses"]
    ncurses_recipe = show(wolfi_repo, ncurses["repositoryCommit"], "ncurses.yaml")
    require(recipe_value(ncurses_recipe, "name") == "ncurses", "Wolfi ncurses recipe name mismatch")
    require(recipe_value(ncurses_recipe, "version") == "6.6.20261212",
            "Wolfi ncurses recipe version differs from installed package")
    expected_ncurses_commit = recipe_value(ncurses_recipe, "expected-commit")
    ncurses_repository = recipe_value(ncurses_recipe, "repository")
    require(expected_ncurses_commit == "4963a38f4099aa29f2c0d199e4b21c869aa6eecf",
            "Unexpected pinned ncurses upstream source commit")
    require(ncurses_repository == "https://github.com/ThomasDickey/ncurses-snapshots",
            "Unexpected ncurses upstream repository")
    ncurses_source = work / "ncurses-snapshots"
    clone(ncurses_repository + ".git", ncurses_source)
    fetch_commit(ncurses_source, expected_ncurses_commit)
    news = show(ncurses_source, expected_ncurses_commit, "NEWS")
    cve_entry = re.search(r"(?ms)^20251213\s*\n(.*?)(?=^\d{8}\s*$|\Z)", news)
    require(cve_entry is not None and "limit-check in infocmp -i option" in cve_entry.group(1),
            "Pinned ncurses source does not contain the 2025-12-13 infocmp -i bounds fix")

    sqlite = packages["sqlite-libs"]
    sqlite_recipe = show(wolfi_repo, sqlite["repositoryCommit"], "sqlite.yaml")
    require(recipe_value(sqlite_recipe, "name") == "sqlite", "Wolfi SQLite recipe name mismatch")
    require(recipe_value(sqlite_recipe, "version") == "3.55.0",
            "Wolfi SQLite recipe version differs from installed package")
    sqlite_uri = recipe_value(sqlite_recipe, "uri")
    sqlite_hash = recipe_value(sqlite_recipe, "expected-sha256")
    require(sqlite_uri == "https://www.sqlite.org/2026/sqlite-src-3550000.zip",
            "Unexpected SQLite source archive URI")
    require(sqlite_hash == "253298b330bb5c78035db3334610b7aad3f03f92f6079a667ab22d58e3c91a8f",
            "Unexpected SQLite source archive checksum")
    sqlite_archive = work / "sqlite-src-3550000.zip"
    urllib.request.urlretrieve(sqlite_uri, sqlite_archive)
    observed_hash = sha256(sqlite_archive)
    require(observed_hash == sqlite_hash, "SQLite source archive SHA-256 mismatch")

    sqlite_repo = work / "sqlite-upstream"
    clone("https://github.com/sqlite/sqlite.git", sqlite_repo)
    run(["git", "fetch", "--depth=1", "origin", "refs/tags/version-3.55.0:refs/tags/version-3.55.0"],
        cwd=sqlite_repo)
    for cve, patch in SQLITE_PATCHES.items():
        run(["git", "fetch", "--depth=1", "origin", patch], cwd=sqlite_repo)
        require(run(["git", "merge-base", "--is-ancestor", patch, "version-3.55.0"],
                    cwd=sqlite_repo) == "",
                f"{cve} upstream patch is not an ancestor of SQLite 3.55.0")

    return {
        "ncurses": {
            "status": "UPSTREAM_FIX_CONFIRMED_IN_PINNED_SOURCE",
            "packageVersion": ncurses["version"],
            "wolfiRepositoryCommit": ncurses["repositoryCommit"],
            "recipePath": "ncurses.yaml",
            "upstreamRepository": ncurses_repository,
            "upstreamCommit": expected_ncurses_commit,
            "upstreamEvidence": "NEWS entry 20251213: limit-check in infocmp -i option",
        },
        "sqlite": {
            "status": "UPSTREAM_PATCHES_CONFIRMED_IN_RELEASE",
            "packageVersion": sqlite["version"],
            "wolfiRepositoryCommit": sqlite["repositoryCommit"],
            "recipePath": "sqlite.yaml",
            "sourceArchive": sqlite_uri,
            "sourceArchiveSha256": observed_hash,
            "upstreamTag": "version-3.55.0",
            "patchesReachableFromRelease": SQLITE_PATCHES,
        },
    }


def main() -> None:
    require(len(sys.argv) == 5, "usage: source-provenance.py installed.db indexes-dir apk-verify.txt output.json")
    installed_path, indexes_dir, verify_path, output_path = map(Path, sys.argv[1:])
    require(verify_path.is_file(), "Missing apk verify output")
    verify_text = verify_path.read_text()
    require(verify_text.strip() and "FAILED" not in verify_text,
            "APK signature verification did not report success")
    installed = installed_records(installed_path)
    indexes = index_records(sorted(indexes_dir.glob("APKINDEX*.tar.gz")))
    packages = {}
    for name, expected in EXPECTED.items():
        record = installed[name]
        require(record.get("V") == expected["version"], f"Unexpected installed {name} version")
        require(record.get("o") == expected["origin"], f"Unexpected {name} source package origin")
        commit = record.get("c", "")
        require(re.fullmatch(r"[0-9a-f]{40}", commit) is not None,
                f"Missing or invalid source repository commit for {name}")
        require(record.get("A") == "x86_64", f"Unexpected architecture for {name}")
        candidates = [r for r in indexes if r.get("P") == name and r.get("V") == record["V"]]
        package_path = Path(indexes_dir) / "packages" / f"{name}-{record['V']}.apk"
        require(package_path.is_file(), f"Missing fetched signed package archive: {package_path.name}")
        archive_hash = hashlib.sha256(package_path.read_bytes()).digest()
        matching = []
        for candidate in candidates:
            checksum = candidate.get("C", "")
            if not checksum.startswith("Q1"):
                continue
            try:
                indexed_hash = base64.b64decode(checksum[2:], validate=True)
            except ValueError:
                continue
            if (candidate.get("o") == record.get("o") and candidate.get("c") == commit
                    and indexed_hash == archive_hash):
                matching.append(candidate)
        require(matching, f"No signed repository index entry matches installed {name} version, origin, commit and archive SHA-256")
        packages[name] = {
            "version": record["V"],
            "origin": record["o"],
            "repositoryCommit": commit,
            "architecture": record["A"],
            "buildTime": record.get("t"),
            "dataHash": record.get("D"),
            "signedIndexMatch": True,
            "apkArchiveSha256": archive_hash.hex(),
            "signedIndexChecksum": matching[0]["C"],
        }
    output_path.parent.mkdir(parents=True, exist_ok=True)
    work = output_path.parent / "source-provenance-work"
    work.mkdir(exist_ok=True)
    upstream = verify_upstream({"packages": packages}, work)
    result = {
        "schemaVersion": 1,
        "packageSignatureVerification": "PASS",
        "repositoryIndexVerification": "PASS (apk update accepted signed indexes)",
        "installedPackageRecordsMatchedSignedIndex": True,
        "packages": packages,
        "upstream": upstream,
        "cveDisposition": {
            "CVE-2025-69720": "UPSTREAM_FIX_CONFIRMED_IN_PINNED_SOURCE",
            "CVE-2026-119373": "UPSTREAM_PATCH_CONFIRMED_IN_SQLITE_3.55.0",
            "CVE-2026-119374": "UPSTREAM_PATCHES_CONFIRMED_IN_SQLITE_3.55.0",
            "CVE-2026-119379": "UPSTREAM_PATCH_CONFIRMED_IN_SQLITE_3.55.0",
        },
        "limitations": [
            "This source provenance report covers only ncurses and sqlite-libs.",
            "It does not qualify the other seven CVEs or change the Public Release Gate.",
            "The exact runtime image remains separately bound by the Wolfi qualification evidence.",
        ],
    }
    output_path.write_text(json.dumps(result, indent=2) + "\n")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
