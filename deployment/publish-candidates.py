"""Publish already scanned candidates only. This module has no deployment operation."""
import importlib.util
import json
import subprocess
import sys
from pathlib import Path

spec = importlib.util.spec_from_file_location('scan_gate', Path(__file__).with_name('check-release-scans.py'))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)


def output(*args):
    return subprocess.check_output(args, text=True)


def publish(directory):
    assessment = gate.assess(directory)  # Revalidate, never trust an edited assessment summary.
    publication = {"status": "candidate", "complete": False, "deployment_authorized": False,
                   "public_deployment": assessment["public_deployment"],
                   "source_revision": assessment["source_revision"], "components": {}}
    path = directory / 'candidate-publication.json'

    def save():
        path.write_text(json.dumps(publication, indent=2) + '\n', encoding='utf-8')

    # Check every local image before pushing any component.
    for candidate in assessment['components'].values():
        local = json.loads(output('docker', 'image', 'inspect', candidate['reference']))[0]
        if local['Id'] != candidate['local_image_id']:
            raise ValueError('Local candidate changed since scanning')
    save()
    for component, candidate in assessment['components'].items():
        reference = candidate['reference']
        subprocess.run(['docker', 'push', reference], check=True)
        digest = output('docker', 'buildx', 'imagetools', 'inspect', reference,
                        '--format', '{{.Manifest.Digest}}').strip()
        if not gate.DIGEST.fullmatch(digest):
            raise ValueError('Registry did not return an immutable digest')
        immutable = reference.rsplit(':', 1)[0] + '@' + digest
        manifest = json.loads(output('docker', 'buildx', 'imagetools', 'inspect', immutable, '--raw'))
        # Workflow builds single-platform images with provenance=false. No unscanned platform is accepted.
        if manifest.get('config', {}).get('digest') != candidate['config_digest']:
            raise ValueError('Published manifest does not match the scanned config')
        publication['components'][component] = {**candidate, 'immutable_reference': immutable}
        save()  # Preserve partial publication evidence if a later push fails.
        print(f'{component}: {immutable} (candidate; deployment not authorized)')
    publication['complete'] = True
    save()


if __name__ == '__main__':
    publish(Path(sys.argv[1]))
