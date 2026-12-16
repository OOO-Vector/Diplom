"""Check authenticated Melange recipes and upstream fixes for ncurses and SQLite."""

import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile

from apk_snapshot import LOCK, download, member, require, verified_apk

NCURSES_COMMIT = '4963a38f4099aa29f2c0d199e4b21c869aa6eecf'
SQLITE_ARCHIVE = '253298b330bb5c78035db3334610b7aad3f03f92f6079a667ab22d58e3c91a8f'
SQLITE_PATCHES = {
    'CVE-2026-119373': ('e1c9934f9f11a499029abb020ea715a08970da80',),
    'CVE-2026-119374': ('d9de6eedbe918c074c7556400fa21df5960704d9',
                        '68c0da6f66f6468aae09f7976ecf95cdeebca4e6'),
    'CVE-2026-119379': ('64459c87cc702d600704fb77ee40ca1782398a52',),
}


def recipe(snapshot, name):
    spec = LOCK[name]
    path = snapshot / 'x86_64' / f'{name}-{spec["version"]}.apk'
    _, control = verified_apk(path.read_bytes(), spec)
    return member(control, '.melange.yaml').decode(), member(control, '.source.sha256').decode()


def field(text, name):
    match = re.search(rf'^\s*{re.escape(name)}:\s*([^\n#]+)', text, re.MULTILINE)
    require(match is not None, f'Missing {name} in the authenticated recipe')
    return match.group(1).strip().strip('\"\'')


def main(snapshot, output, image):
    ncurses, ncurses_sources = recipe(snapshot, 'ncurses')
    ncurses_repo = 'https://github.com/ThomasDickey/ncurses-snapshots'
    require(field(ncurses, 'repository') == ncurses_repo and field(ncurses, 'expected-commit') == NCURSES_COMMIT
            and f'upstream/git:{NCURSES_COMMIT}.commit' in ncurses_sources, 'Unexpected ncurses source provenance')
    news = download(f'https://raw.githubusercontent.com/ThomasDickey/ncurses-snapshots/{NCURSES_COMMIT}/NEWS',
                    2 * 1024 * 1024).decode()
    entry = re.search(r'(?ms)^20251213\s*\n(.*?)(?=^\d{8}\s*$|\Z)', news)
    require(entry is not None and 'limit-check in infocmp -i option' in entry.group(1),
            'Pinned ncurses source does not record the infocmp fix')

    sqlite, sqlite_sources = recipe(snapshot, 'sqlite-libs')
    uri = 'https://www.sqlite.org/2026/sqlite-src-3550000.zip'
    require(field(sqlite, 'uri') == uri and field(sqlite, 'expected-sha256') == SQLITE_ARCHIVE
            and f'upstream/sha256:{SQLITE_ARCHIVE}' in sqlite_sources, 'Unexpected SQLite source provenance')
    require(hashlib.sha256(download(uri, 24 * 1024 * 1024)).hexdigest() == SQLITE_ARCHIVE,
            'Official SQLite archive checksum differs')
    with tempfile.TemporaryDirectory() as work:
        # A non-shallow partial clone retains ancestry without downloading source trees.
        subprocess.run(['git', 'clone', '--filter=tree:0', '--no-checkout', '--single-branch',
                        '--branch', 'version-3.55.0', 'https://github.com/sqlite/sqlite.git', work],
                       check=True, timeout=180)
        for patches in SQLITE_PATCHES.values():
            for patch in patches:
                subprocess.run(['git', 'merge-base', '--is-ancestor', patch, 'HEAD'], cwd=work,
                               check=True, timeout=30)
        release = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=work, text=True).strip()
    result = {'configDigest': image, 'ncurses': {'version': LOCK['ncurses']['version'],
              'sourceCommit': NCURSES_COMMIT, 'verifiedFix': 'CVE-2025-69720'},
              'sqlite': {'version': LOCK['sqlite-libs']['version'], 'archiveSha256': SQLITE_ARCHIVE,
                         'releaseCommit': release, 'verifiedUpstreamPatches': SQLITE_PATCHES}}
    output.write_text(json.dumps(result, indent=2) + '\n')


if __name__ == '__main__':
    main(Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3])
