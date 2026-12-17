"""Audit an exported Wolfi filesystem without loading code from the image."""

import csv
from contextlib import nullcontext
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import stat
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory
import zipfile

from apk_snapshot import records, require


ABSENCE = {
    "CVE-2026-16742": (r"(?:^|/)systemd-homed(?:[./-]|$)|(?:^|/)(?:homectl|systemd-homework)$"
                       r"|org.freedesktop.home1|(?:^|/)(?:var/lib|run)/systemd/home(?:/|$)", (b"home_authenticating_finish",)),
    "CVE-2026-9538": (r"(?:^|/)Archive/Tar\.pm$", (b"package Archive::Tar;",)),
    "CVE-2026-76642": (r"(?:^|/)libmount(?:[-.]|$)", (b"mnt_new_context", b"mnt_context_mount")),
    "CVE-2026-54369": (r"(?:^|/)(?:libacl(?:[-.]|$)|getfacl$|setfacl$)",
                       (b"acl_get_file", b"acl_set_file", b"acl_delete_def_file", b"acl_extended_file")),
}
LIBMOUNT = ("CVE-2026-76642", "CVE-2026-78409", "CVE-2026-78410")
FIXED = ("CVE-2025-69720", "CVE-2026-119373", "CVE-2026-119374", "CVE-2026-119379")


class Audit:
    def __init__(self, work, inventory, elf_report):
        self.work = work
        self.inventory = inventory
        self.elf_report = elf_report
        self.hits = {cve: set() for cve in ABSENCE}
        self.unsupported = set()
        self.implementations = {}

    def path(self, path, target=""):
        for cve, (pattern, _) in ABSENCE.items():
            if re.search(pattern, path) or re.search(pattern, target):
                self.hits[cve].add(path)
        name = PurePosixPath(path).name
        if name in ("nsenter", "infocmp", "busybox") or name.startswith(("libsqlite3.so", "libuuid.so")):
            self.implementations[path] = {"target": target}

    def file(self, path, stream, depth=0):
        stream.seek(0)
        prefix = stream.read(512)
        stream.seek(0)
        is_elf = prefix.startswith(b"\x7fELF")
        is_zip = prefix.startswith((b"PK\x03\x04", b"PK\x05\x06"))
        is_tar = prefix[257:262] == b"ustar" or path.endswith((".tar.gz", ".tgz", ".tar.xz", ".tar.bz2"))
        is_ar = prefix.startswith(b"!<arch>\n")
        is_archive = is_zip or is_tar or is_ar
        digest = hashlib.sha256()
        flags = set()
        materialized = self.work / "inspection-input"
        with materialized.open("wb") if is_elf or is_archive else nullcontext() as copy:
            tail = b""
            for block in iter(lambda: stream.read(1024 * 1024), b""):
                digest.update(block)
                if copy:
                    copy.write(block)
                sample = tail + block
                for cve, (_, markers) in ABSENCE.items():
                    if (is_elf or (cve == "CVE-2026-9538" and not is_archive)) and any(
                            marker in sample for marker in markers):
                        flags.add(cve)
                tail = sample[-64:]
        for cve in flags:
            self.hits[cve].add(path)
        if is_elf:
            output = subprocess.check_output(["readelf", "--wide", "-h", "-d", str(materialized)], text=True)
            self.elf_report.write(json.dumps({"path": path, "readelf": output}) + "\n")
        if is_archive:
            try:
                if depth == 3:
                    self.unsupported.add(path)
                elif is_zip:
                    self.zip_members(path, materialized, depth)
                elif is_ar:
                    self.ar_members(path, materialized, depth)
                else:
                    self.tar_members(path, materialized, depth)
            except (tarfile.TarError, zipfile.BadZipFile, RuntimeError, EOFError):
                self.unsupported.add(path)
        elif path.endswith((".tar.zst", ".7z", ".rar")) or prefix.startswith(
                (b"!<thin>\n", b"\x28\xb5\x2f\xfd", b"7z\xbc\xaf\x27\x1c", b"Rar!")):
            self.unsupported.add(path)
        if path in self.implementations:
            self.implementations[path]["sha256"] = digest.hexdigest()
        return digest.hexdigest(), "elf" if is_elf else "file"

    def ar_members(self, path, file, depth):
        if file.stat().st_size > 512 * 1024 * 1024:
            self.unsupported.add(path)
            return
        names = b""
        seen = set()
        try:
            with file.open("rb") as archive:
                require(archive.read(8) == b"!<arch>\n", "Invalid ar signature")
                while header := archive.read(60):
                    require(len(header) == 60 and header[58:] == b"\x60\n", "Invalid ar member header")
                    size = int(header[48:58].strip())
                    require(0 <= size <= file.stat().st_size - archive.tell(), "Invalid ar member length")
                    data = archive.read(size)
                    if size % 2:
                        require(archive.read(1) == b"\n", "Invalid ar member padding")
                    label = header[:16].rstrip()
                    if label == b"//":
                        names = data
                        continue
                    if label in (b"/", b"/SYM64/"):
                        continue
                    if label.startswith(b"#1/"):
                        length = int(label[3:])
                        require(0 < length <= size, "Invalid BSD ar member name")
                        label, data = data[:length].rstrip(b"\0"), data[length:]
                    elif label.startswith(b"/"):
                        start = int(label[1:])
                        require(0 <= start < len(names)
                                and (start == 0 or names[start - 2:start] == b"/\n"), "Invalid GNU ar name offset")
                        end = names.find(b"/\n", start)
                        require(end > start, "Invalid GNU ar long name")
                        label = names[start:end]
                    name = label.removesuffix(b"/").decode("utf-8")
                    if name in ("__.SYMDEF", "__.SYMDEF SORTED", "__.SYMDEF_64", "__.SYMDEF_64 SORTED"):
                        continue
                    require(name and name not in seen, "Empty or duplicate ar member name")
                    seen.add(name)
                    member_path = f"{path}!/{name}"
                    self.path(member_path)
                    self.archive_member(member_path, io.BytesIO(data), depth, len(data))
        except (ValueError, subprocess.CalledProcessError) as error:
            self.unsupported.add(path)
            print(f"Static archive audit incomplete for {path}: {error}", flush=True)

    def zip_members(self, path, file, depth):
        # Open the archive before inspecting a member, which uses a separate depth-specific scratch file.
        with zipfile.ZipFile(file) as archive:
            for member in archive.infolist():
                name = f"{path}!/{member.filename}"
                mode = member.external_attr >> 16
                if stat.S_ISLNK(mode):
                    with archive.open(member) as stream:
                        target = stream.read(4096).decode("utf-8", errors="replace")
                    self.path(name, target)
                    self.inventory.write(json.dumps({"path": name, "kind": "symlink", "target": target}) + "\n")
                    continue
                self.path(name)
                if not member.is_dir():
                    with archive.open(member) as stream:
                        self.archive_member(name, stream, depth, member.file_size)

    def tar_members(self, path, file, depth):
        with tarfile.open(file) as archive:
            for member in archive:
                name = f"{path}!/{member.name}"
                self.path(name, member.linkname)
                if member.isfile():
                    with archive.extractfile(member) as stream:
                        self.archive_member(name, stream, depth, member.size)

    def archive_member(self, path, stream, depth, size):
        if size > 512 * 1024 * 1024:
            self.unsupported.add(path)
            return
        previous = self.work
        self.work = previous / "nested"
        self.work.mkdir(exist_ok=True)
        try:
            digest, kind = self.file(path, stream, depth + 1)
            self.inventory.write(json.dumps({"path": path, "kind": kind, "sha256": digest}) + "\n")
        finally:
            self.work = previous


def audit_image(rootfs, reports, original_matrix, components):
    image, = json.loads((reports / "image-inspect.json").read_bytes())
    container, = json.loads((reports / "container-inspect.json").read_bytes())
    runtime = json.loads((reports / "runtime.json").read_bytes())
    provenance = json.loads((reports / "source-provenance.json").read_bytes())
    require(image["Id"] == container["Image"] == runtime["configDigest"] == provenance["configDigest"],
            "Rootfs, runtime and provenance refer to different images")
    rootfs_hash = (reports / "rootfs-export.sha256").read_text().split()[0]
    with rootfs.open("rb") as stream:
        require(hashlib.file_digest(stream, "sha256").hexdigest() == rootfs_hash, "Rootfs export checksum differs")
    origins = {row["o"] for row in records((reports / "apk-installed").read_text())}
    require(not origins.intersection(("acl", "perl", "systemd")), "Unexpected affected package origin")
    with original_matrix.open(encoding="utf-8", newline="") as stream:
        counts = {}
        for row in csv.DictReader(stream):
            cve = row["cve"]
            counts[cve] = counts.get(cve, 0) + 1
    require(set(counts) == set(FIXED) | set(ABSENCE) | set(LIBMOUNT) | {"CVE-2026-78408"}
            and sum(counts.values()) == 43, "Unexpected original CVE matrix")
    owners = {}
    directory = ""
    for line in (reports / "apk-installed").read_text().splitlines():
        if line.startswith("P:"):
            owner = line[2:]
            directory = ""
        elif line.startswith("F:"):
            directory = line[2:]
        elif line.startswith("R:"):
            owners[(PurePosixPath(directory) / line[2:]).as_posix()] = owner

    with TemporaryDirectory() as work, tarfile.open(rootfs) as archive, \
            (reports / "rootfs-inventory.jsonl").open("w") as inventory, \
            (reports / "rootfs-elf.jsonl").open("w") as elf:
        audit = Audit(Path(work), inventory, elf)
        for member in archive:
            path = PurePosixPath(member.name).as_posix()
            audit.path(path, member.linkname)
            record = {"path": path, "type": member.type.decode("ascii"), "mode": oct(member.mode),
                      "size": member.size, "apkOwner": owners.get(path)}
            if member.issym() or member.islnk():
                record["target"] = member.linkname
            if member.isfile():
                with archive.extractfile(member) as stream:
                    record["sha256"], record["kind"] = audit.file(path, stream)
            inventory.write(json.dumps(record) + "\n")

    replacement = json.loads(components.read_bytes())
    require(replacement["configDigest"] == image["Id"]
            and set(replacement["components"]) == {"busybox", "ncurses", "sqlite-libs", "libuuid"},
            "Component evidence is incomplete or refers to a different image")
    mismatched_binaries = [
        component["binaryPath"] for component in replacement["components"].values()
        if audit.implementations.get(component["binaryPath"], {}).get("sha256") != component["binarySha256"]
    ]
    fixed_paths = {"usr/bin/infocmp", "usr/lib/libsqlite3.so.0", "usr/lib/libsqlite3.so.3.55.0"}
    extra_fixed_components = [path for path in audit.implementations if path not in fixed_paths
                              and (PurePosixPath(path).name == "infocmp"
                                   or PurePosixPath(path).name.startswith("libsqlite3.so"))]
    aliases = [entry for path, entry in audit.implementations.items() if PurePosixPath(path).name == "nsenter"]
    busybox_aliases_verified = aliases and all(PurePosixPath(entry["target"]).name == "busybox" for entry in aliases)
    fixes = {provenance["ncurses"]["verifiedFix"], *provenance["sqlite"]["verifiedUpstreamPatches"]}
    matrix = {}
    if audit.unsupported:
        for path in sorted(audit.unsupported):
            print(f"Uninspected archive: {path}", flush=True)
    for cve, count in sorted(counts.items()):
        reasons = ["one or more archives could not be fully inspected"] if audit.unsupported else []
        if mismatched_binaries:
            reasons.append(f"authenticated binary hashes differ or files missing: {', '.join(mismatched_binaries)}")
        if cve in FIXED:
            status, hits = "fixed", extra_fixed_components
            if cve not in fixes:
                reasons.append("upstream fix provenance missing")
        elif cve == "CVE-2026-78408":
            status, hits = "replaced", []
            if not busybox_aliases_verified:
                reasons.append("nsenter alias missing or does not resolve to the expected BusyBox executable")
        else:
            hits = sorted(audit.hits[LIBMOUNT[0] if cve in LIBMOUNT else cve])
            status = "absent"
        if hits:
            reasons.append(f"candidate component paths require review: {', '.join(hits)}")
        status = "unresolved" if reasons else status
        matrix[cve] = {"status": status, "originalHighRows": count, "matches": hits, "reasons": reasons}
        print(f"{cve}: {status} ({count} original HIGH)"+ (f" — {'; '.join(reasons)}" if reasons else ""), flush=True)
    result = {"configDigest": image["Id"], "registryManifestDigests": image.get("RepoDigests") or [],
              "dockerSaveArchiveSha256": (reports / "archive.sha256").read_text().split()[0],
              "rootfsExportSha256": rootfs_hash,
              "sourceRevision": (reports / "source-revision.txt").read_text().strip(),
              "implementations": audit.implementations, "uninspectedArchives": sorted(audit.unsupported),
              "cves": matrix}
    (reports / "rootfs-cve-matrix.json").write_text(json.dumps(result, indent=2) + "\n")
    return all(row["status"] != "unresolved" for row in matrix.values())


if __name__ == "__main__":
    raise SystemExit(0 if audit_image(*map(Path, sys.argv[1:])) else 1)
