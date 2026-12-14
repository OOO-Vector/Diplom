"""Root-installed edge/backend/ML executor, enabled separately after review."""

import argparse
import json
import os
from pathlib import Path
import re
import signal
import stat
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import urlopen

from controlled_release import (COMPONENTS, REPOSITORY, SERVICES, gate, read, require, verify_approval,
                                verify_environment, verify_plan, write)

IMAGE_KEYS = {'frontend': 'FRONTEND_RELEASE_IMAGE', 'backend': 'BACKEND_RELEASE_IMAGE',
              'postgres': 'POSTGRES_RELEASE_IMAGE', 'ml-inference': 'ML_RELEASE_IMAGE'}
HEALTH_ORIGIN = 'https://teamai-orchestrator.duckdns.org'


def command(*args, env=None):
    # Compose errors can contain interpolated values. Keep them out of CI logs.
    result = subprocess.run(args, env=env, capture_output=True, check=False, timeout=300)
    if result.returncode:
        raise RuntimeError(f'{Path(args[0]).name} operation failed (exit {result.returncode})')
    return result.stdout.decode()


def github(path):
    return json.loads(command('gh', 'api', f'repos/{REPOSITORY}/{path}'))


def check_github_review(manifest, data, expected_hash):
    verify_plan(data, manifest, expected_hash)
    command('gh', 'attestation', 'verify', str(manifest), '--repo', REPOSITORY,
            '--signer-workflow', f'{REPOSITORY}/.github/workflows/controlled-production.yml',
            '--source-ref', 'refs/heads/main')
    run = github(f'actions/runs/{data["run_id"]}')
    require(run['event'] == 'workflow_dispatch' and run['head_branch'] == 'main' and run['run_attempt'] == 1
            and run['path'].split('@')[0] == '.github/workflows/controlled-production.yml', 'Untrusted deploy run')
    require(github('git/ref/heads/main')['object']['sha'] == run['head_sha']
            and github('git/ref/heads/develop')['object']['sha'] == data['source_commit'],
            'Source or workflow advanced after the plan was sealed')
    environment = github('environments/production')
    verify_environment(environment, github('environments/production/deployment-branch-policies'))
    verify_approval(environment, github(f'actions/runs/{data["run_id"]}/approvals'))


def active_overlay(stack):
    return ''.join(f'{IMAGE_KEYS[name]}={stack[name]["image"]}\n' for name in sorted(COMPONENTS))


def replace_file(path, content):
    handle = tempfile.NamedTemporaryFile(dir=path.parent, delete=False)
    temp = Path(handle.name)
    try:
        with handle:
            handle.write(content.encode())
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temp, path)
    finally:
        temp.unlink(missing_ok=True)


def private_path(path, directory=False):
    path = Path(path)
    require(path.is_absolute() and not path.is_symlink() and path.resolve() == path, 'Unsafe host configuration path')
    info = path.stat()
    expected_type = stat.S_ISDIR if directory else stat.S_ISREG
    require(expected_type(info.st_mode) and info.st_uid == 0 and not info.st_mode & 0o022,
            'CD configuration and state must be root owned')
    return path


class Rollout:
    def __init__(self, config, execute=command):
        self.config = config
        self.execute = execute
        self.env = {key: value for key, value in os.environ.items()
                    if key not in IMAGE_KEYS.values() and not key.startswith(('COMPOSE_', 'DOCKER_'))}
        self.active = Path(config['active_image_env'])
        self.state = Path(config['state_directory'])
        self.base = ['docker', 'compose', '--project-directory', config['project_directory'], '-p', config['project']]
        for path in config['compose_files']:
            self.base += ['-f', path]
        for profile in config['profiles']:
            self.base += ['--profile', profile]
        for path in config['env_files']:
            self.base += ['--env-file', path]

    def compose(self, overlay, *args):
        return self.execute(*self.base, '--env-file', str(overlay), *args, env=self.env)

    def snapshot(self):
        ids = self.execute('docker', 'ps', '-q', '--filter', f'label=com.docker.compose.project={self.config["project"]}',
                           env=self.env).split()
        require(ids, 'No running Compose project')
        result = {}
        for item in json.loads(self.execute('docker', 'container', 'inspect', *ids, env=self.env)):
            labels = item['Config']['Labels']
            if labels.get('com.docker.compose.oneoff', '').lower() == 'true':
                continue
            service = labels['com.docker.compose.service']
            require(service not in result, 'Scaled services require an independent rollout procedure')
            result[service] = {'id': item['Id'], 'image': item['Image'], 'started': item['State']['StartedAt'],
                               'mounts': sorted([{'source': m['Source'], 'name': m.get('Name'), 'target': m['Destination'],
                                                  'rw': m['RW']} for m in item['Mounts']], key=lambda m: m['target']),
                               'ports': item['HostConfig'].get('PortBindings')}
        return result

    def check_baseline(self, data, current):
        for name, image in data['previous'].items():
            require(current[SERVICES[name]]['image'] == image['config_digest'], 'Running state differs from approved baseline')
            found = json.loads(self.execute('docker', 'image', 'inspect', image['image'], env=self.env))[0]
            require(found['Id'] == image['config_digest'], 'Previous immutable rollback image is unavailable')

    def compare_models(self, override, target):
        before = json.loads(self.compose(self.active, 'config', '--format', 'json'))
        after = json.loads(self.compose(override, 'config', '--format', 'json'))
        for name in COMPONENTS:
            before['services'][SERVICES[name]]['image'] = target[name]['image']
        require(before == after, 'Compose model changes outside approved image references')

    def reconcile(self, overlay, services, target, previous):
        self.compose(overlay, 'up', '-d', '--no-deps', '--no-build', '--pull', 'never', '--wait',
                     '--wait-timeout', '120', *services)
        current = self.snapshot()
        require(current.keys() == previous.keys(), 'Unexpected change to Compose service membership')
        for service in previous:
            if service not in services:
                require(current[service] == previous[service], f'Unselected service changed: {service}')
        for name in COMPONENTS:
            service = SERVICES[name]
            require(current[service]['image'] == target[name]['config_digest'], f'Unexpected image for {service}')
            require(current[service]['mounts'] == previous[service]['mounts']
                    and current[service]['ports'] == previous[service]['ports'], f'Mounts or ports changed for {service}')
        return current

    def rollout(self, data, health):
        active_before = self.active.read_text(encoding='utf-8')
        require(active_before == active_overlay(data['previous']), 'Active image pins differ from approved baseline')
        previous = self.snapshot()
        self.check_baseline(data, previous)
        if 'backend' in data['selected']:
            sql = ('COPY (SELECT id, author, filename, md5sum FROM databasechangelog '
                   'ORDER BY id, author, filename) TO STDOUT WITH (FORMAT csv)')
            applied = self.compose(self.active, 'exec', '-T', 'postgres', 'psql', '-X', '-v', 'ON_ERROR_STOP=1',
                                   '-At', '-U', 'team_ai_admin', '-d', 'team_ai_db', '-c', sql)
            require(gate.sha256(applied.encode()) == data['compatibility']['liquibase_sha256'],
                    'Live Liquibase history differs from the verified target. No backend replacement performed.')
        # A pending record survives runner or host interruption. Recover under the operator runbook.
        require(not (self.state / 'pending.json').exists(), 'An interrupted release requires operator reconciliation')
        history = self.state / data['release_id']
        history.mkdir(mode=0o700)
        write(history / 'approved-plan.json', data)
        write(history / 'before.json', previous)
        (history / 'previous.env').write_text(active_before, encoding='utf-8')
        override = history / 'next.env'
        override.write_text(active_overlay(data['components']), encoding='utf-8')
        self.compare_models(override, data['components'])
        services = data['services']
        for name in data['selected']:
            reference = data['components'][name]['image']
            self.execute('docker', 'pull', '--platform', 'linux/amd64', reference, env=self.env)
            actual = json.loads(self.execute('docker', 'image', 'inspect', reference, env=self.env))[0]
            require(actual['Id'] == data['components'][name]['config_digest'], 'Pulled bytes differ from approved plan')
        pending = self.state / 'pending.json'
        write(pending, {'release_id': data['release_id'], 'phase': 'updating'})
        try:
            current = self.reconcile(override, services, data['components'], previous)
            health()
            replace_file(self.active, override.read_text(encoding='utf-8'))
            receipt = {'kind': 'deployed', 'schema': 1, 'repository': REPOSITORY, 'status': 'succeeded',
                       'release_id': data['release_id'], 'source_commit': data['source_commit'],
                       'liquibase_tree': data['database']['liquibase_tree'], 'components': data['components']}
            write(history / 'after.json', current)
            write(history / 'deployed.json', receipt)
        except Exception:
            try:
                current = self.reconcile(history / 'previous.env', services, data['previous'], previous)
                health()
                replace_file(self.active, active_before)
                write(history / 'rolled-back.json', current)
            except Exception as rollback_error:
                raise RuntimeError('Automatic rollback failed. Retain all volumes and use recorded recovery inputs.') from rollback_error
            pending.unlink()
            raise RuntimeError('Deployment failed and the previous images were restored') from None
        pending.unlink()
        return receipt


def smoke():
    expected = {'/': 200, '/api/v1/users/me': 401, '/actuator/health': 404}
    for attempt in range(10):
        statuses = {}
        for path in expected:
            try:
                with urlopen(HEALTH_ORIGIN + path, timeout=5) as response:
                    statuses[path] = response.status
            except HTTPError as error:
                statuses[path] = error.code
            except (URLError, TimeoutError):
                break
        if statuses == expected:
            return
        if attempt < 9:
            time.sleep(2)
    raise RuntimeError('Trusted HTTPS, authentication boundary or actuator concealment smoke failed')


def main():
    import fcntl

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apply', required=True, help='SHA-256 of the approved manifest on stdin')
    args = parser.parse_args()
    require(os.geteuid() == 0 and gate.DIGEST.fullmatch(args.apply), 'Root wrapper and manifest SHA-256 are required')
    config = read(private_path('/etc/teamai/cd/host.json'))
    require(config.get('enabled') is True and config['project'] == 'teamai', 'Production executor is disabled')
    require(Path(config['active_image_env']).parent == Path('/etc/teamai/cd'), 'Unexpected active image pin path')
    private_path(config['active_image_env'])
    private_path(config['state_directory'], directory=True)
    raw = sys.stdin.buffer.read(1_048_577)
    require(0 < len(raw) <= 1_048_576, 'Invalid manifest input size')
    data = json.loads(raw)
    require(type(data['run_id']) is int and data['run_id'] > 0 and data['release_id'] == f'release-{data["run_id"]}',
            'Invalid release identifier')

    def interrupted(*_):
        raise RuntimeError('Deployment interrupted')

    signal.signal(signal.SIGTERM, interrupted)
    signal.signal(signal.SIGINT, interrupted)
    with Path(config['state_directory'], 'rollout.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        with tempfile.TemporaryDirectory(dir=config['state_directory']) as directory:
            manifest = Path(directory, 'release-manifest.json')
            manifest.write_bytes(raw)
            check_github_review(manifest, data, args.apply)
            receipt = Rollout(config).rollout(data, smoke)
            print(json.dumps(receipt))


if __name__ == '__main__':
    try:
        main()
    except (ValueError, KeyError, OSError, RuntimeError) as error:
        print(f'Controlled rollout stopped: {error}', file=sys.stderr)
        sys.exit(1)
