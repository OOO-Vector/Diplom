"""Assert the fully merged production Compose model is safe for Wolfi."""

import json
from pathlib import Path
import sys


def main(path):
    model = json.loads(Path(path).read_text())
    service = model["services"]["ml-inference"]
    expected = "ghcr.io/ooo-vector/diplom/ml-inference-wolfi:qualification"
    assert service.get("image") == expected, service.get("image")
    assert not service.get("build"), "Wolfi production service must not build locally"
    assert not service.get("volumes"), "A bind mount must not shadow the embedded NLI cache"
    assert service.get("profiles") == ["ml"], service.get("profiles")
    assert service.get("read_only") is True, "Production root filesystem must remain read-only"
    assert service.get("cap_drop") == ["ALL"], service.get("cap_drop")
    assert service.get("security_opt") == ["no-new-privileges:true"], service.get("security_opt")
    print("Wolfi Compose integration: PASS (immutable image, embedded NLI cache, production hardening)")


if __name__ == "__main__":
    main(sys.argv[1])
