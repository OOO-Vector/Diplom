"""Fetch only the pinned NLI files into the deployment cache."""
from pathlib import Path

from huggingface_hub import snapshot_download
from model_identity import NLI_CHECKSUMS, NLI_REPO, NLI_REVISION
from runtime import verify_nli_snapshot


if __name__ == "__main__":
    snapshot = Path(snapshot_download(NLI_REPO, revision=NLI_REVISION, allow_patterns=list(NLI_CHECKSUMS)))
    verify_nli_snapshot(snapshot)
    print(f"Verified NLI weights and configuration at {NLI_REPO}@{NLI_REVISION}")
