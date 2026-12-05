import copy
import importlib.util
import io
import json
import subprocess
import tarfile
import tempfile
import unittest
from contextlib import redirect_stdout
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest.mock import patch


def load(name):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


gate = load('check-release-scans')
publisher = load('publish-candidates')
REVISION = 'a' * 40
DIGEST = 'sha256:' + 'b' * 64
LAYER = 'sha256:' + 'c' * 64


class ReleaseScanTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)
        now = datetime.now(timezone.utc)
        self.identity = {'status': 'candidate', 'source_revision': REVISION,
                         'reference': f'ghcr.io/test/backend:candidate-{REVISION}-1-1',
                         'config_digest': DIGEST, 'local_image_id': DIGEST, 'archive_digest': DIGEST,
                         'diff_ids': [LAYER], 'recorded_at': (now - timedelta(minutes=1)).isoformat()}
        self.report = {'SchemaVersion': 2, 'ArtifactType': 'container_image', 'CreatedAt': now.isoformat(),
                       'Metadata': {'ImageID': DIGEST, 'DiffIDs': [LAYER], 'OS': {'Family': 'debian'}},
                       'Results': [{'Target': 'test', 'Class': 'os-pkgs',
                                    'Packages': [{'Name': 'libc', 'Version': '1'}]}]}
        self.scanner = {'Version': '0.74.0', 'VulnerabilityDB': {'Version': 2,
                        'UpdatedAt': (now - timedelta(hours=1)).isoformat(),
                        'NextUpdate': (now + timedelta(hours=23)).isoformat()}}
        self.write('trivy-version.json', self.scanner)
        for component in gate.COMPONENTS:
            self.write(f'{component}.json', self.report)
            self.write(f'{component}.image.json', {**self.identity,
                       'reference': f'ghcr.io/test/{component}:candidate-{REVISION}-1-1'})

    def write(self, name, value):
        (self.directory / name).write_text(json.dumps(value), encoding='utf-8')

    def check(self, purpose='public'):
        with redirect_stdout(io.StringIO()):
            return gate.check(self.directory, purpose)

    def test_findings_allow_candidate_but_block_public_without_suppression(self):
        for severity in ('HIGH', 'CRITICAL'):
            with self.subTest(severity=severity):
                self.report['Results'][0]['Vulnerabilities'] = [{'VulnerabilityID': 'CVE-fixture', 'Severity': severity}]
                self.write('postgres.json', self.report)
                original = (self.directory / 'postgres.json').read_bytes()
                self.assertEqual(0, self.check('candidate'))
                self.assertEqual(1, self.check())  # public is deliberately the default
                assessment = json.loads((self.directory / 'candidate-assessment.json').read_text())
                self.assertEqual('NO-GO', assessment['public_deployment'])
                self.assertFalse(assessment['deployment_authorized'])
                self.assertEqual(1, assessment['components']['postgres']['counts'][severity])
                self.assertEqual(original, (self.directory / 'postgres.json').read_bytes())

    def test_clean_candidate_requires_separate_approval(self):
        self.assertEqual(0, self.check())
        assessment = gate.assess(self.directory)
        self.assertEqual('REQUIRES_APPROVAL', assessment['public_deployment'])
        self.assertFalse(assessment['deployment_authorized'])

    def test_missing_or_malformed_report_blocks_both_modes(self):
        for value in (None, '{broken', '{}'):
            path = self.directory / 'postgres.json'
            if value is None:
                path.unlink()
            else:
                path.write_text(value)
            for purpose in ('candidate', 'public'):
                with self.assertRaises((FileNotFoundError, ValueError, KeyError)):
                    self.check(purpose)

    def test_wrong_image_missing_inventory_or_unknown_severity_fails_closed(self):
        mutations = [lambda r: r['Metadata'].update(ImageID='sha256:' + 'd' * 64),
                     lambda r: r['Metadata'].update(DiffIDs=[DIGEST]),
                     lambda r: r.update(Results=[]),
                     lambda r: r['Results'][0].pop('Packages'),
                     lambda r: r['Results'][0].update(Packages=[]),
                     lambda r: r['Results'][0].update(Vulnerabilities=None),
                     lambda r: r['Results'][0].update(Vulnerabilities=[{'VulnerabilityID': 'CVE-test', 'Severity': 'HIG'}])]
        for mutation in mutations:
            report = copy.deepcopy(self.report)
            mutation(report)
            self.write('postgres.json', report)
            for purpose in ('candidate', 'public'):
                with self.assertRaises(ValueError):
                    self.check(purpose)

    def test_missing_identity_database_or_mixed_source_fails_closed(self):
        for filename in ('postgres.image.json', 'trivy-version.json'):
            path = self.directory / filename
            saved = path.read_bytes(); path.unlink()
            with self.assertRaises(FileNotFoundError): self.check('candidate')
            path.write_bytes(saved)
        identity = {**self.identity, 'source_revision': 'd' * 40,
                    'reference': f"ghcr.io/test/postgres:candidate-{'d' * 40}-1-1"}
        self.write('postgres.image.json', identity)
        with self.assertRaises(ValueError): self.check('candidate')

    def test_stale_database_at_scan_time_is_rejected(self):
        self.scanner['VulnerabilityDB']['NextUpdate'] = self.identity['recorded_at']
        self.write('trivy-version.json', self.scanner)
        with self.assertRaises(ValueError): self.check('candidate')

    def test_end_of_support_is_public_no_go(self):
        self.report['Metadata']['OS']['EOSL'] = True
        self.write('postgres.json', self.report)
        self.assertEqual(0, self.check('candidate'))
        self.assertEqual(1, self.check('public'))

    def test_archive_record_binds_config_and_candidate_labels(self):
        config = {'config': {'Labels': {'io.teamai.release.status': 'candidate',
                  'org.opencontainers.image.revision': REVISION}}, 'rootfs': {'diff_ids': [LAYER]}}
        raw = json.dumps(config).encode()
        archive = self.directory / 'backend.tar'
        with tarfile.open(archive, 'w') as image:
            for name, data in [('config.json', raw), ('manifest.json', json.dumps([
                {'Config': 'config.json', 'RepoTags': [self.identity['reference']]}]).encode())]:
                entry = tarfile.TarInfo(name); entry.size = len(data)
                image.addfile(entry, io.BytesIO(data))
        with patch.object(gate.subprocess, 'check_output', return_value=json.dumps([{'Id': DIGEST}]).encode()):
            gate.record(self.directory, 'backend', archive, self.identity['reference'], REVISION)
        recorded = json.loads((self.directory / 'backend.image.json').read_text())
        self.assertEqual(gate.sha256(raw), recorded['config_digest'])
        self.assertEqual(gate.sha256(archive.read_bytes()), recorded['archive_digest'])
        with self.assertRaises(ValueError):
            gate.record(self.directory, 'backend', archive, 'ghcr.io/test/backend:latest', REVISION)

    def publication_output(self, *args):
        if args[:3] == ('docker', 'image', 'inspect'):
            return json.dumps([{'Id': DIGEST}])
        if args[-1] == '--raw':
            return json.dumps({'config': {'digest': DIGEST}})
        return DIGEST

    def test_publication_keeps_no_go_and_cannot_deploy(self):
        self.report['Results'][0]['Vulnerabilities'] = [{'VulnerabilityID': 'CVE-test', 'Severity': 'CRITICAL'}]
        self.write('postgres.json', self.report)
        with patch.object(publisher, 'output', side_effect=self.publication_output), \
             patch.object(publisher.subprocess, 'run') as command, redirect_stdout(io.StringIO()):
            publisher.publish(self.directory)
        self.assertEqual(4, command.call_count)
        self.assertTrue(all(call.args[0][:2] == ['docker', 'push'] for call in command.call_args_list))
        result = json.loads((self.directory / 'candidate-publication.json').read_text())
        self.assertTrue(result['complete'])
        self.assertFalse(result['deployment_authorized'])
        self.assertEqual('NO-GO', result['public_deployment'])
        self.assertTrue(all('@sha256:' in r['immutable_reference'] for r in result['components'].values()))

    def test_changed_local_image_prevents_every_push(self):
        with patch.object(publisher, 'output', return_value=json.dumps([{'Id': LAYER}])), \
             patch.object(publisher.subprocess, 'run') as command:
            with self.assertRaises(ValueError): publisher.publish(self.directory)
            command.assert_not_called()

    def test_push_failure_retains_partial_evidence_and_never_approves(self):
        with patch.object(publisher, 'output', side_effect=self.publication_output), \
             patch.object(publisher.subprocess, 'run', side_effect=[None, subprocess.CalledProcessError(1, 'docker push')]), \
             redirect_stdout(io.StringIO()):
            with self.assertRaises(subprocess.CalledProcessError): publisher.publish(self.directory)
        result = json.loads((self.directory / 'candidate-publication.json').read_text())
        self.assertFalse(result['complete'])
        self.assertFalse(result['deployment_authorized'])
        self.assertEqual(['backend'], list(result['components']))

    def test_registry_config_mismatch_blocks_publication_manifest(self):
        def output(*args):
            return json.dumps({'config': {'digest': LAYER}}) if args[-1] == '--raw' else self.publication_output(*args)
        with patch.object(publisher, 'output', side_effect=output), patch.object(publisher.subprocess, 'run'):
            with self.assertRaises(ValueError): publisher.publish(self.directory)
        self.assertFalse(json.loads((self.directory / 'candidate-publication.json').read_text())['complete'])


if __name__ == '__main__':
    unittest.main()
