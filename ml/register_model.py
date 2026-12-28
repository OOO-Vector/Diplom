"""Activate the frozen model only after checking readiness inside Compose."""
import argparse
import json
from pathlib import Path
import subprocess

from model_identity import MODEL


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project-name", help="Isolate registration to the named Compose project")
    parser.add_argument("--env-file", help="Compose environment file")
    args = parser.parse_args()
    root = Path(__file__).resolve().parent
    compose = ["docker", "compose", "--profile", "ml"]
    if args.env_file:
        compose.extend(["--env-file", args.env_file])
    if args.project_name:
        compose.extend(["--project-name", args.project_name])
    probe = ("from urllib.request import urlopen; "
             "print(urlopen('http://127.0.0.1:8000/ready',timeout=5).read(8192).decode())")
    ready = subprocess.run(compose + ["exec", "-T", "ml-inference", "python", "-c", probe],
                           cwd=root.parent, check=True, stdout=subprocess.PIPE, timeout=30)
    if json.loads(ready.stdout) != MODEL:
        raise SystemExit("Private service readiness did not match the reviewed model identity")
    subprocess.run(compose + ["exec", "-T", "postgres", "psql", "-X", "-U", "team_ai_admin", "-d", "team_ai_db",
                              "-v", "ready_bundle=" + MODEL["bundleSha256"]],
                   input=(root / "register-exp15.sql").read_bytes(), cwd=root.parent, check=True, timeout=30)


if __name__ == "__main__":
    main()
