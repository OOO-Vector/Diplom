"""Resolve the production image inventory and exercise the isolated Wolfi stack."""

import base64
import json
import math
import os
from pathlib import Path
import re
import ssl
import subprocess
import sys
import time
from urllib.parse import urlencode
from urllib.request import Request, urlopen


LOCAL = {"backend", "edge", "postgres", "ml-inference"}
EXTERNAL = {"prometheus", "alertmanager", "grafana", "tempo", "loki", "alloy"}
OBSERVABILITY_BUILDS = {name: f"teamai/observability-{name}:verify" for name in EXTERNAL}
FIXTURE = Path("docs/expertise/ml/evidence/archived-challenge-pair.json")
DIGEST = re.compile(r".+@sha256:[0-9a-f]{64}")


def command(*args, data=None):
    return subprocess.check_output(args, input=data)


def read_json(path):
    return json.loads(path.read_bytes())


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")


def inspect(reference):
    image, = json.loads(command("docker", "image", "inspect", reference))
    assert (image["Os"], image["Architecture"]) == ("linux", "amd64"), reference
    labels = image["Config"].get("Labels") or {}
    return {"config_id": image["Id"], "bytes": image["Size"], "diff_ids": image["RootFS"]["Layers"],
            "registry_manifest_references": image.get("RepoDigests") or [],
            "image_source_revision": labels.get("org.opencontainers.image.revision"),
            "image_source": labels.get("org.opencontainers.image.source")}


def resolve(reports, compose_config, override, *, application_only=False):
    services = json.loads(compose_config)["services"]
    expected = LOCAL if application_only else LOCAL | EXTERNAL
    assert set(services) == expected, sorted(services)
    identities = {}
    overrides = {}
    failures = []
    revision = (reports / "source-revision.txt").read_text().strip()
    for service, config in sorted(services.items()):
        original = config["image"]
        local_build = service in LOCAL or OBSERVABILITY_BUILDS.get(service) == original
        try:
            if not local_build:
                subprocess.run(["docker", "pull", "--platform", "linux/amd64", original], check=True)
            identity = inspect(original)
            if not local_build:
                repo = original.split("@", 1)[0].rsplit(":", 1)[0]
                digest = next(ref for ref in identity["registry_manifest_references"]
                              if DIGEST.fullmatch(ref) and ref.removeprefix("docker.io/").split("@", 1)[0] == repo)
                assert inspect(digest)["config_id"] == identity["config_id"], service
                overrides[service] = {"image": digest}
            elif service in EXTERNAL:
                overrides[service] = {"image": original}
        except (subprocess.CalledProcessError, StopIteration, AssertionError) as error:
            failures.append(service)
            print(f"Could not resolve {service} ({original}): {error}", file=sys.stderr)
            continue
        identities[service] = {"compose_reference": original,
                               "effective_reference": overrides.get(service, {}).get("image", original),
                               "build_source_revision": revision if local_build else None, **identity}
        write_json(reports / "images.json", identities)
    write_json(override, {"services": overrides})
    if failures:
        raise RuntimeError(f"Incomplete image inventory: {', '.join(failures)}")


def verify(output, work, compose):
    identities = read_json(output.parent / "images.json")
    running_services = set(command(*compose, "ps", "--status", "running", "--services").decode().splitlines())
    assert running_services == set(identities), sorted(running_services)
    wolfi = read_json(output.parent / "wolfi" / "runtime.json")
    assert wolfi["configDigest"] == identities["ml-inference"]["config_id"]
    running = {}
    for service, image in sorted(identities.items()):
        container = command(*compose, "ps", "-q", service).decode().strip()
        observed, = json.loads(command("docker", "inspect", container))
        assert observed["Image"] == image["config_id"], service
        assert observed["State"]["Running"], service
        health = observed["State"].get("Health", {}).get("Status")
        assert health in (None, "healthy"), service
        config = observed["HostConfig"]
        bindings = config.get("PortBindings") or {}
        assert (bool(bindings) == (service in {"edge", "grafana"})), service
        assert all(binding["HostIp"] == "127.0.0.1" for port in bindings.values() for binding in port), service
        if service == "backend":
            assert observed["Config"]["User"] == "10001:10001"
            assert config["CapDrop"] == ["ALL"] and "no-new-privileges:true" in config["SecurityOpt"]
            command(*compose, "exec", "-T", "backend", "test", "!", "-e", "/usr/bin/pebble")
        if service == "postgres":
            command(*compose, "exec", "-T", "postgres", "sh", "-ec",
                    'test "$(gosu postgres id -u)" = "$(id -u postgres)"; '
                    'test "$(stat -c %u "$PGDATA")" = "$(id -u postgres)"')
        if service == "ml-inference":
            assert config["ReadonlyRootfs"] and config["CapDrop"] == ["ALL"]
            assert "no-new-privileges:true" in config["SecurityOpt"]
            assert all(mount["Destination"] not in ("/cache", "/cache/huggingface", "/app", "/app/model")
                       for mount in observed["Mounts"])
        running[service] = {"container_id": container, "config_id": observed["Image"], "health": health,
                            "published_ports": bindings}
    write_json(output / "running-images.json", running)

    fixture = read_json(FIXTURE)
    identity = wolfi["readiness"]
    payload = {"model": identity, "decisionA": fixture["decision_a"], "decisionB": fixture["decision_b"],
               "projectContext": fixture["project_context"], "vectorA": fixture["vector_a"], "vectorB": fixture["vector_b"]}
    subprocess.run(["javac", "-d", str(work), "deployment/final-release/BackendMlProbe.java"], check=True)
    probe_class = work / "BackendMlProbe.class"
    # The fixture umask protects keys. The copied class itself must be readable by the runtime UID.
    probe_class.chmod(0o644)
    subprocess.run(["docker", "cp", str(probe_class),
                    f'{running["backend"]["container_id"]}:/tmp/BackendMlProbe.class'], check=True)
    ready, predicted = map(json.loads, command(*compose, "exec", "-T", "backend", "java", "-cp",
                                               "/tmp", "BackendMlProbe", data=json.dumps(payload).encode()).splitlines())
    assert ready == predicted["model"] == identity
    assert predicted["predictedClass"] == fixture["archived_class"]
    assert math.isfinite(predicted["score"]) and 0 <= predicted["score"] <= 1
    write_json(output / "backend-network-to-wolfi.json", {
        "qualification": "real Java HTTP and real ONNX; archived input vectors; application provider API not invoked",
        "wolfi_config_id": wolfi["configDigest"], "prediction": predicted,
    })


def telemetry(output, work, compose):
    def wait(label, request, predicate):
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline:
            try:
                data = request()
                if predicate(data):
                    return data
            except (OSError, ValueError, KeyError, subprocess.CalledProcessError):
                pass
            time.sleep(3)
        raise RuntimeError(f"Telemetry check did not become ready: {label}")

    def private(url):
        return command(*compose, "exec", "-T", "prometheus", "wget", "-qO-", "-T", "5", url)

    def amtool(*args):
        return command(*compose, "exec", "-T", "alertmanager", "amtool", *args).decode().strip()

    def grafana(path):
        auth = base64.b64encode(f'admin:{os.environ["GRAFANA_ADMIN_PASSWORD"]}'.encode()).decode()
        with urlopen(Request(f"http://127.0.0.1:13017{path}", headers={"Authorization": f"Basic {auth}"}),
                     timeout=5) as response:
            return json.load(response)

    ca = ssl.create_default_context(cafile=str(work / "root.crt"))
    from urllib.error import HTTPError
    try:
        urlopen("https://localhost:18443/api/v1/users/me", context=ca, timeout=5)
        raise AssertionError("Expected HTTP 401")
    except HTTPError as error:
        assert error.code == 401
        correlation = error.headers["X-Correlation-ID"]
    assert correlation

    def logs(query):
        path = "/api/datasources/proxy/uid/teamai-loki/loki/api/v1/query_range?"
        result = grafana(path + urlencode({"query": query, "limit": 10}))
        return [json.loads(line) for stream in result["data"]["result"] for _, line in stream["values"]]

    def correlated_backend_logs():
        return [line for line in logs(f'{{service="backend"}} |= "{correlation}"')
                if line.get("traceId")]

    backend_events = wait("Loki backend request with trace ID", correlated_backend_logs, bool)
    wait("Loki ML prediction", lambda: logs('{service="ml"} |= "ml_prediction"'), bool)
    # Flush the correlated entry to the named Loki volume, then verify it survives restart.
    command(*compose, "exec", "-T", "prometheus", "wget", "-qO-", "-T", "15",
            "--post-data=", "http://loki:3100/flush")
    command(*compose, "restart", "-t", "45", "loki")
    wait("Loki readiness after restart", lambda: private("http://loki:3100/ready"), bool)
    wait("Loki stored request after restart", correlated_backend_logs, bool)
    trace = backend_events[0]["traceId"]
    wait("Tempo trace", lambda: grafana(f"/api/datasources/proxy/uid/teamai-tempo/api/traces/{trace}"),
         lambda value: bool(value.get("batches")))
    wait("Prometheus ML histogram", lambda: json.loads(private(
        "http://127.0.0.1:9090/api/v1/query?" + urlencode({
            "query": 'sum(teamai_ml_inference_duration_seconds_count{status="200"})'
        }))), lambda value: any(float(point["value"][1]) >= 1 for point in value["data"]["result"]))
    wait("Alertmanager readiness", lambda: private("http://alertmanager:9093/-/ready"), bool)
    command(*compose, "exec", "-T", "-w", "/etc/prometheus", "prometheus", "promtool",
            "test", "rules", "alerts-test.yml")
    amtool("check-config", "/etc/alertmanager/alertmanager.yml")
    silence = amtool("--alertmanager.url=http://localhost:9093", "silence", "add", "--duration=15m",
                     "--author=qualification", "--comment=isolated recovery probe", "alertname=QualificationProbe")
    assert re.fullmatch(r"[0-9a-f-]{36}", silence), "Alertmanager did not return a silence ID"
    command(*compose, "restart", "-t", "45", "alertmanager")
    wait("Alertmanager silence after restart", lambda: json.loads(private(
        f"http://alertmanager:9093/api/v2/silence/{silence}")), lambda value: value.get("id") == silence)
    # The disposable stack uses a local receiver. Verify delivery through the actual scrape and rule path.
    command(*compose, "pause", "backend")
    try:
        wait("Prometheus alert delivered to Alertmanager", lambda: json.loads(private(
            "http://alertmanager:9093/api/v2/alerts")),
            lambda alerts: any(alert["labels"].get("alertname") == "BackendUnavailable" for alert in alerts))
    finally:
        command(*compose, "unpause", "backend")
    dashboards = wait("Grafana dashboards", lambda: grafana("/api/search?type=dash-db"), lambda rows: len(rows) >= 5)
    write_json(output / "telemetry.json", {"backend_correlation_id": correlation, "trace_id": trace,
               "loki_backend_and_ml": True, "loki_log_after_restart": True,
               "prometheus_ml_histogram": True, "prometheus_alert_rules": True,
               "alertmanager_ready": True, "alertmanager_silence_after_restart": True,
               "backend_alert_delivered": True,
               "grafana_dashboards": len(dashboards)})


if __name__ == "__main__":
    mode, location, *args = sys.argv[1:]
    output = Path(location)
    if mode in {"resolve", "resolve-application"}:
        resolve(output, sys.stdin.buffer.read(), Path(args[0]), application_only=mode == "resolve-application")
    elif mode == "verify":
        verify(output, Path(args[0]), args[1:])
    elif mode == "telemetry":
        telemetry(output, Path(args[0]), args[1:])
    else:
        raise SystemExit(f"Unknown mode: {mode}")
