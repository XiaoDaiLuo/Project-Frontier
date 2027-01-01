"""Validate both release archives against the checked-in project and dependency lists."""
import argparse
import io
import json
from pathlib import Path
import re
import sys
import zipfile

TOOLS = Path(__file__).resolve().parent
sys.path.insert(0, str(TOOLS))
import package as pack
import package_server as server

ROOT = TOOLS.parent


def check_pair(folder, version, mods, pinned, common, extra, personal):
    client, dedicated = (folder / name for name in pack.archive_names(version))
    names = {client.name, dedicated.name}

    def references(text):
        return set(re.findall(r'ProjectFrontier-[A-Za-z0-9.-]+\.zip', text))

    assert (folder / 'SHA256SUMS.txt').read_bytes() == ''.join(
        f'{pack.sha(f)}  {f.name}\n' for f in (client, dedicated)).encode('ascii')
    core = folder / f'frontier-{version}.jar'
    pack.validate_core(core, version)
    with zipfile.ZipFile(client) as c, zipfile.ZipFile(dedicated) as s:
        meta = json.loads(c.read('manifest.json'))
        assert meta['version'] == version and meta['overrides'] == 'overrides'
        assert meta['manifestType'] == 'minecraftModpack' and meta['manifestVersion'] == 1
        assert meta['minecraft'] == {'version': '1.21.1', 'modLoaders': [{'id': 'neoforge-21.1.268', 'primary': True}]}
        assert meta['files'] == [dict(projectID=m['projectID'], fileID=m['fileID'], required=True) for m in mods]
        assert meta['image'] == pack.PROFILE_IMAGE
        assert c.read(pack.PROFILE_IMAGE) == c.read('overrides/icon.png') == s.read('server-icon.png')
        expected = {'manifest.json', 'modlist.html', pack.PROFILE_IMAGE} | {'overrides/' + k for k in common | extra}
        if pack.GUIDE in common:
            expected.add('overrides/README-zh.md')
        assert set(c.namelist()) == expected
        assert set(s.namelist()) == set(common) | {
            'README-zh.md', 'frontier-setup.jar', 'DEPENDENCIES.tsv',
            'server-icon.png', 'eula.txt', 'server.properties', 'user_jvm_args.txt', 'start.bat', 'start.sh'}
        for z, prefix in [(c, 'overrides/'), (s, '')]:
            assert z.testzip() is None and len(z.namelist()) == len({n.casefold() for n in z.namelist()})
            assert z.read(prefix + 'mods/' + core.name) == core.read_bytes()
            if z is s or pack.GUIDE in common:
                text = z.read(prefix + 'README-zh.md').decode('utf8')
                assert version in text and pack.GUIDE in text and '1.1.1-r3' not in text
                refs = references(text)
                assert client.name in refs and refs <= names, (z.filename, refs)
        for name, src in common.items():
            expected_bytes = pack.guide_bytes(src, version) if name == pack.GUIDE else src.read_bytes()
            assert c.read('overrides/' + name) == s.read(name) == expected_bytes, name
            if name == pack.GUIDE:
                assert references(expected_bytes.decode('utf8')) == names, name
        for name, src in extra.items():
            assert c.read('overrides/' + name) == src.read_bytes(), name
        assert f'eula={str(personal).lower()}' in s.read('eula.txt').decode().splitlines()
        properties = s.read('server.properties').decode('utf8')
        assert version in properties
        for key, value in (('difficulty', 'peaceful'), ('gamemode', 'survival'),
                           ('online-mode', 'true'), ('enforce-secure-profile', 'true'),
                           ('white-list', 'false'), ('enforce-whitelist', 'false')):
            entries = [line for line in properties.splitlines() if re.match(rf'\s*{key}(?:[=:\s]|$)', line)]
            assert entries == [f'{key}={value}'], (key, entries)
        assert s.getinfo('start.sh').external_attr >> 16 & 0o111
        assert b'\r' not in s.read('start.sh') and b'\r\n' in s.read('start.bat')
        lines = s.read('DEPENDENCIES.tsv').decode().splitlines()[1:]
        assert len(lines) == 94 and len(set(line.split('\t')[0] for line in lines)) == len(lines)
        assert set(line.split('\t')[0] for line in lines if line.startswith('mods/')) == {
            'mods/' + m['name'] for m in mods if m['side'] == 'both'} | {'mods/' + core.name}
        assert lines[-1].split('\t') == ['mods/' + core.name, pack.sha(core), str(core.stat().st_size)]
        assert s.read('DEPENDENCIES.tsv') == server.report(pinned, core).encode('utf8')
        with zipfile.ZipFile(io.BytesIO(s.read('frontier-setup.jar'))) as setup:
            assert setup.read('dependencies.tsv') == s.read('DEPENDENCIES.tsv')
            assert f'Implementation-Version: {version}\r\n'.encode() in setup.read('META-INF/MANIFEST.MF')


def main():
    if not __debug__:
        raise SystemExit('Assertions are required')
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--archives', type=Path, default=pack.CANDIDATE, help='Check a directory under release/')
    args = p.parse_args()
    version = pack.version_from(ROOT)
    mods = json.loads((ROOT / 'mods.lock.json').read_bytes())
    pinned = server.dependencies(ROOT, mods)
    assert len(mods) == 29 and len(pinned) == 93
    assert sum(m['side'] == 'both' for m in mods) == 20
    core = ROOT / 'build/libs' / f'frontier-{version}.jar'
    common, extra = pack.content(ROOT, mods, core)
    assert sum(name.startswith(pack.QUESTS) for name in common) == 21
    assert pack.BACKUP_CONFIG in common and 'config/DistantHorizons.toml' in extra
    assert {m['key']: m['side'] for m in mods if m['key'] in ('dh', 'ftbBackups')} == {
        'dh': 'client', 'ftbBackups': 'both'}
    docs = {name for name in common if name.startswith('docs/')}
    assert docs == {pack.GUIDE}
    folder = pack.destination(ROOT, args.archives)
    check_pair(folder, version, mods, pinned, common, extra, False)
    print('PASS', folder)


if __name__ == '__main__':
    main()
