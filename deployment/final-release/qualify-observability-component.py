"""Isolated component checks for the exact Tempo and Grafana build candidates."""
import json
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import time
from urllib.request import Request, urlopen

from grafana_slim_probe import OMITTED, RETAINED, run_grafana
from observability_inventory import audit_image, verify_rebuild
from report import assess_scan
from stack import command, inspect, read_json, write_json

GRAFANA_VENDOR = ("grafana/grafana:13.4.0@sha256:"
                  "39ea0b320e028714b493a24fe8b3fc6223bbced72c3af22016fa485e74c0d2f5")


def wait(description, check):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        try:
            if check():
                return
        except (OSError, ValueError):
            pass
        time.sleep(2)
    raise RuntimeError(f"Timed out checking {description}")


def request(port, path, payload=None, headers=None):
    if payload is not None:
        headers = {"Content-Type": "application/json", **(headers or {})}
    with urlopen(Request(f"http://127.0.0.1:{port}{path}", payload, headers or {}), timeout=5) as response:
        return response.read()


def publish_port(container, port):
    binding = command("docker", "port", container, str(port)).decode().strip()
    host, bound_port = binding.rsplit(":", 1)
    assert host == "127.0.0.1", binding
    return int(bound_port)


def run_tempo(identity):
    container = "teamai-tempo-probe-" + secrets.token_hex(6)
    volume = container
    config = Path("observability/tempo.yml").resolve()
    command("docker", "volume", "create", volume)

    def start():
        command("docker", "run", "-d", "--name", container, "-p", "127.0.0.1::3200", "-p", "127.0.0.1::4318",
                "--mount", f"type=bind,source={config},target=/etc/tempo/config.yml,readonly",
                "--mount", f"type=volume,source={volume},target=/var/tempo",
                identity, "-config.file=/etc/tempo/config.yml")
        http = publish_port(container, 3200)
        wait("Tempo readiness", lambda: bool(request(http, "/ready")))
        return http

    try:
        http = start()
        trace, span = secrets.token_hex(16), secrets.token_hex(8)
        now = time.time_ns()
        name = "teamai-isolated-tempo-" + span
        resource = {"attributes": [{"key": "service.name", "value": {"stringValue": "teamai-qualification"}}]}
        body = {"resourceSpans": [{"resource": resource, "scopeSpans": [{"spans": [{
            "traceId": trace, "spanId": span, "name": name, "kind": 1,
            "startTimeUnixNano": str(now - 10000000), "endTimeUnixNano": str(now),
        }]}]}]}
        request(publish_port(container, 4318), "/v1/traces", json.dumps(body).encode())
        def has_span(port):
            return name.encode() in request(port, f"/api/traces/{trace}", headers={"Accept": "application/json"})
        wait("trace query before stop", lambda: has_span(http))
        command("docker", "stop", "-t", "45", container)
        command("docker", "rm", container)
        http = start()
        wait("stored trace after container recreation", lambda: has_span(http))
        return {"trace_id": trace, "queried": True, "recovered_from_same_volume": True}
    finally:
        subprocess.run(["docker", "rm", "-f", container], check=False, capture_output=True)
        command("docker", "volume", "rm", volume)


def audit(service, output, identity):
    with tempfile.TemporaryDirectory() as work:
        binary = Path(work) / "candidate.elf"
        actual = audit_image(service, identity, binary, retain_plugins=(service == "grafana"))
        write_json(output / "binaries.json", actual)
        if service in {"tempo", "prometheus"}:
            verify_rebuild(service, actual)
            return
        vendor = inspect(GRAFANA_VENDOR)["config_id"]
        expected = audit_image(service, vendor, binary, retain_plugins=True)
        write_json(output / "vendor-binaries.json", expected)
        def plugin_id(path):
            return path.partition("/plugins-bundled/")[2].split("/", 1)[0]

        assert {plugin_id(p) for p in expected["plugin_tree"]} == RETAINED | OMITTED
        assert {plugin_id(p) for p in actual["plugin_tree"]} == RETAINED

        def retained_files(tree):
            return {p: item for p, item in tree.items() if plugin_id(p) in RETAINED and item["type"] != "5"}

        assert retained_files(actual["plugin_tree"]) == retained_files(expected["plugin_tree"]), \
            "Retained vendor plugin file, mode or signature manifest changed"
        omitted_elf = {digest for p, digest in expected["elf_files"].items() if plugin_id(p) in OMITTED}
        assert len(omitted_elf) == len(OMITTED), "Incomplete baseline of omitted executables"
        assert omitted_elf.isdisjoint(actual["elf_files"].values()), "An omitted executable still exists in the candidate"
        server = "/usr/share/grafana/bin/grafana"
        vendor_tools = {path: value for path, value in expected["go_binaries"].items()
                        if path != server and plugin_id(path) not in OMITTED}
        actual_tools = {path: value for path, value in actual["go_binaries"].items() if path != server}
        assert actual_tools == vendor_tools, "Vendor plugin or helper binaries changed"
        toolchain, *server_info = actual["go_binaries"][server]["build_info"]
        assert toolchain == "go1.27.5", toolchain
        assert any(line.split()[:3] == ["dep", "golang.org/x/net", "v0.64.0"] for line in server_info)
        assert command("docker", "image", "inspect", "-f", "{{.Config.User}}", identity) == command(
            "docker", "image", "inspect", "-f", "{{.Config.User}}", vendor), "Runtime UID changed"
        write_json(output / "slim-inventory.json", {
            "config_id": identity, "vendor_config_id": vendor,
            "candidate_bytes": inspect(identity)["bytes"], "official_full_bytes": inspect(vendor)["bytes"],
            "retained_plugin_packages": sorted(RETAINED), "omitted_plugin_packages": sorted(OMITTED),
            "omitted_elf_sha256": sorted(omitted_elf), "vendor_signatures_preserved": True,
        })
        print(f"Verified {len(RETAINED)} intact signed packages and absence of {len(omitted_elf)} vendor executables")


def main():
    mode, service, directory = sys.argv[1:]
    output = Path(directory)
    image = read_json(output / "images.json")[service]
    identity = image["config_id"]
    if mode == "audit":
        audit(service, output, identity)
    elif mode == "runtime":
        result = run_tempo(identity) if service == "tempo" else run_grafana(identity)
        write_json(output / "runtime.json", {"config_id": identity, **result})
    elif mode == "security":
        evidence = assess_scan(output / "scans" / service, image)
        write_json(output / "security.json", {"config_id": identity, "deployment_authorized": False, **evidence})
        print(json.dumps({"counts": evidence["counts"], "blockers": evidence["blockers"]}, indent=2))
        return int(bool(evidence["blockers"]))
    else:
        raise ValueError(f"Unknown mode {mode}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
