"""Exercise the normal shared-library interfaces with disposable data."""

import ctypes
import json
from pathlib import Path
import sqlite3
import stat
import subprocess
from tempfile import TemporaryDirectory

with sqlite3.connect(":memory:") as database:
    flags = {row[0] for row in database.execute("PRAGMA compile_options")}
    assert {"ENABLE_FTS5", "ENABLE_SESSION"} <= flags
    database.execute("CREATE VIRTUAL TABLE documents USING fts5(title)")
    database.execute("INSERT INTO documents VALUES (?)", ("campus reservation",))
    assert database.execute("SELECT title FROM documents WHERE documents MATCH ?", ("campus",)).fetchone() == (
        "campus reservation",
    )

sqlite = ctypes.CDLL("libsqlite3.so.0")
sqlite.sqlite3_libversion.restype = ctypes.c_char_p
assert sqlite.sqlite3_libversion().decode() == sqlite3.sqlite_version
sqlite.sqlite3_open.argtypes = [ctypes.c_char_p, ctypes.POINTER(ctypes.c_void_p)]
sqlite.sqlite3_close.argtypes = [ctypes.c_void_p]
sqlite.sqlite3session_create.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.POINTER(ctypes.c_void_p)]
sqlite.sqlite3session_delete.argtypes = [ctypes.c_void_p]
sqlite.sqlite3session_delete.restype = None
database_pointer, session_pointer = ctypes.c_void_p(), ctypes.c_void_p()
assert sqlite.sqlite3_open(b":memory:", ctypes.byref(database_pointer)) == 0
try:
    assert sqlite.sqlite3session_create(database_pointer, b"main", ctypes.byref(session_pointer)) == 0
    assert session_pointer.value is not None
    sqlite.sqlite3session_delete(session_pointer)
finally:
    assert sqlite.sqlite3_close(database_pointer) == 0

acl = ctypes.CDLL("libacl.so.1", use_errno=True)
acl.acl_get_file.argtypes = [ctypes.c_char_p, ctypes.c_int]
acl.acl_get_file.restype = ctypes.c_void_p
acl.acl_valid.argtypes = [ctypes.c_void_p]
acl.acl_free.argtypes = [ctypes.c_void_p]
with TemporaryDirectory() as temporary:
    root = Path(temporary)
    probe = root / "permissions"
    probe.touch(mode=0o640)
    before = stat.S_IMODE(probe.stat().st_mode)
    acl_pointer = acl.acl_get_file(bytes(probe), 0x8000)  # ACL_TYPE_ACCESS
    assert acl_pointer, ctypes.get_errno()
    try:
        assert acl.acl_valid(acl_pointer) == 0
    finally:
        assert acl.acl_free(acl_pointer) == 0
    assert before == stat.S_IMODE(probe.stat().st_mode) == 0o640
    # Debian #1141146 concerns rebuilding tar with the new ACL headers. Exercise
    # the already packaged Trixie client against the runtime library as well.
    archive = root / "permissions.tar"
    restored = root / "restored"
    restored.mkdir()
    subprocess.run(["tar", "--acls", "-cf", archive, "-C", root, probe.name], check=True)
    subprocess.run(["tar", "--acls", "-xf", archive, "-C", restored], check=True)
    assert stat.S_IMODE((restored / probe.name).stat().st_mode) == before

target = subprocess.check_output(["findmnt", "--noheadings", "--output", "TARGET", "--target", "/app"], text=True)
assert target.strip() == "/"
maps = Path("/proc/self/maps").read_text().splitlines()
new_acl_exports = ("acl_get_file_at", "acl_set_file_at", "acl_extended_file_at", "acl_delete_def_file_at")
available_acl_exports = [name for name in new_acl_exports if hasattr(acl, name)]
if Path("/usr/share/teamai-native").exists():
    assert available_acl_exports == list(new_acl_exports)
print(json.dumps({
    "pythonSQLiteVersion": sqlite3.sqlite_version,
    "sqliteCompileOptions": sorted(flags),
    "sqliteMappings": sorted({line.split()[-1] for line in maps if "libsqlite3.so" in line}),
    "aclMappings": sorted({line.split()[-1] for line in maps if "libacl.so" in line}),
    "fts5Query": "passed", "sessionCreate": "passed", "aclReadAndMode": "passed", "findmnt": "passed",
    "aclTarRoundtrip": "passed", "availableAclAtExports": available_acl_exports,
}, indent=2, sort_keys=True))
