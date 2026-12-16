"""Prepare and check a bounded, vendor-signed Wolfi APK snapshot."""

import argparse
import base64
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tarfile
import tempfile
from urllib.request import urlopen
import zlib

HERE = Path(__file__).resolve().parent
KEY = HERE / 'keys/wolfi-signing.rsa.pub'
WOLFI_TRUST_ROOT_FINGERPRINT = 'f0031424cf46f7db780ce63a45f0fd6aa6f85f601e6bb3b7a91fe3d4d5b7d2cc'
REPOSITORY = 'https://packages.wolfi.dev/os/x86_64'
LOCK = json.loads((HERE / 'apk-lock.json').read_bytes())


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def gzip_member(data):
    decoder = zlib.decompressobj(31)
    payload = decoder.decompress(data)
    require(decoder.eof, 'Incomplete gzip member')
    return payload, decoder.unused_data


def member(data, name):
    with tarfile.open(fileobj=io.BytesIO(data), mode='r:') as tar:
        return tar.extractfile(name).read()


def records(text):
    return [dict(line.split(':', 1) for line in paragraph.splitlines() if ':' in line)
            for paragraph in text.split('\n\n') if paragraph.strip()]


def identity(value):
    require(value.startswith('Q1'), 'Expected an APK v2 control checksum')
    decoded = base64.b64decode(value[2:], validate=True)
    require(len(decoded) == 20, 'Expected SHA-1 in the APK v2 control checksum')
    return decoded.hex()


def verify_index(compressed):
    require(sha256(KEY.read_bytes()) == WOLFI_TRUST_ROOT_FINGERPRINT, 'Wolfi trust key fingerprint differs')
    signed_header, signed_index = gzip_member(compressed)
    signature = member(signed_header, '.SIGN.RSA256.wolfi-signing.rsa.pub')
    with tempfile.TemporaryDirectory() as work:
        data = Path(work) / 'data'
        sig = Path(work) / 'signature'
        data.write_bytes(signed_index)
        sig.write_bytes(signature)
        subprocess.run(['openssl', 'dgst', '-sha256', '-verify', str(KEY),
                        '-signature', str(sig), str(data)], check=True)
    index, tail = gzip_member(signed_index)
    require(not tail, 'Unexpected data after signed APKINDEX')
    return records(member(index, 'APKINDEX').decode())


def verified_apk(data, spec):
    require(sha256(data) == spec['archiveSha256'], 'Locked archive SHA-256 differs')
    control, payload = gzip_member(data)
    # Some APKs contain an optional signature member. Repository trust here
    # comes from the signed index and its checksum of the APK control stream.
    with tarfile.open(fileobj=io.BytesIO(control), mode='r:') as tar:
        signed = any(name.startswith('.SIGN.') for name in tar.getnames())
    if signed:
        data = payload
        control, payload = gzip_member(data)
    require(hashlib.sha1(data[:len(data) - len(payload)]).hexdigest() == spec['identity'],
            'APK control stream differs from the signed index')
    meta = dict(line.split(' = ', 1) for line in member(control, '.PKGINFO').decode().splitlines()
                if ' = ' in line)
    require(sha256(payload) == meta['datahash'], 'APK content differs from authenticated datahash')
    return meta, control


def download(url, limit):
    with urlopen(url, timeout=45) as response:
        data = response.read(limit + 1)
    require(len(data) <= limit, f'APK archive exceeds expected bound: {url}')
    return data


def prepare(snapshot, archived):
    packages = snapshot / 'x86_64'
    packages.mkdir(parents=True, exist_ok=True)
    source = archived / 'x86_64' if archived else None

    def get(name, limit):
        data = (source / name).read_bytes() if source else download(f'{REPOSITORY}/{name}', limit)
        require(len(data) <= limit, f'Archived APK input exceeds expected bound: {name}')
        return data

    index = get('APKINDEX.tar.gz', 24 * 1024 * 1024)
    entries = {(row['P'], row['V']): row for row in verify_index(index)}
    selected = {}
    for name, spec in LOCK.items():
        if 'archiveSha256' not in spec:
            continue
        version = spec['version']
        entry = entries.get((name, version))
        require(entry is not None, f'Signed index no longer supplies {name}={version}; restore a verified snapshot')
        require(identity(entry['C']) == spec['identity'] and entry['o'] == spec['origin'],
                f'Signed index identity differs for {name}={version}')
        filename = f'{name}-{version}.apk'
        data = get(filename, 24 * 1024 * 1024)
        meta, _ = verified_apk(data, spec)
        require((meta['pkgname'], meta['pkgver'], meta['origin'], meta['arch'], meta['commit'])
                == (name, version, spec['origin'], 'x86_64', entry['c']), f'APK metadata differs for {name}')
        (packages / filename).write_bytes(data)
        selected[name] = {**spec, 'repositoryCommit': meta['commit'], 'architecture': meta['arch']}
    (packages / 'APKINDEX.tar.gz').write_bytes(index)
    (snapshot / 'world').write_text(''.join(f'{name}={spec["version"]}\n' for name, spec in selected.items()))
    return {'signedIndexSha256': sha256(index), 'trustedKeySha256': WOLFI_TRUST_ROOT_FINGERPRINT, 'packages': selected}


def verify_installed(inventory):
    installed = {}
    for row in records(inventory.read_text()):
        name = row['P']
        require(name not in installed, f'Duplicate installed APK package {name}')
        installed[name] = {'version': row['V'], 'origin': row['o'], 'identity': identity(row['C'])}
    expected = {name: {key: value for key, value in item.items() if key != 'archiveSha256'}
                for name, item in LOCK.items()}
    require(installed == expected, f'Installed packages differ from lock: '
            f'{sorted(name for name in installed.keys() | expected.keys() if installed.get(name) != expected.get(name))}')
    print(f'Verified {len(installed)} installed APK identities')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('snapshot', type=Path)
    parser.add_argument('--archived', type=Path)
    parser.add_argument('--installed', type=Path)
    args = parser.parse_args()
    if args.installed:
        verify_installed(args.installed)
    else:
        evidence = prepare(args.snapshot, args.archived)
        (args.snapshot / 'provenance.json').write_text(json.dumps(evidence, indent=2) + '\n')


if __name__ == '__main__':
    main()
