"""Validate exact-image evidence separately from public deployment policy."""
import argparse
import hashlib
import json
import re
import sys
import subprocess
import tarfile
from datetime import datetime, timezone
from pathlib import Path

COMPONENTS = ('backend', 'frontend', 'postgres', 'ml-inference')
SEVERITIES = ('CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'UNKNOWN')
DIGEST = re.compile(r'sha256:[0-9a-f]{64}')


def sha256(data):
    return 'sha256:' + hashlib.sha256(data).hexdigest()


def timestamp(value):
    parsed = datetime.fromisoformat(value.replace('Z', '+00:00'))
    if parsed.tzinfo is None:
        raise ValueError('Evidence timestamps must include a timezone')
    return parsed


def record(directory, component, archive, reference, revision):
    """Record identity from saved bytes, not from an unrelated image tag."""
    if component not in COMPONENTS or not re.fullmatch(r'[0-9a-f]{40}', revision):
        raise ValueError('Invalid component or source revision')
    if not re.fullmatch(r'.+:candidate-' + revision + r'-[0-9]+-[0-9]+', reference):
        raise ValueError('A source/run/attempt-addressed candidate tag is required')
    with tarfile.open(archive) as image:
        manifests = json.load(image.extractfile('manifest.json'))
        if len(manifests) != 1 or manifests[0].get('RepoTags') != [reference]:
            raise ValueError('Expected one exact candidate tag in the image archive')
        raw_config = image.extractfile(manifests[0]['Config']).read()
        config = json.loads(raw_config)
    labels = config.get('config', {}).get('Labels', {})
    if labels.get('io.teamai.release.status') != 'candidate' or labels.get('org.opencontainers.image.revision') != revision:
        raise ValueError('Candidate status/source labels missing or mismatched')
    with archive.open('rb') as stream:
        archive_digest = 'sha256:' + hashlib.file_digest(stream, 'sha256').hexdigest()
    local_id = json.loads(subprocess.check_output(['docker', 'image', 'inspect', reference]))[0]['Id']
    identity = {'status': 'candidate', 'reference': reference, 'source_revision': revision, 'local_image_id': local_id,
                'config_digest': sha256(raw_config), 'diff_ids': config['rootfs']['diff_ids'],
                'archive_digest': archive_digest, 'recorded_at': datetime.now(timezone.utc).isoformat()}
    (directory / f'{component}.image.json').write_text(json.dumps(identity, indent=2) + '\n', encoding='utf-8')


def scan_result(component, raw, identity, scanner):
    report = json.loads(raw)
    database = scanner['VulnerabilityDB']
    if not scanner.get('Version') or database.get('Version') != 2:
        raise ValueError('Scanner/database evidence is incomplete')
    updated, next_update = timestamp(database['UpdatedAt']), timestamp(database['NextUpdate'])
    metadata = report.get('Metadata', {})
    scanned = timestamp(report['CreatedAt'])
    if (report.get('SchemaVersion') != 2 or report.get('ArtifactType') != 'container_image'
            or metadata.get('ImageID') != identity['config_digest']
            or not identity.get('diff_ids') or metadata.get('DiffIDs') != identity['diff_ids']
            or not metadata.get('OS', {}).get('Family')
            or scanned < timestamp(identity['recorded_at']) or not updated <= scanned <= next_update):
        raise ValueError(f'Mismatched, stale or incomplete image scan: {component}')
    targets = report.get('Results')
    if not isinstance(targets, list) or not any(r.get('Class') == 'os-pkgs' for r in targets):
        raise ValueError(f'Missing OS scan: {component}')
    counts = dict.fromkeys(SEVERITIES, 0)
    for target in targets:
        if not target.get('Target') or not isinstance(target.get('Packages'), list) or not target['Packages']:
            raise ValueError(f'Missing complete package inventory: {component}')
        vulnerabilities = target.get('Vulnerabilities', [])
        if not isinstance(vulnerabilities, list):
            raise ValueError(f'Invalid vulnerability inventory: {component}')
        for vulnerability in vulnerabilities:
            if not vulnerability.get('VulnerabilityID') or vulnerability.get('Severity') not in SEVERITIES:
                raise ValueError(f'Malformed vulnerability: {component}')
            counts[vulnerability['Severity']] += 1
    return {**identity, 'report_digest': sha256(raw), 'counts': counts,
                          'os_end_of_support': metadata['OS'].get('EOSL', False)}


def assess(directory):
    scanner = json.loads((directory / 'trivy-version.json').read_text(encoding='utf-8-sig'))
    results = {}
    revisions = set()
    for component in COMPONENTS:
        raw = (directory / f'{component}.json').read_bytes()
        identity = json.loads((directory / f'{component}.image.json').read_text(encoding='utf-8'))
        revision = identity['source_revision']
        if (identity.get('status') != 'candidate' or not re.fullmatch(r'[0-9a-f]{40}', revision)
                or not re.fullmatch(r'.+:candidate-' + revision + r'-[0-9]+-[0-9]+', identity['reference'])
                or not DIGEST.fullmatch(identity['config_digest'])
                or not DIGEST.fullmatch(identity['local_image_id'])
                or not DIGEST.fullmatch(identity['archive_digest'])):
            raise ValueError(f'Invalid candidate identity: {component}')
        revisions.add(revision)
        results[component] = scan_result(component, raw, identity, scanner)
    if len(revisions) != 1:
        raise ValueError('Candidate components have different source revisions')
    blocked = public_blocked(results)
    return {'status': 'candidate', 'publication_eligible': True, 'deployment_authorized': False,
            'public_deployment': 'NO-GO' if blocked else 'REQUIRES_APPROVAL',
            'source_revision': revisions.pop(), 'scanner': scanner, 'components': results}


def public_blocked(results):
    return any(r['counts']['CRITICAL'] or r['counts']['HIGH'] or r['os_end_of_support'] for r in results.values())


def check(directory, purpose='public'):
    if purpose not in ('candidate', 'public'):
        raise ValueError('Unknown release purpose')
    assessment = assess(directory)
    (directory / 'candidate-assessment.json').write_text(json.dumps(assessment, indent=2) + '\n', encoding='utf-8')
    for component, result in assessment['components'].items():
        print(f"{component}: {result['counts']}")
    print(f"Candidate evidence complete. Public deployment: {assessment['public_deployment']}; deployment_authorized=false")
    if purpose == 'public':
        if datetime.now(timezone.utc) > timestamp(assessment['scanner']['VulnerabilityDB']['NextUpdate']):
            raise ValueError('Refresh vulnerability evidence before public deployment review')
        return int(assessment['public_deployment'] == 'NO-GO')
    return 0


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--purpose', choices=('candidate', 'public'), default='public')
    parser.add_argument('--record', choices=COMPONENTS)
    parser.add_argument('--archive', type=Path)
    parser.add_argument('--reference')
    parser.add_argument('--revision')
    args = parser.parse_args()
    if args.record:
        record(args.directory, args.record, args.archive, args.reference, args.revision)
    else:
        sys.exit(check(args.directory, args.purpose))
