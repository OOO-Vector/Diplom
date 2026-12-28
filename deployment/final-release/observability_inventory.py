"""Record actual Go binaries and known OS inventory paths in merged root filesystems."""
import hashlib
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile

from stack import EXTERNAL, command, read_json, write_json


OS_PATHS = {"/etc/os-release", "/usr/lib/os-release", "/etc/alpine-release",
            "/lib/apk/db/installed", "/var/lib/dpkg/status"}

REBUILD_PINS = {
    "alloy": ("79c9f9a8a312938a5652662fea82b92b7e69f752", ("/usr/bin/alloy",), {}),
    "tempo": ("81b03def2c89a82c65402ac338ec5bfa943da85b", ("/tempo",), {
        "go.opentelemetry.io/collector/config/confighttp": "v1.71.0",
        "go.opentelemetry.io/collector/config/configgrpc": "v1.71.0",
        "go.opentelemetry.io/collector/pdata": "v1.71.0",
        "go.opentelemetry.io/collector/receiver/otlpreceiver": "v0.165.0",
        "github.com/open-telemetry/opentelemetry-collector-contrib/internal/filter": "v0.164.1",
        "github.com/open-telemetry/opentelemetry-collector-contrib/pkg/ottl": "v1.3.1",
    }),
    "prometheus": ("8d4afb1da02452495817b84b30206c3ef13415e2", ("/bin/prometheus", "/bin/promtool"), {
        "github.com/go-openapi/swag/yamlutils": "v0.27.1",
    }),
    "alertmanager": ("cc2a702d3833dcdb115465827b2820cdef8a0a38", ("/bin/alertmanager", "/bin/amtool"), {}),
}


def verify_rebuild(service, result):
    revision, binaries, packages = REBUILD_PINS[service]
    expected = {"golang.org/x/net": "v0.64.0", **packages}
    for path in binaries:
        toolchain, *info = result["go_binaries"][path]["build_info"]
        assert toolchain == "go1.27.5", (path, toolchain)
        assert any(line.split() == ["build", f"vcs.revision={revision}"] for line in info), path
        if service == "prometheus":
            assert any(line.split()[:3] == ["mod", "github.com/prometheus/prometheus", "v0.313.7+dirty"]
                       for line in info), f"Native VCS release attribution missing for {path}"
        dependencies = {words[1]: words[2] for line in info if (words := line.split()) and words[0] == "dep"}
        for module, version in expected.items():
            assert dependencies.get(module) == version, (path, module, dependencies.get(module))


def audit_tar(stream, binary, retain_plugins=False):
    os_files = {}
    go_bins = {}
    elf_count = 0
    plugins = {}
    elf_files = {}
    with tarfile.open(fileobj=stream, mode="r|*") as archive:
        for member in archive:
            path = "/" + member.name.removeprefix("./").lstrip("/")
            tracked_plugin = retain_plugins and "/plugins-bundled/" in path
            if tracked_plugin and not member.isfile():
                plugins[path] = {"type": member.type.decode(), "mode": member.mode, "link": member.linkname}
            if path in OS_PATHS and (member.issym() or member.islnk()):
                os_files[path] = {"link": member.linkname}
            if not member.isfile():
                continue
            with archive.extractfile(member) as content:
                if path in OS_PATHS:
                    os_files[path] = {"sha256": hashlib.file_digest(content, "sha256").hexdigest(),
                                      "bytes": member.size}
                    continue
                magic = content.read(4)
                if tracked_plugin and magic != b"\x7fELF":
                    digest = hashlib.sha256(magic)
                    while chunk := content.read(1024 * 1024):
                        digest.update(chunk)
                    plugins[path] = {"type": "file", "mode": member.mode, "sha256": digest.hexdigest()}
                    continue
                if magic != b"\x7fELF":
                    continue
                elf_count += 1
                with binary.open("wb") as target:
                    target.write(magic)
                    shutil.copyfileobj(content, target)
            binary_digest = None
            if retain_plugins:
                with binary.open("rb") as data:
                    binary_digest = hashlib.file_digest(data, "sha256").hexdigest()
                elf_files[path] = binary_digest
            if tracked_plugin:
                plugins[path] = {"type": "file", "mode": member.mode, "sha256": binary_digest}
            info = subprocess.run(["go", "version", "-m", str(binary)], capture_output=True, text=True, check=False)
            lines = info.stdout.splitlines()
            if lines and lines[0].startswith(f"{binary}: go1."):
                if info.returncode:
                    raise RuntimeError(f"Go build metadata unreadable in {path}")
                with binary.open("rb") as data:
                    go_bins[path] = {"sha256": hashlib.file_digest(data, "sha256").hexdigest(),
                                     "build_info": [lines[0].removeprefix(f"{binary}: "), *lines[1:]]}
    if not go_bins:
        raise RuntimeError("No Go build metadata found in observability runtime")
    result = {"os_inventory_files": os_files, "elf_count": elf_count, "go_binaries": go_bins}
    if retain_plugins:
        result["plugin_tree"] = plugins
        result["elf_files"] = elf_files
    return result


def audit_image(service, identity, binary, retain_plugins=False):
    container = command("docker", "create", identity).decode().strip()
    try:
        assert command("docker", "inspect", "-f", "{{.Image}}", container).decode().strip() == identity
        with subprocess.Popen(["docker", "export", container], stdout=subprocess.PIPE) as export:
            try:
                audit = audit_tar(export.stdout, binary, retain_plugins)
                # Read trailing tar blocks before waiting for docker export.
                while export.stdout.read(1024 * 1024):
                    pass
            except BaseException:
                export.kill()
                raise
            if export.wait():
                raise RuntimeError(f"docker export failed for {service}")
    finally:
        subprocess.run(["docker", "rm", "-v", container], check=True, stdout=subprocess.DEVNULL)
    return {"config_id": identity, **audit}


def main(evidence):
    images = read_json(evidence / "images.json")
    output = evidence / "observability-binaries"
    output.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory() as work:
        binary = Path(work) / "candidate.elf"
        for service in sorted(EXTERNAL):
            result = audit_image(service, images[service]["config_id"], binary)
            if service in {"prometheus", "alertmanager"}:
                assert "/lib/apk/db/installed" in result["os_inventory_files"], service
            write_json(output / f"{service}.json", result)
            if service in REBUILD_PINS:
                verify_rebuild(service, result)
            print(f"{service}: {result['elf_count']} ELF files, {len(result['go_binaries'])} Go binaries")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
