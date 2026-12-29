"""Private functional qualification of the Grafana slim candidate."""
import json
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
from urllib.parse import urlencode

from stack import command, inspect

RETAINED = {"canvas", "loki", "prometheus", "tempo"}
OMITTED = {
    "cloudwatch", "elasticsearch", "grafana-azure-monitor-datasource",
    "grafana-postgresql-datasource", "grafana-pyroscope-datasource", "influxdb",
    "jaeger", "mssql", "mysql", "opentsdb", "stackdriver", "zipkin",
}
DATASOURCES = {"alertmanager", "loki", "prometheus", "tempo"}

# Vendor fixtures provide real, isolated protocols. Their scan status is not a
# substitute for qualification of the release-stack candidates.
FIXTURES = {
    "loki": "grafana/loki@sha256:a553c31d41ebd82bc676c87835bbfd6d7625b5382d1884fe124fc81de01c3461",
    "tempo": "grafana/tempo@sha256:8f655ca7fbf0ce41c32e5a268cbe4daef123ec66b8f69804e862591c0e3cd499",
    "prometheus": "prom/prometheus@sha256:488a1fc66cd803b15e2dd4b05d501aa36bb29a6cc933be7ade483576968dc4b8",
    "alertmanager": "prom/alertmanager@sha256:9c6c44a21180ab1aad3e3dd94a868ff0ac1870304414593d14bca5066eecf77d",
}


def wait(description, check):
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        try:
            if value := check():
                return value
        except (ValueError, KeyError, subprocess.CalledProcessError):
            pass
        time.sleep(2)
    raise RuntimeError(f"Timed out checking {description}")


def run_grafana(identity):
    prefix = "teamai-slim-probe-" + secrets.token_hex(6)
    network = prefix
    grafana = prefix + "-grafana"
    volumes = {name: prefix + "-" + name for name in ("grafana-data", "tempo-data")}
    root = Path("observability").resolve()
    for reference in FIXTURES.values():
        command("docker", "pull", "--platform", "linux/amd64", reference)
    fixture_ids = {name: inspect(ref)["config_id"] for name, ref in FIXTURES.items()}

    def start(name, image, options, *args):
        return command("docker", "run", "-d", "--pull", "never", "--name", prefix + "-" + name,
                       "--network", network, "--network-alias", name, *options, image, *args)

    def bind(source, destination):
        return ["--mount", f"type=bind,source={source},target={destination},readonly"]

    def volume(name, destination):
        return ["--mount", f"type=volume,source={volumes[name]},target={destination}"]

    def call(url, payload=None, authenticated=False, method="GET"):
        args = ["curl", "-fsS", "--max-time", "8", "--request", method]
        if payload is not None:
            args += ["-H", "Content-Type: application/json", "--data-binary", "@-"]
        if authenticated:
            argv = ["sh", "-ec", 'exec "$@" --user "admin:$(cat /run/secrets/grafana-password)"', "sh", *args, url]
        else:
            argv = [*args, url]
        body = json.dumps(payload).encode() if payload is not None else None
        return subprocess.run(["docker", "exec", "-i", grafana, *argv], input=body,
                              capture_output=True, check=True).stdout

    def grafana_api(path, payload=None, method="GET"):
        return json.loads(call("http://127.0.0.1:3000/api/" + path, payload, True, method))

    def proxy(source, path):
        return f"datasources/proxy/uid/teamai-{source}/{path}"

    def start_grafana(password_file):
        start("grafana", identity, [
            *bind(password_file, "/run/secrets/grafana-password"),
            *bind(root / "grafana/provisioning", "/etc/grafana/provisioning"),
            *bind(root / "grafana/dashboards", "/etc/grafana/dashboards"),
            *volume("grafana-data", "/var/lib/grafana"),
            "-e", "GF_SECURITY_ADMIN_PASSWORD__FILE=/run/secrets/grafana-password",
            "-e", "GF_AUTH_ANONYMOUS_ENABLED=false",
            "-e", "GF_USERS_ALLOW_SIGN_UP=false",
            "-e", "GF_ANALYTICS_REPORTING_ENABLED=false",
            "-e", "GF_ANALYTICS_CHECK_FOR_UPDATES=false",
        ])
        wait("Grafana database readiness", lambda: grafana_api("health")["database"] == "ok")
        assert grafana_api("user")["login"] == "admin"
        assert not command("docker", "port", grafana).strip(), "Grafana unexpectedly publishes a port"

    try:
        command("docker", "network", "create", "--internal", network)
        assert command("docker", "network", "inspect", "-f", "{{.Internal}}", network).strip() == b"true"
        for name in volumes.values():
            command("docker", "volume", "create", name)
        with tempfile.TemporaryDirectory() as work:
            work = Path(work)
            auth = work / "grafana-password"
            auth.write_text(secrets.token_urlsafe(24), encoding="utf-8")
            # The disposable container's UID needs to read its own fixture password.
            subprocess.run(["sudo", "chown", "472:0", str(auth)], check=True)
            subprocess.run(["sudo", "chmod", "0400", str(auth)], check=True)
            token = work / "metrics-token"
            token.write_text(secrets.token_hex(16), encoding="utf-8")
            token.chmod(0o644)
            start("alertmanager", fixture_ids["alertmanager"],
                  bind(root / "alertmanager.yml", "/etc/alertmanager/alertmanager.yml"))
            start("prometheus", fixture_ids["prometheus"], [
                *bind(root / "prometheus", "/etc/prometheus"),
                *bind(token, "/run/secrets/metrics-token"),
            ])
            start("loki", fixture_ids["loki"], bind(root / "loki.yml", "/etc/loki/config.yml"),
                  "-config.file=/etc/loki/config.yml")
            start("tempo", fixture_ids["tempo"], [
                *bind(root / "tempo.yml", "/etc/tempo/config.yml"), *volume("tempo-data", "/var/tempo"),
            ], "-config.file=/etc/tempo/config.yml")
            start_grafana(auth)

            catalogs = {p["id"]: p for p in grafana_api("plugins")}
            for plugin in RETAINED:
                assert catalogs[plugin]["signature"] in {"valid", "internal"}, (plugin, catalogs[plugin]["signature"])
            assert DATASOURCES <= catalogs.keys()
            assert not OMITTED.intersection(catalogs), "An omitted plugin was registered"
            sources = {i["uid"]: i["type"] for i in grafana_api("datasources")}
            assert sources == {"teamai-" + name: name for name in DATASOURCES}
            expected_dashboards = {board["uid"]: board for f in (root / "grafana/dashboards").glob("*.json")
                                   if (board := json.loads(f.read_text()))}
            dashboards = {i["uid"] for i in grafana_api("search?type=dash-db")}
            assert len(expected_dashboards) == 5 and expected_dashboards.keys() <= dashboards
            for uid, expected in expected_dashboards.items():
                assert [panel["id"] for panel in grafana_api("dashboards/uid/" + uid)["dashboard"]["panels"]] == [
                    panel["id"] for panel in expected["panels"]]

            query = urlencode({"query": 'up{job="backend"}'})
            wait("Grafana Prometheus metrics query",
                 lambda: grafana_api(proxy("prometheus", "api/v1/query?" + query))["data"]["result"])
            trace, span = secrets.token_hex(16), secrets.token_hex(8)
            now = time.time_ns()
            span_name = "teamai-slim-" + span
            trace_payload = {"resourceSpans": [{"resource": {"attributes": []}, "scopeSpans": [{"spans": [{
                "traceId": trace, "spanId": span, "name": span_name, "kind": 1,
                "startTimeUnixNano": str(now - 10000000), "endTimeUnixNano": str(now),
            }]}]}]}
            log_payload = {"streams": [{"stream": {"service": "teamai-slim"}, "values": [[str(now), trace]]}]}
            wait("Tempo fixture readiness", lambda: call("http://tempo:3200/ready"))
            wait("Loki fixture readiness", lambda: call("http://loki:3100/ready"))
            call("http://tempo:4318/v1/traces", trace_payload, method="POST")
            call("http://loki:3100/loki/api/v1/push", log_payload, method="POST")
            logs = urlencode({"query": '{service="teamai-slim"} |= "' + trace + '"'})
            wait("correlated log through Grafana", lambda: any(
                trace == line for stream in grafana_api(proxy("loki", "loki/api/v1/query_range?" + logs))["data"]["result"]
                for _, line in stream["values"]))
            def trace_is_visible():
                return span_name in json.dumps(grafana_api(proxy("tempo", "api/traces/" + trace)))
            wait("trace query through Grafana", trace_is_visible)
            wait("Prometheus alert delivery through Grafana's Alertmanager datasource", lambda: any(
                row["labels"].get("alertname") == "BackendUnavailable"
                for row in grafana_api(proxy("alertmanager", "api/v2/alerts"))))

            grafana_api("user/preferences", {"theme": "light"}, method="PUT")
            command("docker", "stop", "-t", "45", grafana)
            command("docker", "rm", grafana)
            start_grafana(auth)
            assert grafana_api("user/preferences")["theme"] == "light"
            assert {i["uid"]: i["type"] for i in grafana_api("datasources")} == sources
            command("docker", "restart", "-t", "45", prefix + "-tempo")
            wait("trace query after Tempo restart", trace_is_visible)
            return {"offline_internal_network": True, "admin_authentication": True, "dashboard_uids": sorted(dashboards),
                    "registered_datasources": sorted(DATASOURCES), "vendor_signature_status": {
                        p: catalogs[p]["signature"] for p in sorted(RETAINED)},
                    "metrics_query": True, "log_trace_correlation": True, "trace_recovered": True,
                    "alert_delivery": True, "grafana_preference_recovered": True, "fixture_image_config_ids": fixture_ids}
    finally:
        subprocess.run(["docker", "rm", "-fv", *[prefix + "-" + name for name in (*FIXTURES, "grafana")]],
                       check=False, capture_output=True)
        for name in volumes.values():
            subprocess.run(["docker", "volume", "rm", name], check=False, capture_output=True)
        subprocess.run(["docker", "network", "rm", network], check=False, capture_output=True)
