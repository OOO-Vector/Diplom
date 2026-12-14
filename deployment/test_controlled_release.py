import copy
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import tempfile
import unittest

import controlled_release as release
from controlled_rollout import Rollout, active_overlay


def digest(number):
    return f'sha256:{number:064x}'


def fixture_candidate(offset, source):
    images = {}
    for index, name in enumerate(release.COMPONENTS):
        images[name] = {'image': f'ghcr.io/ooo-vector/diplom/candidates/{name}@{digest(offset + index)}',
                        'source_commit': source, 'config_digest': digest(offset + index + 10),
                        'diff_ids': [digest(index + 90)], 'sbom_sha256': digest(100),
                        'scan_sha256': digest(101), 'provenance_sha256': digest(102)}
    return {'schema': 1, 'kind': 'candidate', 'repository': release.REPOSITORY,
            'release_id': f'candidate-{offset}-1', 'run_id': offset, 'attempt': 1,
            'source_commit': source, 'liquibase_tree': 'c' * 40, 'components': images,
            'compatibility': {'status': 'passed'}, 'deployment_authorized': False,
            'tests': {role: {'status': 'passed'} for role in release.TEST_ARTIFACTS}}


def fixture_evidence(root, proposal, *, high_component=None):
    root.mkdir(exist_ok=True)
    core = root / 'core'
    core.mkdir()
    now = datetime.now(timezone.utc)
    release.write(root / 'trivy-version.json', {'Version': '0.74.0', 'VulnerabilityDB': {
        'Version': 2, 'UpdatedAt': (now - timedelta(hours=1)).isoformat(),
        'NextUpdate': (now + timedelta(hours=1)).isoformat()}})
    for name, image in proposal['components'].items():
        release.write(root / f'{name}.image.json', {'reference': image['image'], 'source_revision': image['source_commit'],
                      'config_digest': image['config_digest'], 'diff_ids': image['diff_ids'], 'recorded_at': now.isoformat()})
        findings = [{'VulnerabilityID': 'CVE-fixture', 'Severity': 'HIGH'}] if name == high_component else []
        release.write(root / f'{name}.json', {'SchemaVersion': 2, 'ArtifactType': 'container_image',
                      'CreatedAt': now.isoformat(), 'Metadata': {'ImageID': image['config_digest'],
                      'DiffIDs': image['diff_ids'], 'OS': {'Family': 'alpine'}}, 'Results': [{'Class': 'os-pkgs',
                      'Target': name, 'Packages': [{'Name': 'fixture'}], 'Vulnerabilities': findings}]})
    (core / 'images.txt').write_text('\n'.join(proposal['components'][name]['config_digest'] for name in release.COMPONENTS))
    (core / 'https.txt').write_text('https_auth_project_sse=passed\nsigned_webhook_through_ingress=passed\n'
                                   'search_console_file_after_recreate=passed\n')
    (core / 'summary.txt').write_text('restored_and_persisted=26|t|42|1\nml_ready_after_restart=passed\n')
    (core / 'liquibase.csv').write_text('fixture,fixture,fixture,fixture\n')


def fixture_plan(root, *, dry_run=False, selected=None, high_component=None):
    baseline = fixture_candidate(40, 'a' * 40)
    target = fixture_candidate(80, 'b' * 40)
    data = release.plan(target, baseline, selected or ['frontend'], 90, dry_run)
    fixture_evidence(root, data, high_component=high_component)
    return release.seal(data, root, root)


class ReleasePlanTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)

    def test_selective_manifest_pins_three_inherited_images(self):
        data = fixture_plan(self.root)
        self.assertEqual(['edge'], data['services'])
        for name in ('ml-inference', 'postgres', 'backend'):
            self.assertEqual(data['previous'][name], data['components'][name])
        self.assertEqual('REQUIRES_APPROVAL', data['public_deployment'])
        self.assertFalse(data['deployment_authorized'])

    def test_raw_high_in_retained_ml_blocks_selective_public_release(self):
        data = fixture_plan(self.root, high_component='ml-inference')
        self.assertEqual('NO-GO', data['public_deployment'])
        self.assertIn('CVE-fixture', release.release_report(data))
        self.assertEqual(['frontend'], data['selected'])

    def test_postgres_replacement_stays_disallowed(self):
        data = fixture_plan(self.root, selected=['postgres'])
        self.assertEqual('NO-GO', data['public_deployment'])
        self.assertTrue(any('restore procedure' in item for item in data['blockers']))

    def test_automatic_backend_updates_cannot_change_liquibase_tree(self):
        baseline = fixture_candidate(40, 'a' * 40)
        target = fixture_candidate(80, 'b' * 40)
        target['liquibase_tree'] = 'e' * 40
        data = release.plan(target, baseline, ['backend'], 90, False)
        self.assertTrue(data['database']['migration_required'])
        self.assertTrue(data['blockers'])

    def test_mutable_image_reference_is_rejected(self):
        baseline = fixture_candidate(40, 'a' * 40)
        target = fixture_candidate(80, 'b' * 40)
        target['components']['frontend']['image'] = 'ghcr.io/ooo-vector/diplom/candidates/frontend:latest'
        with self.assertRaisesRegex(ValueError, 'manifest digest'):
            release.plan(target, baseline, ['frontend'], 90, False)

    def test_changed_manifest_invalidates_same_approval(self):
        data = fixture_plan(self.root)
        path = self.root / 'manifest.json'
        release.write(path, data)
        digest_at_review = release.file_hash(path)
        release.verify_plan(data, path, digest_at_review)
        data['release_id'] = 'release-91'
        release.write(path, data)
        with self.assertRaisesRegex(ValueError, 'hash mismatch'):
            release.verify_plan(data, path, digest_at_review)

    def test_dry_run_never_executes(self):
        data = fixture_plan(self.root, dry_run=True)
        path = self.root / 'manifest.json'
        release.write(path, data)
        with self.assertRaisesRegex(ValueError, 'cannot deploy'):
            release.verify_plan(data, path, release.file_hash(path))

    def test_effective_scan_must_match_tested_image(self):
        data = fixture_plan(self.root)
        scan = release.read(self.root / 'ml-inference.json')
        scan['Metadata']['ImageID'] = digest(123)
        release.write(self.root / 'ml-inference.json', scan)
        with self.assertRaisesRegex(ValueError, 'Mismatched'):
            release.seal(data, self.root, self.root)

    def test_expired_scan_is_denied_after_waiting_for_approval(self):
        data = fixture_plan(self.root)
        data['security']['scanner']['VulnerabilityDB']['NextUpdate'] = '2000-01-01T00:00:00Z'
        path = self.root / 'manifest.json'
        release.write(path, data)
        with self.assertRaisesRegex(ValueError, 'stale'):
            release.verify_plan(data, path, release.file_hash(path))


class ApprovalTests(unittest.TestCase):
    def setUp(self):
        self.env = {'id': 42, 'name': 'production', 'can_admins_bypass': False,
                    'deployment_branch_policy': {'protected_branches': False, 'custom_branch_policies': True},
                    'protection_rules': [{'type': 'required_reviewers',
                                          'reviewers': [{'type': 'User', 'reviewer': {'login': 'cherrySunset'}}]}]}
        self.policy = {'branch_policies': [{'type': 'branch', 'name': 'main'}]}

    def test_exact_owner_review_for_protected_environment(self):
        release.verify_environment(self.env, self.policy)
        release.verify_approval(self.env, [{'state': 'approved', 'environments': [{'id': 42}],
                                            'user': {'login': 'cherrySunset'}}])

    def test_missing_rejected_wrong_reviewer_and_wrong_environment_are_denied(self):
        for state, environment, user in [('', 42, 'cherrySunset'), ('rejected', 42, 'cherrySunset'),
                                         ('approved', 99, 'cherrySunset'), ('approved', 42, 'unauthorized')]:
            with self.subTest(state=state, environment=environment, user=user):
                result = [{'state': state, 'environments': [{'id': environment}], 'user': {'login': user}}] if state else []
                with self.assertRaisesRegex(ValueError, 'human approval'):
                    release.verify_approval(self.env, result)

    def test_admin_bypass_or_different_branch_policy_stops_deployment(self):
        self.env['can_admins_bypass'] = True
        with self.assertRaisesRegex(ValueError, 'bypass'):
            release.verify_environment(self.env, self.policy)
        self.env['can_admins_bypass'] = False
        self.policy['branch_policies'].append({'type': 'branch', 'name': 'develop'})
        with self.assertRaisesRegex(ValueError, 'default branch'):
            release.verify_environment(self.env, self.policy)


class RolloutTests(unittest.TestCase):
    def test_edge_only_rolls_back_using_previous_pins_after_failed_health(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            data = fixture_plan(root)
            previous = {release.SERVICES[name]: {'image': image['config_digest'], 'mounts': [name], 'ports': None}
                        for name, image in data['previous'].items()}
            current = copy.deepcopy(previous)
            active = root / 'active.env'
            active.write_text(active_overlay(data['previous']), encoding='utf-8')
            calls = []

            def execute(*args, env=None):
                if args[:3] == ('docker', 'image', 'inspect'):
                    for stack in (data['previous'], data['components']):
                        for image in stack.values():
                            if image['image'] == args[-1]:
                                return json.dumps([{'Id': image['config_digest']}])
                if args[:2] == ('docker', 'pull'):
                    self.assertEqual(data['components']['frontend']['image'], args[-1])
                    return ''
                if 'up' in args:
                    calls.append(args[args.index('up'):])
                    overlay = Path(args[args.index('--env-file') + 1])
                    stack = data['components'] if overlay.name == 'next.env' else data['previous']
                    current['edge']['image'] = stack['frontend']['config_digest']
                    return ''
                if 'config' in args:
                    overlay = Path(args[args.index('--env-file') + 1])
                    images = data['components'] if overlay.name == 'next.env' else data['previous']
                    return json.dumps({'services': {release.SERVICES[n]: {'image': i['image']} for n, i in images.items()}})
                self.fail(f'unexpected subprocess {args}')

            rollout = Rollout({'project': 'teamai', 'project_directory': folder, 'compose_files': [],
                               'profiles': [], 'env_files': [], 'active_image_env': str(active),
                               'state_directory': folder}, execute)
            rollout.snapshot = lambda: copy.deepcopy(current)
            healthy = iter([False, True])

            def health():
                if not next(healthy):
                    raise RuntimeError('fixture health failure')

            with self.assertRaisesRegex(RuntimeError, 'previous images were restored'):
                rollout.rollout(data, health)
            self.assertEqual(2, len(calls))
            self.assertTrue(all(call == ('up', '-d', '--no-deps', '--no-build', '--pull', 'never', '--wait',
                                        '--wait-timeout', '120', 'edge') for call in calls))
            self.assertEqual(previous, current)
            self.assertEqual(active_overlay(data['previous']), active.read_text(encoding='utf-8'))
            self.assertTrue((root / 'release-90' / 'rolled-back.json').exists())
            self.assertFalse((root / 'pending.json').exists())


if __name__ == '__main__':
    unittest.main()
