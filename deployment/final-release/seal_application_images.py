"""Recheck local qualified image IDs and stream their archive to an age recipient."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

from application_report import collect
from stack import LOCAL, inspect, read_json, write_json


DISK_MARGIN = 512 * 1024**2
MAX_CIPHERTEXT_BYTES = 4 * 1024**3
ARCHIVE_NAME = "application-images.tar.gz.age"


def export(image_ids, recipient, archive):
    with subprocess.Popen(["docker", "image", "save", *image_ids], stdout=subprocess.PIPE) as saved:
        try:
            with subprocess.Popen(["gzip", "-1", "-n"], stdin=saved.stdout,
                                  stdout=subprocess.PIPE) as compressed:
                saved.stdout.close()
                try:
                    subprocess.run(["age", "--encrypt", "--recipient", recipient, "--output", str(archive)],
                                   stdin=compressed.stdout, check=True)
                finally:
                    compressed.stdout.close()
                if compressed.wait():
                    raise RuntimeError("Image archive compression did not complete")
        finally:
            saved.stdout.close()
        if saved.wait():
            raise RuntimeError("Docker image save did not complete")


def seal(evidence, transfer, recipient):
    if not re.fullmatch(r"age1[0-9a-z]+", recipient):
        raise ValueError("An approved native age public recipient is required")
    report = collect(evidence)
    if report["technical_qualification"] != "PASS" or report["deployment_authorized"] is not False:
        raise ValueError("Successful read-only application qualification is required")

    running = read_json(evidence / "stack" / "running-images.json")
    if set(running) != LOCAL:
        raise ValueError("Invalid running image scope")
    image_ids = []
    image_bytes = 0
    for service, result in report["component_evidence"].items():
        expected = result["image"]
        image_id = expected["config_id"]
        local = inspect(image_id)
        if local["config_id"] != image_id or local["diff_ids"] != expected["diff_ids"]:
            raise ValueError(f"{service}: local image differs from the qualified image")
        if running[service]["config_id"] != image_id:
            raise ValueError(f"{service}: runtime image differs from the qualified image")
        image_ids.append(image_id)
        image_bytes += local["bytes"]

    free = shutil.disk_usage(transfer).free
    required = image_bytes + DISK_MARGIN
    if free < required:
        raise RuntimeError(f"Image export requires {required} available bytes; runner has {free}")
    archive = transfer / ARCHIVE_NAME
    export(image_ids, recipient, archive)
    encrypted_bytes = archive.stat().st_size
    with archive.open("rb") as stream:
        if stream.readline(64) != b"age-encryption.org/v1\n" or not 0 < encrypted_bytes <= MAX_CIPHERTEXT_BYTES:
            raise RuntimeError(f"Invalid age ciphertext or artifact size exceeds {MAX_CIPHERTEXT_BYTES} bytes")
    write_json(transfer / "capacity.json", {
        "runner_free_bytes_before_export": free, "qualified_image_bytes": image_bytes,
        "required_free_bytes": required, "ciphertext_bytes": encrypted_bytes,
        "ciphertext_limit_bytes": MAX_CIPHERTEXT_BYTES,
    })

    seal_manifest = subprocess.check_output(["sha256sum", "SHA256SUMS"], cwd=evidence, text=True)
    (transfer / "qualification-ledger.sha256").write_text(seal_manifest, encoding="utf-8")
    (transfer / "recipient.txt").write_text(recipient + "\n", encoding="utf-8")
    with (transfer / "SHA256SUMS").open("w", encoding="utf-8") as ledger:
        subprocess.run(["sha256sum", archive.name, "qualification-ledger.sha256", "recipient.txt", "capacity.json"],
                       cwd=transfer, stdout=ledger, check=True)


if __name__ == "__main__":
    seal(Path(sys.argv[1]), Path(sys.argv[2]), os.environ["TRANSFER_RECIPIENT"])
