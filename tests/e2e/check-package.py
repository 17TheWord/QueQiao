"""Run from the repository root after building one candidate matrix cell."""
import json
import sys
from io import BytesIO
from pathlib import Path
from zipfile import ZipFile

RESOURCE = 'META-INF/io.github.17theword.queqiao/core/version.txt'


def core_versions(archive):
    for entry in archive.infolist():
        if entry.filename == RESOURCE:
            yield archive.read(entry).decode('utf-8').strip()
        elif entry.filename.startswith('META-INF/') and entry.filename.endswith('.jar'):
            # Fabric and NeoForge nest dependencies instead of merging their contents.
            with ZipFile(BytesIO(archive.read(entry))) as nested:
                yield from core_versions(nested)


def check_plugin_version(archive, loader):
    # These targets have no server in the candidate job. Check the metadata
    # read by getDescription() or produced from the @Plugin annotation.
    if loader == 'velocity':
        actual = json.loads(archive.read('velocity-plugin.json'))['version']
    elif loader in ('spigot', 'paper', 'folia'):
        lines = archive.read('plugin.yml').decode('utf-8').splitlines()
        value, = [line.partition(':')[2] for line in lines if line.startswith('version:')]
        actual = value.strip().strip("'\"")
    else:
        return
    expected = Path('version.txt').read_text().strip()
    if actual != expected:
        raise SystemExit(f'{loader}: expected plugin {expected}, got {actual}')


expected = Path('tool_version.txt').read_text().strip()
if sys.argv[1] == 'gtnh':
    # GTNH writes a dev-preshadow jar alongside the reobfuscated distribution.
    version = Path('version.txt').read_text().strip()
    distribution = Path('QueQiao-jar') / version / f'QueQiao-forge+1.7.10-{version}.jar'
    if not distribution.is_file():
        raise SystemExit(f'Missing GTNH distribution: {distribution}')
    artifacts = [distribution]
else:
    artifacts = list(Path('QueQiao-jar').glob('*/*.jar'))
if not artifacts:
    raise SystemExit('Missing candidate jar')
for artifact in artifacts:
    with ZipFile(artifact) as jar:
        check_plugin_version(jar, sys.argv[1])
        versions = list(core_versions(jar))
    if versions != [expected]:
        raise SystemExit(f'{artifact}: expected one {expected} resource, got {versions}')
    print(artifact, versions[0])
