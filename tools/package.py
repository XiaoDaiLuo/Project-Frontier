"""Assemble the Project Frontier client and server from a single, checked set of inputs."""
import argparse
from html import escape
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile
import tomllib
import zipfile

import dango
import package_server as server
from package_server import archive_names
from stablezip import Archive

ROOT = Path(__file__).resolve().parents[1]
GUIDE = 'docs/1.2首测说明.md'
BACKUP_CONFIG = 'config/ftbbackups3-server.snbt'
PROFILE_IMAGE = 'profileImage/frontier.png'
SHARED_CONFIG = {
    BACKUP_CONFIG,
    'config/ftbchunks-world.snbt', 'config/ftbteams-server.snbt', 'config/terralith.json',
    'config/inventorysorter-server.toml', 'config/spark/config.json',
    'defaultconfigs/ftbessentials-server.snbt'}
CLIENT_CONFIG = {
    'config/DistantHorizons.toml', 'config/iris.properties', 'config/fml.toml',
    'config/jecharacters-client.toml', 'config/inventorysorter-client.toml',
    'config/dangomusicce/settings.json', 'options.txt'}
QUESTS = 'config/ftbquests/quests/'


def version_from(root):
    values = re.findall(r'^\s*frontierVersion\s*=\s*(\S+)\s*$',
                        (root / 'gradle.properties').read_text('utf8'), re.M)
    if len(values) != 1 or not server.VERSION_PATTERN.fullmatch(values[0]):
        raise ValueError('Expected one frontierVersion in gradle.properties')
    if tuple(map(int, values[0].split('.')[:2])) < (1, 2):
        raise ValueError('The first-test package cannot use a legacy core')
    return values[0]


VERSION = version_from(ROOT)
CLIENT, SERVER = archive_names(VERSION)
CANDIDATE = Path('release') / VERSION


def destination(root, output):
    base = root / 'release'
    target = root / output
    if (target == base or '..' in target.parts or not target.is_relative_to(base)
            or target.resolve() != target or base.resolve() != base):
        raise ValueError('Choose a dedicated output directory under release/')
    return target


def validate_core(core, version):
    if core.name != f'frontier-{version}.jar':
        raise ValueError(f'Wrong Frontier filename: {core.name}')
    with zipfile.ZipFile(core) as z:
        names = z.namelist()
        if len(set(names)) != len(names) or z.testzip() is not None:
            raise ValueError(f'Duplicate or damaged content: {core}')
        for name in names:
            if (name.endswith('.class') and not name.startswith('dev/frontier/')
                    or name.lower().endswith(('.jar', '.log', '.py', '.java', '.key', '.env', '.pem'))
                    or re.search(r'(?i)(frontierqa|(?:^|/)(?:qa12|qa126|qa111|run|tests?|logs|world|\.cache)/)', name)):
                raise ValueError(f'Unexpected core entry: {name}')
        if 'dev/frontier/Frontier.class' not in names:
            raise ValueError('Frontier entry point missing')
        meta = tomllib.loads(z.read('META-INF/neoforge.mods.toml').decode('utf8'))
        if [(m['modId'], m['version']) for m in meta['mods']] != [('frontier', version)]:
            raise ValueError('Frontier metadata does not match gradle.properties')
        for mixin in meta.get('mixins', []):
            json.loads(z.read(mixin['config']))


def manifest(version, mods):
    for key in ('projectID', 'fileID', 'name', 'key'):
        if len({row[key] for row in mods}) != len(mods):
            raise ValueError(f'Duplicate mods.lock.json {key}')
    if any(type(m[k]) != int or m[k] <= 0 for m in mods for k in ('projectID', 'fileID')):
        raise ValueError('CurseForge requires positive numeric IDs')
    sides = {m['key']: m['side'] for m in mods}
    if sides.get('dh') != 'client' or sides.get('ftbBackups') != 'both':
        raise ValueError('Expected client-only Distant Horizons and shared FTB Backups 3')
    return {'name': 'Project Frontier - 拓境工业', 'author': 'Frontier Workshop', 'version': version,
            'manifestType': 'minecraftModpack', 'manifestVersion': 1, 'overrides': 'overrides', 'image': PROFILE_IMAGE,
            'minecraft': {'version': server.MC, 'modLoaders': [{'id': 'neoforge-' + server.NF, 'primary': True}]},
            'files': [{'projectID': m['projectID'], 'fileID': m['fileID'], 'required': True} for m in mods]}


def client_note(root, version, mods):
    # Local overrides add Frontier and Dango CE to CurseForge's JAR count.
    jars = sum(m['name'].endswith('.jar') for m in mods) + 2
    return server.render(root / 'distribution/CLIENT-zh.md', version, FILES=len(mods), JARS=jars)


def content(root, mods, core):
    # Positive lists prevent instance settings, credentials and local test artifacts being shipped.
    pack = root / 'pack'
    shaders, = [m['name'] for m in mods if m['key'] == 'shaders']
    extra = CLIENT_CONFIG | {'shaderpacks/' + shaders + '.txt'}
    chapters = {f.relative_to(pack).as_posix() for f in (pack / QUESTS / 'chapters').glob('*.snbt')}
    if len(chapters) != 18:
        raise ValueError('Expected 18 FTB chapters')
    shared = SHARED_CONFIG | chapters | {QUESTS + f for f in ('chapter_groups.snbt', 'data.snbt', 'lang/zh_cn.snbt')}
    common = {name: pack / name for name in sorted(shared)}
    client = {name: pack / name for name in sorted(extra)}
    client['icon.png'] = root / 'src/main/resources/frontier.png'
    if re.search(r'(?im)^lastServer:[ \t]*\S', client['options.txt'].read_text('utf8')):
        raise ValueError('Remove the personal server address from options.txt')
    if json.loads(client['config/dangomusicce/settings.json'].read_bytes()) != {'DynamicIsland': {'enabled': False}}:
        raise ValueError('Expected default Dango CE settings without account state')
    for path, name in dango.assets():
        client[name] = path
    common[GUIDE] = root / GUIDE
    if common[GUIDE].is_file() and not common[GUIDE].read_text('utf8').strip():
        raise ValueError('Empty player guide')
    common['mods/' + core.name] = core
    return common, client


def write_client(path, meta, mods, common, extra, core, readme):
    listing = ''.join(
        f'<li><a href="https://www.curseforge.com/projects/{m["projectID"]}">{escape(m["name"])}</a></li>\n'
        for m in mods)
    listing += (f'<li><a href="{escape(dango.RELEASE)}">{escape(dango.PLAYER)}</a> · GPL-3.0-only · '
                f'docs/DangoMusicCE/{escape(dango.SOURCE)}</li>')
    with Archive(path, 'w', zipfile.ZIP_DEFLATED, compresslevel=7) as z:
        z.writestr('manifest.json', json.dumps(meta, ensure_ascii=False, indent=2) + '\n')
        # CurseForge reads the manifest image. Prism searches overrides/icon.png on local import.
        z.write(extra['icon.png'], PROFILE_IMAGE)
        z.writestr('modlist.html', '<!doctype html><meta charset="utf-8"><h1>拓境工业 · Project Frontier '
                   + meta['version'] + '</h1><ul>\n' + listing + '</ul>')
        for name, source in (common | extra).items():
            z.write(source, 'overrides/' + name)
        if readme:
            z.writestr('overrides/README-zh.md', readme)
    with zipfile.ZipFile(path) as z:
        assert z.testzip() is None and len(z.namelist()) == len(set(z.namelist()))
        assert json.loads(z.read('manifest.json')) == meta
        assert z.read(meta['image']) == z.read('overrides/icon.png') == extra['icon.png'].read_bytes()
        assert {n for n in z.namelist() if n.endswith('.jar')} == {
            'overrides/mods/' + dango.PLAYER, 'overrides/mods/' + core.name}
        assert z.read('overrides/mods/' + core.name) == core.read_bytes()
    print(path.name, len(mods), 'CurseForge files,', path.stat().st_size, 'bytes')


def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def guide_bytes(source, version):
    # Keep the original UTF-8 line endings when rendering the shared guide.
    return server.archive_references(source.read_bytes().decode('utf8'), version).encode('utf8')


def assemble(root, stage, meta, mods, common, extra, core, readme, pinned, args):
    version = meta['version']
    client_name, server_name = archive_names(version)
    stage.mkdir(exist_ok=True, parents=True)
    if args.client and ((stage / server_name).exists() or (stage / 'SHA256SUMS.txt').exists()):
        raise ValueError('Use a separate --output for a client-only build instead of splitting an existing pair')
    if any(p.name != core.name for p in stage.glob('frontier-*.jar')):
        raise ValueError('Output already contains another Frontier version. Choose a new --output')
    with tempfile.TemporaryDirectory(dir=stage, prefix='assembling-') as raw:
        work = Path(raw)
        client = work / client_name
        dedicated = work / server_name
        if GUIDE in common and (client_name, server_name) != server.LEGACY_ARCHIVES:
            guide = work / Path(GUIDE).name
            guide.write_bytes(guide_bytes(common[GUIDE], version))
            common = {**common, GUIDE: guide}
        write_client(client, meta, mods, common, extra, core, readme)
        outputs = [client]
        if not args.client:
            server.build(dedicated, root, version, pinned, core, common, False)
            standalone = work / core.name
            standalone.write_bytes(core.read_bytes())
            with zipfile.ZipFile(client) as c, zipfile.ZipFile(dedicated) as s:
                for name, source in common.items():
                    assert c.read('overrides/' + name) == s.read(name) == source.read_bytes(), name
                assert s.read('mods/' + core.name) == standalone.read_bytes()
            report = work / 'SHA256SUMS.txt'
            report.write_bytes(''.join(f'{sha(f)}  {f.name}\n' for f in (client, dedicated)).encode('ascii'))
            outputs.extend((dedicated, standalone, report))
        for f in outputs:
            os.replace(f, stage / f.name)


def main(argv=None):
    if not __debug__:
        raise SystemExit('Archive validation is required')
    parser = argparse.ArgumentParser(description=__doc__)
    paths = parser.add_mutually_exclusive_group()
    paths.add_argument('--candidate', action='store_true', help=f'Use {CANDIDATE.as_posix()} (default)')
    paths.add_argument('--output', type=Path, default=CANDIDATE, help='Separate folder under release/')
    parser.add_argument('--client', action='store_true', help='Create only the CurseForge / Prism import archive')
    parser.add_argument('--check-inputs', action='store_true', help='Audit cached dependencies and list pending inputs without writing')
    args = parser.parse_args(argv)

    version = VERSION
    stage = destination(ROOT, args.output)
    core = ROOT / 'build/libs' / f'frontier-{version}.jar'
    mods = json.loads((ROOT / 'mods.lock.json').read_bytes())
    meta = manifest(version, mods)
    print(f'Frontier {version} | {stage}', flush=True)
    pinned = server.dependencies(ROOT, mods, include_server=not args.client)
    common, extra = content(ROOT, mods, core)
    readme = client_note(ROOT, version, mods)
    if not args.client:
        dist = ROOT / 'distribution'
        server.settings(dist, version, pinned, False)
        print('Compiler', server.javac())
        for path in [dist / 'FrontierSetup.java', ROOT / 'src/main/resources/frontier.png']:
            if not path.is_file():
                raise FileNotFoundError(path)
    print('Verified', len(mods), 'CurseForge entries,', len(pinned),
          'server downloads,', len(dango.LOCK['files']), 'Dango CE files')
    missing = [p for p in (*common.values(), *extra.values()) if not p.is_file()]
    if core.is_file():
        validate_core(core, version)
    if missing:
        for path in missing:
            print('Pending', path.relative_to(ROOT))
        if not args.check_inputs or not set(missing) <= {core, ROOT / GUIDE}:
            raise SystemExit('Missing required inputs')
    if args.check_inputs:
        print('Dependencies checked. No files written.' if missing else 'All inputs ready. No files written.')
        return
    assemble(ROOT, stage, meta, mods, common, extra, core, readme, pinned, args)


if __name__ == '__main__':
    main()
