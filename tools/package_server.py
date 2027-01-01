"""Create the dedicated server from pinned inputs. Only the installer downloads files."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from urllib.parse import quote, urlsplit
import zipfile

from stablezip import Archive

NF = '21.1.268'
MC = '1.21.1'
INSTALLER = f'neoforge-{NF}-installer.jar'
FORGE_CDN = ('edge.forgecdn.net', 'mediafilez.forgecdn.net', 'media.forgecdn.net')
OFFICIAL = {'maven.neoforged.net', 'piston-data.mojang.com', 'libraries.minecraft.net',
            'repo.maven.apache.org'}


VERSION_PATTERN = re.compile(r'([0-9]+)\.([0-9]+)\.([0-9]+)(?:-[0-9A-Za-z.-]+)?')
LEGACY_ARCHIVES = ('ProjectFrontier-Client-CurseForge.zip', 'ProjectFrontier-Server.zip')


def archive_names(version):
    """Keep historical names through 1.2.3. Include the full version starting with 1.2.3-fix."""
    match = VERSION_PATTERN.fullmatch(version)
    if not match:
        raise ValueError(f'Invalid Frontier version: {version}')
    if version != '1.2.3-fix' and tuple(map(int, match.groups())) <= (1, 2, 3):
        return LEGACY_ARCHIVES
    return tuple(f'{name.removesuffix(".zip")}-{version}.zip' for name in LEGACY_ARCHIVES)


def archive_references(text, version):
    """Expand only the two archive names in the current player-facing instructions."""
    for old, new in zip(LEGACY_ARCHIVES, archive_names(version)):
        text = text.replace(old, new)
    return text


def public_url(url, hosts):
    parsed = urlsplit(url)
    if (parsed.scheme != 'https' or parsed.netloc not in hosts or parsed.query
            or parsed.fragment or any(c.isspace() for c in url)):
        raise ValueError('Expected a public HTTPS dependency URL without credentials or query')


def checked_file(path, size, digest, algorithm):
    if not path.is_file() or path.stat().st_size != size:
        raise ValueError(f'Missing file or wrong size: {path}')
    with path.open('rb') as f:
        if hashlib.file_digest(f, algorithm).hexdigest() != digest:
            raise ValueError(f'{algorithm} mismatch: {path}')


def official(root):
    pinned = json.loads((root / 'server.lock.json').read_bytes())
    if not pinned or pinned[0]['path'] != INSTALLER:
        raise ValueError('Unexpected NeoForge installer')
    for row in pinned:
        path = row['path']
        if path != INSTALLER and not path.startswith('libraries/'):
            raise ValueError(f'Unexpected server path: {path}')
        if any(s in ('', '.', '..') for s in path.split('/')) or any(c in path for c in '\\:\r\n\t'):
            raise ValueError(f'Invalid server path: {path}')
        if not row['urls']:
            raise ValueError(f'Missing download URL: {path}')
        for url in row['urls']:
            public_url(url, OFFICIAL)
        local = 'installer.jar' if path == INSTALLER else path
        checked_file(root / '.cache/server' / local, row['size'], row['sha256'], 'sha256')
    return pinned


def dependencies(root, mods, *, include_server=True):
    """Verify the local cache against read-only locks. No installer or Gradle runs here."""
    pinned = official(root) if include_server else []
    for mod in mods:
        name, file_id = mod['name'], mod['fileID']
        shader = mod['key'] == 'shaders'
        if (not re.fullmatch(r'[A-Za-z0-9_+.-]+\.(?:jar|zip)', name)
                or shader != name.endswith('.zip') or mod['side'] not in ('client', 'both')
                or shader and mod['side'] != 'client'
                or name.lower().startswith(('frontier-', 'frontierqa', 'qa12', 'qa111'))):
            raise ValueError(f'Unexpected dependency: {name}')
        public_url(mod['url'], FORGE_CDN)
        folder = 'shaderpacks' if shader else 'mods'
        src = root / '.cache' / folder / name
        checked_file(src, mod['size'], mod['sha1'], 'sha1')
        if include_server and mod['side'] == 'both':
            urls = [mod['url']] + [
                f'https://{host}/files/{file_id//1000}/{file_id%1000}/{quote(name)}'
                for host in FORGE_CDN]
            pinned.append(dict(path='mods/' + name, size=mod['size'],
                               sha256=hashlib.sha256(src.read_bytes()).hexdigest(),
                               urls=list(dict.fromkeys(urls))))
    if len({row['path'].casefold() for row in pinned}) != len(pinned):
        raise ValueError('Duplicate server dependency')
    return pinned


def report(pinned, core):
    entries = pinned + [dict(path='mods/' + core.name, size=core.stat().st_size,
                             sha256=hashlib.sha256(core.read_bytes()).hexdigest(), urls=[])]
    header = '# path\tSHA-256\tbytes\tHTTPS sources in priority order\n'
    return header + ''.join('\t'.join([row['path'], row['sha256'], str(row['size']), *row['urls']])
                            + '\n' for row in entries)


def javac():
    for home in (os.environ.get('JAVA_HOME'), None):
        compiler = shutil.which('javac', path=str(Path(home) / 'bin') if home else None)
        if compiler:
            return compiler
    raise RuntimeError('A JDK is required to build the installer')


def installer(dist, work, version, catalog):
    # Java 17 bytecode lets users on an old JVM see the Java 21 requirement.
    subprocess.run([javac(), '-proc:none', '--release', '17', '-encoding', 'UTF-8', '-d', str(work),
                    str(dist / 'FrontierSetup.java')], check=True, timeout=90)
    path = work / 'frontier-setup.jar'
    with Archive(path, 'w', compression=zipfile.ZIP_DEFLATED) as jar:
        jar.writestr('META-INF/MANIFEST.MF',
                     'Manifest-Version: 1.0\r\nMain-Class: FrontierSetup\r\n'
                     f'Implementation-Version: {version}\r\n\r\n')
        jar.writestr('dependencies.tsv', catalog)
        for f in sorted(work.glob('FrontierSetup*.class')):
            jar.write(f, f.name)
    return path


def render(path, version, **values):
    text = path.read_text('utf8').rstrip() + '\n'
    for key, value in dict(VERSION=version, **values).items():
        text = text.replace(f'@{key}@', str(value))
    if re.search(r'@[A-Z]+@', text):
        raise ValueError(f'Unfilled field: {path}')
    return archive_references(text, version) if path.suffix == '.md' else text


def settings(dist, version, pinned, personal):
    if personal:
        raise ValueError("Each server owner must accept the Minecraft EULA individually")
    fields = dict(DOWNLOADS=len(pinned), COUNT=len(pinned) + 1,
                  MIB=f"{sum(row['size'] for row in pinned)/2**20:.1f}",
                  EULA='默认关闭确认。服主同意后，将 eula.txt 的 eula=false 改为 eula=true。')
    result = {}
    for name in ('eula.txt', 'user_jvm_args.txt', 'server.properties', 'README-zh.md',
                 'start.bat', 'start.sh'):
        text = render(dist / name, version, **fields)
        result[name] = text.replace('\n', '\r\n') if name == 'start.bat' else text
    if [x for x in result['eula.txt'].splitlines() if x.startswith('eula=')] != ['eula=false']:
        raise ValueError('Incorrect EULA default')
    properties = dict(line.split('=', 1) for line in result['server.properties'].splitlines()
                      if '=' in line and not line.startswith('#'))
    if (any(properties.get(name) != 'true' for name in ('online-mode', 'enforce-secure-profile'))
            or any(properties.get(name) != 'false' for name in ('white-list', 'enforce-whitelist', 'enable-rcon'))
            or properties.get('server-ip') or properties.get('rcon.password')):
        raise ValueError('Expected online authentication on, whitelist and RCON off, no private address or password')
    return result


def build(server, root, version, pinned, core, common, personal):
    dist = root / 'distribution'
    catalog = report(pinned, core)
    files = settings(dist, version, pinned, personal)
    with tempfile.TemporaryDirectory(dir=server.parent) as raw:
        setup = installer(dist, Path(raw), version, catalog)
        with Archive(server, 'w', compression=zipfile.ZIP_DEFLATED, compresslevel=7) as z:
            for name, source in common.items():
                z.write(source, name)
            z.write(setup, setup.name)
            z.write(root / 'src/main/resources/frontier.png', 'server-icon.png')
            z.writestr('DEPENDENCIES.tsv', catalog)
            for name, text in files.items():
                z.writestr(name, text)

    with zipfile.ZipFile(server) as z:
        expected = set(common) | set(files) | {
            'frontier-setup.jar', 'server-icon.png', 'DEPENDENCIES.tsv'}
        assert z.testzip() is None and set(z.namelist()) == expected
        assert len(expected) == len(z.namelist())
        assert {n for n in expected if n.endswith('.jar')} == {'frontier-setup.jar', 'mods/' + core.name}
        assert z.getinfo('start.sh').external_attr >> 16 & 0o111
        assert z.read('DEPENDENCIES.tsv') == catalog.encode('utf8')
        with zipfile.ZipFile(io.BytesIO(z.read('frontier-setup.jar'))) as jar:
            assert jar.testzip() is None and 'FrontierSetup.class' in jar.namelist()
            assert jar.read('dependencies.tsv') == z.read('DEPENDENCIES.tsv')
            assert f'Implementation-Version: {version}\r\n'.encode() in jar.read('META-INF/MANIFEST.MF')
    print(server.name, server.stat().st_size, 'bytes,', len(pinned) + 1, 'checked files')
