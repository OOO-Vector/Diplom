"""Exercise browser-origin authentication and SSE through the disposable TLS ingress."""
import hashlib
import hmac
import json
import os
import secrets
import ssl
import sys
from uuid import uuid4
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit
from urllib.request import Request, urlopen

base, ca = sys.argv[1:]
context = ssl.create_default_context(cafile=ca)
origin = base


def call(path, headers=None, data=None):
    headers = dict(headers or {})
    body = None
    if isinstance(data, bytes):
        body = data
    elif data is not None:
        headers["Content-Type"] = "application/json"
        body = json.dumps(data).encode()
    return urlopen(Request(base + path, data=body, headers=headers), context=context, timeout=15)


def auth(action, data):
    with call("/api/v1/auth/csrf", {"Origin": origin}) as response:
        csrf = json.load(response)
        cookie = next(v.split(";", 1)[0] for v in response.headers.get_all("Set-Cookie")
                      if v.startswith("csrf_token="))
    with call("/api/v1/auth/" + action, {
        "Origin": origin, "Cookie": cookie, csrf["headerName"]: csrf["token"],
    }, data) as response:
        assert response.status in (200, 201)
        return json.load(response)


identity = {"email": f"deploy-{secrets.token_hex(8)}@example.test", "password": secrets.token_hex(24)}
auth("register", {**identity, "displayName": "Deployment Smoke"})
token = auth("login", identity)["accessToken"]
headers = {"Authorization": f"Bearer {token}"}
with call("/api/v1/projects", headers, {"name": "Deployment Restore Probe"}) as response:
    project_id = json.load(response)["id"]
with call(f"/api/v1/projects/{project_id}/analytics/events?from=2026-01-01T00:00:00Z&to=2026-12-31T00:00:00Z",
          {**headers, "Accept": "text/event-stream"}) as response:
    assert response.headers.get_content_type() == "text/event-stream"
    for _ in range(12):
        line = response.readline().rstrip()
        if line == b"event:snapshot" or line == b"event: snapshot":
            break
    else:
        raise RuntimeError("The gateway did not stream an analytics snapshot")
with call(f"/api/v1/projects/{project_id}/github/authorizations", headers, {
    "intent": "connect", "installationId": "900001", "repositoryId": "800001",
}) as response:
    authorization = urlsplit(json.load(response)["authorizationUrl"])
    assert authorization.scheme == "https"
    assert authorization.hostname == "github.com"
    assert parse_qs(authorization.query)["redirect_uri"] == [base + "/github/callback"]
with call("/github/callback") as response:
    assert response.status == 200 and '<div id="root"' in response.read().decode()
    policy = response.headers["Content-Security-Policy"]
    assert "form-action 'self'" in policy and "script-src 'self'" in policy
    assert "https://api.github.com" in policy
    assert response.headers["Strict-Transport-Security"].startswith("max-age=")
payload = b"{}"
signature = hmac.new(os.environ["GITHUB_WEBHOOK_SECRET"].encode(), payload, hashlib.sha256).hexdigest()
delivery = {"Content-Type": "application/json",
            "X-Hub-Signature-256": "sha256=" + signature,
            "X-GitHub-Delivery": str(uuid4()), "X-GitHub-Event": "ping"}
with call("/api/v1/webhooks/github", delivery, payload) as response:
    assert response.status == 204
print("signed_webhook_through_ingress=passed")

if os.getenv("TEAMAI_EVALUATOR_ENABLED") == "true":
    boundary = "teamai" + secrets.token_hex(16)
    form = (f'--{boundary}\r\nContent-Disposition: form-data; name="title"\r\n\r\nSmoke\r\n'
            f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="smoke.txt"\r\n'
            f'Content-Type: text/plain\r\n\r\nA requirements document.\r\n--{boundary}--\r\n').encode()
    with call(f"/api/v1/projects/{project_id}/specifications", {
        **headers, "Content-Type": f"multipart/form-data; boundary={boundary}",
    }, form) as response:
        specification = json.load(response)["id"]
    try:
        call(f"/api/v1/projects/{project_id}/specifications/{specification}/decompositions",
             {**headers, "Idempotency-Key": secrets.token_hex(16)}, b"")
    except HTTPError as error:
        assert error.code == 403
    else:
        raise AssertionError("An unenrolled operator reached paid submission")
    print("evaluator_unauthorized_admission=blocked")

print("https_auth_project_sse=passed")
print("github_key_mount_and_redirect_wiring=passed")
