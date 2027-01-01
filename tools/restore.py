"""Restore the local build inputs from the three checked-in locks. Python 3.11+."""
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import stat
import sys
import tempfile
from urllib.error import HTTPError
from urllib.parse import quote, unquote, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

from package_server import FORGE_CDN, INSTALLER, MC, NF, OFFICIAL, public_url

ROOT = Path(__file__).resolve().parents[1]
DANGO = 'https://github.com/1gbc/DangoMusic-CommunityEdition'
MAVEN = {'maven.neoforged.net': '/releases/', 'repo.maven.apache.org': '/maven2/',
         'libraries.minecraft.net': '/'}
VANILLA = {f'libraries/net/minecraft/server/{MC}/server-{MC}.jar': 'server.jar',
           f'libraries/net/minecraft/server/{MC}-20240808.144430/server-{MC}-20240808.144430-mappings.txt': 'server.txt'}


def validate_relative(path):
    for part in path.split('/'):
        if (not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_+.-]*', part) or part.endswith('.')
                or re.fullmatch(r'(?i:CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9])', part.split('.')[0])):
            raise ValueError(f'Unsafe dependency path: {path!r}')


@dataclass(frozen=True)
class Asset:
    path: str  # Relative to the selected cache, never supplied by a remote archive.
    urls: tuple[str, ...]
    algorithm: str
    digest: str
    size: int | None = None

    def __post_init__(self):
        validate_relative(self.path)
        length = {'sha1': 40, 'sha256': 64}[self.algorithm]
        if (not re.fullmatch(r'[0-9a-f]{%d}' % length, self.digest) or not self.urls
                or self.size is None and not self.path.startswith('dango-ce/')
                or self.size is not None and (type(self.size) is not int or self.size <= 0)):
            raise ValueError(f'Invalid lock entry: {self.path}')


def client_assets(root, mods=None):
    if mods is None:
        mods = json.loads(safe_path(root, 'mods.lock.json').read_bytes())
    sides = {row['key']: row['side'] for row in mods}
    if (sides.get('dh') != 'client' or sides.get('ftbBackups') != 'both'
            or len(mods) != 29 or sum(m['side'] == 'both' for m in mods) != 20
            or sum(m['key'] == 'shaders' for m in mods) != 1
            or any(len({m[key] for m in mods}) != len(mods) for key in ('key', 'projectID', 'fileID'))):
        raise ValueError('Incomplete or duplicate CurseForge lock')
    for row in mods:
        name, url, fid = row['name'], row['url'], row['fileID']
        shader = row['key'] == 'shaders'
        public_url(url, FORGE_CDN)
        if (any(type(i) is not int or i <= 0 for i in (fid, row['projectID']))
                or row['side'] not in ('both', 'client') or shader and row['side'] != 'client'
                or '/' in name or not name.endswith('.zip' if shader else '.jar')
                or name.lower().startswith(('frontier-', 'frontierqa', 'qa12', 'qa111'))
                or unquote(urlsplit(url).path) != f'/files/{fid // 1000}/{fid % 1000}/{name}'):
            raise ValueError(f'Unexpected CurseForge entry: {name!r}')
        folder = 'shaderpacks' if shader else 'mods'
        yield Asset(f'{folder}/{name}', (url,), 'sha1', row['sha1'], row['size'])

    lock = json.loads(safe_path(root, 'dango.lock.json').read_bytes())
    version = lock['version']
    expected = [f'dangomusicce-{version}+{MC}-neoforge.jar',
                f'dangomusicce-{version}-source-bundle.zip', 'SHA256SUMS.txt']
    if (lock['repository'] != DANGO or lock['license'] != 'GPL-3.0-only' or lock['side'] != 'client'
            or not re.fullmatch(r'\d+\.\d+\.\d+', version)
            or [row['name'] for row in lock['files']] != expected):
        raise ValueError('Expected the Dango CE client, matching source bundle and upstream checksums')
    for row in lock['files']:
        name = row['name']
        url = f'{DANGO}/releases/download/{version}/{quote(name)}'
        yield Asset('dango-ce/' + name, (url,), 'sha256', row['sha256'])


def server_source(path, url):
    public_url(url, OFFICIAL)
    if path == INSTALLER:
        return url == f'https://maven.neoforged.net/releases/net/neoforged/neoforge/{NF}/{path}'
    if path in VANILLA:
        pattern = r'https://piston-data\.mojang\.com/v1/objects/[0-9a-f]{40}/' + re.escape(VANILLA[path])
        return re.fullmatch(pattern, url) is not None
    parts = path.split('/')
    if len(parts) < 5 or parts[0] != 'libraries':
        return False
    # Maven coordinates end in artifact/version/artifact-version[-classifier].ext.
    artifact, version, name = parts[-3:]
    stem = re.escape(f'{artifact}-{version}')
    if not re.fullmatch(stem + r'(?:-.+)?\.(?:jar|zip)', name):
        return False
    host = urlsplit(url).netloc
    return host in MAVEN and url == 'https://' + host + MAVEN[host] + path.removeprefix('libraries/')


def server_assets(root):
    rows = json.loads(safe_path(root, 'server.lock.json').read_bytes())
    if (len(rows) != 73 or rows[0]['path'] != INSTALLER
            or not VANILLA.keys() <= {row['path'] for row in rows}):
        raise ValueError('Expected the NeoForge installer, Minecraft server, mappings and 70 libraries')
    for row in rows:
        path, urls = row['path'], tuple(row['urls'])
        if not all(server_source(path, url) for url in urls):
            raise ValueError(f'Unexpected download source for {path!r}')
        local = 'installer.jar' if path == INSTALLER else path
        yield Asset('server/' + local, urls, 'sha256', row['sha256'], row['size'])


def plan(root, group, mods=None):
    assets = []
    if group in ('all', 'client'):
        assets.extend(client_assets(root, mods))
    if group in ('all', 'server'):
        assets.extend(server_assets(root))
    if not assets or len({a.path.casefold() for a in assets}) != len(assets):
        raise ValueError('Empty or duplicate dependency paths')
    return assets


def safe_path(base, relative):
    """Reject links (including dangling links and Windows junctions) before reading or writing."""
    validate_relative(relative)
    path = base.parent
    parts = [base.name, *relative.split('/')]
    for i, part in enumerate(parts):
        path /= part
        try:
            info = path.lstat()
        except FileNotFoundError:
            continue
        expected = stat.S_ISREG if i == len(parts) - 1 else stat.S_ISDIR
        if (not expected(info.st_mode)
                or getattr(info, 'st_file_attributes', 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
            raise ValueError(f'Expected a regular cache path without links: {path}')
    return path


def missing_inputs(cache, assets):
    # Finish the entire preflight before the first mkdir or network request.
    missing = []
    for asset in assets:
        path = safe_path(cache, asset.path)
        if not path.exists():
            missing.append(asset)
            continue
        with path.open('rb') as stream:
            if (asset.size is not None and path.stat().st_size != asset.size
                    or hashlib.file_digest(stream, asset.algorithm).hexdigest() != asset.digest):
                raise ValueError(f'Cache differs from lock. Move this file aside before retrying: {path}')
    # build.gradle uses a fileTree for compileOnly. Extra versions can enter compilation.
    mods = {a.path for a in assets if a.path.startswith('mods/')}
    if mods:
        for path in (cache / 'mods').glob('*'):
            if path.suffix.lower() == '.jar' and 'mods/' + path.name not in mods:
                raise ValueError(f'Unexpected mod. Move this file outside the build cache: {path}')
    return missing


class LockedRedirects(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        src, dst = urlsplit(req.full_url), urlsplit(newurl)
        allowed = (src.netloc in FORGE_CDN and dst.netloc in FORGE_CDN
                   and unquote(src.path) == unquote(dst.path)
                   or src.netloc == 'github.com' and dst.netloc in {
                       'release-assets.githubusercontent.com', 'objects.githubusercontent.com'})
        if dst.scheme != 'https' or not allowed:
            raise ValueError(f'Unexpected redirect from {src.netloc}')
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def receive(url, asset, out):
    # The Dango lock pins SHA-256 only. Bound the transfer before accepting those bytes.
    limit = asset.size or 32 * 1024 * 1024
    digest = hashlib.new(asset.algorithm)
    req = Request(url, headers={'User-Agent': 'ProjectFrontier/1.2 dependency restore'})
    with build_opener(LockedRedirects()).open(req, timeout=60) as response:
        if response.status != 200:
            raise ValueError(f'HTTP {response.status}')
        while chunk := response.read(128 * 1024):
            if out.tell() + len(chunk) > limit:
                raise ValueError('file too large')
            digest.update(chunk)
            out.write(chunk)
    if asset.size is not None and out.tell() != asset.size:
        raise ValueError('wrong size')
    if digest.hexdigest() != asset.digest:
        raise ValueError(f'{asset.algorithm} mismatch')


def fetch(cache, asset):
    path = safe_path(cache, asset.path)
    path.parent.mkdir(parents=True, exist_ok=True)
    errors = []
    for url in asset.urls + asset.urls[:1]:
        out = tempfile.NamedTemporaryFile(dir=path.parent, suffix='.part', delete=False)
        tmp = Path(out.name)
        try:
            try:
                with out:
                    receive(url, asset, out)
            except (OSError, http.client.HTTPException, ValueError) as exc:
                # Never echo signed GitHub redirect URLs.
                detail = f'HTTP {exc.code}' if isinstance(exc, HTTPError) else str(exc).split('?')[0]
                errors.append(f'{urlsplit(url).netloc}: {detail}')
                continue
            # Publish verified bytes without replacing anything created since preflight.
            safe_path(cache, asset.path)
            if os.name == 'nt':
                tmp.rename(path)
            else:
                os.link(tmp, path)
            return
        finally:
            tmp.unlink(missing_ok=True)
    raise RuntimeError(f'{asset.path}: ' + ' | '.join(errors))


def restore_inputs(cache, assets, check):
    if not cache.name or '..' in cache.parts or cache.resolve() != cache:
        raise ValueError(f'Expected a cache directory without links or parent traversal: {cache}')
    missing = missing_inputs(cache, assets)
    print(f'Checked {len(assets)} locked inputs, {len(missing)} missing.', flush=True)
    if check and missing:
        for asset in missing:
            print('Missing', asset.path)
        raise RuntimeError('Missing dependencies. Run without --check to download them.')
    if missing:
        failed = 0
        with ThreadPoolExecutor(max_workers=4) as pool:
            jobs = {pool.submit(fetch, cache, asset): asset for asset in missing}
            for job in as_completed(jobs):
                try:
                    job.result()
                    print('Verified', jobs[job].path, flush=True)
                except (OSError, ValueError, RuntimeError) as exc:
                    print(exc, file=sys.stderr)
                    failed += 1
        if failed:
            raise RuntimeError(f'{failed} downloads failed. Rerun to resume from verified files.')
        if missing_inputs(cache, assets):
            raise RuntimeError('Files disappeared during restore')
    print(f'All {len(assets)} dependencies verified.')


def restore(root, group, check):
    restore_inputs(root / '.cache', plan(root, group), check)


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument('--check', action='store_true', help='Verify existing files offline without writing')
    args = parser.parse_args()
    run(restore, ROOT, 'all', args.check)


def run(function, *args):
    try:
        function(*args)
    except (KeyError, TypeError, ValueError, OSError, RuntimeError) as exc:
        raise SystemExit(f'Restore failed: {exc}') from None


if __name__ == '__main__':
    main()
