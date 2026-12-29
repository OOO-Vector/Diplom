"""Compare existing Debian ELF SONAMEs and dynamic symbol versions."""

import json
from pathlib import Path
import re
import sys


# These names were exported by the Debian 3.46.1 build but declared only in
# sqliteInt.h, vdbe.h or vdbeInt.h. Keep every other old symbol in the check.
SQLITE_PRIVATE_EXPORTS = {
    (name, "Base", "DF", "") for name in (
        "sqlite3IsBinary", "sqlite3JsonTableFunctions", "sqlite3ResultStrAccum",
        "sqlite3TriggerStepSrc", "sqlite3VdbeAddOp4Dup8", "sqlite3VdbeCheckFk", "sqlite3VdbeSetVarmask",
    )
} | {("sqlite3OpcodeProperty", "Base", "DO", "00000000000000be")}


def soname(stem):
    return re.search(r"\(SONAME\).*\[(.*?)\]", stem.with_suffix(stem.suffix + ".dynamic").read_text())[1]


def exports(path):
    pattern = re.compile(r"^[0-9a-f]+\s+([gw])\s*(\w*)\s+(\S+)\s+([0-9a-f]+)\s+(\S+)\s+(\S+)$")
    found = set()
    for line in path.read_text().splitlines():
        symbol = pattern.match(line)
        if symbol and symbol[3] not in {"*UND*", "*ABS*"}:
            found.add((symbol[6], symbol[5], symbol[2], symbol[4] if symbol[2] == "DO" else ""))
    return found


baseline, candidate = map(Path, sys.argv[1:])
results = {}
for path in sorted(baseline.glob("*.exports")):
    new_path = candidate / path.name
    old_symbols, new_symbols = exports(path), exports(new_path)
    assert old_symbols and new_symbols, path.name
    missing = old_symbols - new_symbols
    private = missing & SQLITE_PRIVATE_EXPORTS if path.stem == "libsqlite3.so.0" else set()
    results[path.stem] = {"baselineExports": len(old_symbols), "candidateExports": len(new_symbols),
                          "sameSONAME": soname(path.with_suffix("")) == soname(new_path.with_suffix("")),
                          "verifiedPrivateExportChanges": sorted(private),
                          "missingOrChangedExports": sorted(missing - private)}

assert len(results) == 7
print(json.dumps(results, indent=2, sort_keys=True))
raise SystemExit(0 if all(row["sameSONAME"] and not row["missingOrChangedExports"] for row in results.values()) else 1)
