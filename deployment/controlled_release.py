"""Prepare and seal exact-image deployment plans. This module cannot deploy."""

import argparse
import copy
from datetime import datetime, timezone
import importlib.util
import json
from pathlib import Path
import re

spec = importlib.util.spec_from_file_location('release_gate', Path(__file__).with_name('check-release-scans.py'))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)

COMPONENTS = gate.COMPONENTS
SERVICES = {'frontend': 'edge', 'backend': 'backend', 'ml-inference': 'ml-inference', 'postgres': 'postgres'}
REPOSITORY = 'OOO-Vector/Diplom'
REVIEWER = 'cherrySunset'
SHA = re.compile(r'[0-9a-f]{40}')
TEST_ARTIFACTS = ('backend', 'frontend', 'ml', 'compose')


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    return json.loads(Path(path).read_bytes())


def write(path, value):
    Path(path).write_text(json.dumps(value, indent=2, sort_keys=True) + '\n', encoding='utf-8', newline='\n')


def file_hash(path):
    return gate.sha256(Path(path).read_bytes())


def validate_image(component, image):
    require(component in COMPONENTS, 'Unknown release component')
    prefix = f'ghcr.io/{REPOSITORY.lower()}/candidates/{component}@'
    reference = image['image']
    require(reference.startswith(prefix) and gate.DIGEST.fullmatch(reference[len(prefix):]),
            f'{component} requires its registered GHCR manifest digest')
    require(SHA.fullmatch(image['source_commit']), 'Invalid component source revision')
    require(gate.DIGEST.fullmatch(image['config_digest']) and image['diff_ids']
            and all(gate.DIGEST.fullmatch(i) for i in image['diff_ids']), 'Invalid image config or layer identity')
    for field in ('sbom_sha256', 'scan_sha256', 'provenance_sha256'):
        require(gate.DIGEST.fullmatch(image[field]), f'Invalid {component} {field}')
    return reference


def validate_stack(stack):
    require(set(stack) == set(COMPONENTS), 'Exactly four component identities are required')
    for component, image in stack.items():
        validate_image(component, image)


def check_compatibility(directory, stack):
    root = Path(directory)
    https = (root / 'core/https.txt').read_text(encoding='utf-8').splitlines()
    summary = (root / 'core/summary.txt').read_text(encoding='utf-8').splitlines()
    inventory = (root / 'core/images.txt').read_text(encoding='utf-8').splitlines()
    order = ('backend', 'frontend', 'postgres', 'ml-inference')
    expected_ids = [stack[name]['config_digest'] for name in order]
    require([line.split()[0] for line in inventory] == expected_ids, 'Compose tested different image bytes')
    require({'https_auth_project_sse=passed', 'signed_webhook_through_ingress=passed',
             'search_console_file_after_recreate=passed'} <= set(https), 'HTTPS or webhook evidence is incomplete')
    restore = next((line.split('=', 1)[1] for line in summary if line.startswith('restored_and_persisted=')), '')
    require(re.fullmatch(r'[1-9][0-9]*\|t\|42\|1', restore) and 'ml_ready_after_restart=passed' in summary,
            'PostgreSQL restore or offline ML proof is incomplete')
    return {'status': 'passed', 'liquibase_changesets': int(restore.split('|')[0]),
            'liquibase_sha256': file_hash(root / 'core/liquibase.csv'),
            'images_sha256': file_hash(root / 'core/images.txt'),
            'https_sha256': file_hash(root / 'core/https.txt'),
            'restore_sha256': file_hash(root / 'core/summary.txt')}


def candidate(evidence, publication_file, compatibility, test_files, source, migration_tree, run, attempt):
    require(SHA.fullmatch(source) and SHA.fullmatch(migration_tree), 'Invalid source or Liquibase tree')
    require(run > 0 and attempt > 0, 'Invalid CI run identity')
    assessment = gate.assess(evidence)
    publication = read(publication_file)
    require(publication['complete'] is True and publication['deployment_authorized'] is False
            and publication['source_revision'] == assessment['source_revision'] == source
            and set(publication['components']) == set(COMPONENTS), 'Incomplete or mismatched publication')
    stack = {}
    for component in COMPONENTS:
        scan, published = assessment['components'][component], publication['components'][component]
        require(all(published.get(key) == value for key, value in scan.items()), 'Published image differs from the scan')
        sbom_path = evidence / f'{component}.sbom.json'
        sbom = read(sbom_path)
        require(sbom.get('bomFormat') == 'CycloneDX' and sbom.get('components'), 'Empty or invalid SBOM')
        image = {'image': published['immutable_reference'], 'source_commit': source,
                 'config_digest': scan['config_digest'], 'diff_ids': scan['diff_ids'],
                 'sbom_sha256': file_hash(sbom_path), 'scan_sha256': scan['report_digest'],
                 'provenance_sha256': file_hash(evidence / f'{component}.provenance.json'),
                 'counts_at_build': scan['counts']}
        validate_image(component, image)
        stack[component] = image
    require(set(test_files) == set(TEST_ARTIFACTS), 'Required quality evidence missing')
    require(all(Path(path).stat().st_size > 0 for path in test_files.values()), 'Empty quality evidence')
    return {'schema': 1, 'kind': 'candidate', 'repository': REPOSITORY,
            'release_id': f'candidate-{run}-{attempt}', 'run_id': run, 'attempt': attempt,
            'source_commit': source, 'components': stack, 'liquibase_tree': migration_tree,
            'public_deployment_at_build': assessment['public_deployment'],
            'compatibility': check_compatibility(compatibility, stack),
            'tests': {role: {'status': 'passed', 'evidence_sha256': file_hash(path)}
                      for role, path in test_files.items()}, 'deployment_authorized': False}


def validate_candidate(data):
    require(data['schema'] == 1 and data['kind'] == 'candidate' and data['repository'] == REPOSITORY
            and data['deployment_authorized'] is False, 'Invalid candidate manifest')
    require(type(data['run_id']) is int and data['run_id'] > 0 and type(data['attempt']) is int and data['attempt'] > 0,
            'Invalid candidate run identity')
    require(SHA.fullmatch(data['source_commit']) and SHA.fullmatch(data['liquibase_tree']), 'Invalid candidate source')
    validate_stack(data['components'])
    require(all(image['source_commit'] == data['source_commit'] for image in data['components'].values()),
            'Mixed source in candidate publication')
    require(data['compatibility']['status'] == 'passed' and set(data['tests']) == set(TEST_ARTIFACTS)
            and all(test['status'] == 'passed' for test in data['tests'].values()), 'Candidate quality evidence incomplete')


def plan(target, baseline, selected, run, dry_run):
    validate_candidate(target)
    if baseline['kind'] == 'candidate':
        validate_candidate(baseline)
        previous, previous_tree = baseline['components'], baseline['liquibase_tree']
    else:
        require(baseline['kind'] == 'deployed' and baseline['repository'] == REPOSITORY
                and baseline['status'] == 'succeeded' and SHA.fullmatch(baseline['liquibase_tree']),
                'Previous manifest must come from a successful deployment or explicit candidate baseline')
        previous, previous_tree = baseline['components'], baseline['liquibase_tree']
        validate_stack(previous)
    require(selected and len(set(selected)) == len(selected) and set(selected) <= set(COMPONENTS),
            'Select one or more distinct release components')
    unchanged_selection = [name for name in selected if previous[name]['image'] == target['components'][name]['image']]
    require(not unchanged_selection, f'Selected components already match baseline: {unchanged_selection}')
    effective = {name: target['components'][name] if name in selected else previous[name] for name in COMPONENTS}
    migration_tree = target['liquibase_tree'] if 'backend' in selected else previous_tree
    blockers = []
    if migration_tree != previous_tree:
        blockers.append('Liquibase tree changed. A separately reviewed database migration is required.')
    if 'postgres' in selected:
        blockers.append('A PostgreSQL image cutover requires a separately reviewed volume and restore procedure.')
    return {'schema': 1, 'kind': 'deployment-plan', 'repository': REPOSITORY, 'release_id': f'release-{run}',
            'run_id': run, 'source_commit': target['source_commit'], 'candidate_release': target['release_id'],
            'baseline_release': baseline['release_id'], 'dry_run': dry_run, 'deployment_authorized': False,
            'selected': sorted(selected), 'preserved': sorted(set(COMPONENTS) - set(selected)),
            'services': [SERVICES[name] for name in sorted(selected)], 'components': effective, 'previous': previous,
            'tests': target['tests'], 'candidate_compatibility': target['compatibility'],
            'database': {'liquibase_tree': migration_tree, 'previous_liquibase_tree': previous_tree,
                         'migration_required': migration_tree != previous_tree, 'volume_changes_allowed': False},
            'blockers': blockers}


def seal(provisional, scans, compatibility):
    result = copy.deepcopy(provisional)
    stack = result['components']
    validate_stack(stack)
    scanner = read(scans / 'trivy-version.json')
    require(gate.timestamp(scanner['VulnerabilityDB']['NextUpdate']) > datetime.now(timezone.utc),
            'Effective-image Trivy database has expired')
    results = {}
    for component, image in stack.items():
        path = scans / f'{component}.json'
        identity = read(scans / f'{component}.image.json')
        require(identity['reference'] == image['image'] and identity['source_revision'] == image['source_commit']
                and identity['config_digest'] == image['config_digest'] and identity['diff_ids'] == image['diff_ids'],
                'Fresh scan evidence differs from the planned image')
        rows = gate.scan_result(component, path.read_bytes(), identity, scanner)
        results[component] = {key: rows[key] for key in ('counts', 'report_digest', 'os_end_of_support')}
        results[component]['critical_high_ids'] = sorted({item['VulnerabilityID']
            for target in read(path)['Results'] for item in target.get('Vulnerabilities', [])
            if item['Severity'] in ('CRITICAL', 'HIGH')})
    result['compatibility'] = check_compatibility(compatibility, stack)
    result['security'] = {'scanner': scanner, 'components': results, 'raw_findings_enforced': True}
    if gate.public_blocked(results):
        result['blockers'].append('An effective image has raw Critical/High findings or an unsupported OS.')
    result['public_deployment'] = 'NO-GO' if result['blockers'] else 'REQUIRES_APPROVAL'
    return result


def verify_plan(data, manifest, expected_hash):
    require(gate.DIGEST.fullmatch(expected_hash) and file_hash(manifest) == expected_hash, 'Manifest hash mismatch')
    require(data['schema'] == 1 and data['kind'] == 'deployment-plan' and data['repository'] == REPOSITORY
            and data['deployment_authorized'] is False and data['dry_run'] is False
            and data['public_deployment'] == 'REQUIRES_APPROVAL' and not data['blockers'], 'Plan cannot deploy')
    validate_stack(data['components'])
    validate_stack(data['previous'])
    actual = sorted(name for name in COMPONENTS if data['components'][name] != data['previous'][name])
    require(actual and actual == data['selected'] and 'postgres' not in actual
            and not data['database']['migration_required'] and not data['database']['volume_changes_allowed']
            and data['database']['liquibase_tree'] == data['database']['previous_liquibase_tree'],
            'Unsafe deployment scope or migration')
    require(data['services'] == [SERVICES[name] for name in actual] and data['compatibility']['status'] == 'passed',
            'Missing verified service scope')
    require(gate.DIGEST.fullmatch(data['compatibility']['liquibase_sha256']), 'Missing exact Liquibase history evidence')
    security = data['security']
    require(security['raw_findings_enforced'] is True and set(security['components']) == set(COMPONENTS)
            and not gate.public_blocked(security['components'])
            and gate.timestamp(security['scanner']['VulnerabilityDB']['NextUpdate']) > datetime.now(timezone.utc),
            'Security evidence is blocked or stale')


def verify_environment(environment, policy):
    require(environment['name'] == 'production' and environment['can_admins_bypass'] is False,
            'Production environment allows a review bypass')
    rules = [rule for rule in environment['protection_rules'] if rule['type'] == 'required_reviewers']
    require(len(rules) == 1 and [(entry['type'], entry['reviewer']['login']) for entry in rules[0]['reviewers']]
            == [('User', REVIEWER)], 'The required production reviewer differs from the project owner')
    require(environment['deployment_branch_policy'] == {'protected_branches': False, 'custom_branch_policies': True}
            and [(rule['type'], rule['name']) for rule in policy['branch_policies']] == [('branch', 'main')],
            'Only the reviewed default branch may deploy')


def verify_approval(environment, reviews):
    states = [review for review in reviews if any(entry['id'] == environment['id'] for entry in review['environments'])]
    require(states and all(review['state'] != 'rejected' for review in states)
            and states[-1]['state'] == 'approved' and states[-1]['user']['login'] == REVIEWER,
            'No valid human approval of this run in the production Environment')


def release_report(data):
    lines = [f'# {data["release_id"]}', '', f'Source commit `{data["source_commit"]}`.',
             f'Public gate **{data["public_deployment"]}**. Dry run `{str(data["dry_run"]).lower()}`.', '',
             '| Component | Scope | Immutable reference | Critical / High / Medium / Low / Unknown |',
             '| --- | --- | --- | --- |']
    for name in COMPONENTS:
        scope = 'Update' if name in data['selected'] else 'Keep'
        image = data['components'][name]['image']
        findings = data['security']['components'][name]
        counts = ' / '.join(str(findings['counts'][severity]) for severity in gate.SEVERITIES)
        lines.append(f'| {name} | {scope} | `{image}` | {counts} |')
    for name, item in data['security']['components'].items():
        if item['critical_high_ids']:
            lines.append(f'\n{name} Critical/High IDs: {", ".join(item["critical_high_ids"])}.')
    lines += ['', f'Candidate checks passed: {", ".join(sorted(data["tests"]))}.',
              f'Effective Compose compatibility: {data["compatibility"]["status"]}.',
              f'Liquibase input changed: `{str(data["database"]["migration_required"]).lower()}`.',
              'Deployment and rollback target only selected Compose services. Persistent volumes are retained.', '',
              'Previous immutable images for rollback:', '']
    lines += [f'- `{name}` `{data["previous"][name]["image"]}`' for name in data['selected']]
    if data['blockers']:
        lines += ['', '## Blockers', '', *[f'- {item}' for item in data['blockers']]]
    return '\n'.join(lines) + '\n'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    make = commands.add_parser('candidate')
    for flag in ('evidence', 'publication', 'compatibility', 'output'):
        make.add_argument(f'--{flag}', required=True, type=Path)
    make.add_argument('--test', action='append', required=True)
    for flag in ('source', 'tree'):
        make.add_argument(f'--{flag}', required=True)
    for flag in ('run', 'attempt'):
        make.add_argument(f'--{flag}', required=True, type=int)
    select = commands.add_parser('plan')
    for flag in ('candidate', 'baseline', 'output'):
        select.add_argument(f'--{flag}', required=True, type=Path)
    select.add_argument('--components', required=True)
    select.add_argument('--run', required=True, type=int)
    select.add_argument('--mode', required=True, choices=('dry-run', 'deploy'))
    effective = commands.add_parser('seal')
    for flag in ('plan', 'scans', 'compatibility', 'output', 'report'):
        effective.add_argument(f'--{flag}', required=True, type=Path)
    review = commands.add_parser('review')
    for flag in ('manifest', 'environment', 'policy', 'approvals'):
        review.add_argument(f'--{flag}', required=True, type=Path)
    review.add_argument('--sha256', required=True)
    args = parser.parse_args()
    if args.command == 'candidate':
        tests = dict(entry.split('=', 1) for entry in args.test)
        write(args.output, candidate(args.evidence, args.publication, args.compatibility, tests,
                                     args.source, args.tree, args.run, args.attempt))
    elif args.command == 'plan':
        write(args.output, plan(read(args.candidate), read(args.baseline), args.components.split(','),
                                args.run, args.mode == 'dry-run'))
    elif args.command == 'seal':
        data = seal(read(args.plan), args.scans, args.compatibility)
        write(args.output, data)
        args.report.write_text(release_report(data), encoding='utf-8')
    else:
        verify_plan(read(args.manifest), args.manifest, args.sha256)
        environment = read(args.environment)
        verify_environment(environment, read(args.policy))
        verify_approval(environment, read(args.approvals))


if __name__ == '__main__':
    main()
