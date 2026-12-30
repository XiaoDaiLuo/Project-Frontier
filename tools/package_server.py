"""Produce the isolated dedicated server. Vendor binaries are resolved on install."""
from pathlib import Path
import sys, json, shutil, os, hashlib, subprocess, zipfile
from stablezip import Archive
from urllib.parse import quote, urlsplit
NF='21.1.268'
MC='1.21.1'
INSTALLER='neoforge-'+NF+'-installer.jar'
INST_SHA1='616fbe33217edd12e7a74b0264176efa831a1cdd'

FORGE_CDN = ('edge.forgecdn.net', 'mediafilez.forgecdn.net', 'media.forgecdn.net')
OFFICIAL = {'maven.neoforged.net', 'piston-data.mojang.com', 'libraries.minecraft.net',
            'repo.maven.apache.org'}


def public_url(url, hosts):
    parsed = urlsplit(url)
    if (parsed.scheme != 'https' or parsed.netloc not in hosts or parsed.query
            or parsed.fragment or any(c.isspace() for c in url)):
        raise ValueError('Expected a public HTTPS dependency URL without credentials or query')


def entry(file,target,urls,sha1=None):
 data=file.read_bytes()
 if sha1 and hashlib.sha1(data).hexdigest()!=sha1:raise ValueError(str(file)+' not the pinned upstream artifact')
 return dict(path=target,sha256=hashlib.sha256(data).hexdigest(),size=len(data),urls=list(dict.fromkeys(urls)))

def official(root):
 cache=root/'.cache/server'
 lib=cache/'libraries'
 installer=cache/'installer.jar'
 d=[entry(installer,INSTALLER,['https://maven.neoforged.net/releases/net/neoforged/neoforge/'+NF+'/'+INSTALLER],INST_SHA1)]
 game=json.loads((Path.home()/'.gradle/caches/neoformruntime/artifacts/minecraft_1.21.1_version_manifest.json').read_bytes())['downloads']
 for k,p in [('server',MC+'/server-'+MC+'.jar'),('server_mappings','1.21.1-20240808.144430/server-1.21.1-20240808.144430-mappings.txt')]:
  a=game[k];path='net/minecraft/server/'+p
  d.append(entry(lib/path,'libraries/'+path,[a['url']],a['sha1']))
 with zipfile.ZipFile(installer) as z:
  artifacts={x['name']:x['downloads']['artifact'] for k in ['install_profile.json','version.json'] for x in json.loads(z.read(k))['libraries']}
 for name,a in sorted(artifacts.items()):
  path=a['path']
  sources=[a['url'],'https://maven.neoforged.net/releases/'+path]
  if not path.startswith(('com/mojang/','net/neoforged/','net/minecraftforge/')):
   sources+=['https://repo.maven.apache.org/maven2/'+path,'https://libraries.minecraft.net/'+path]
  d.append(entry(lib/path,'libraries/'+path,sources,a['sha1']))
 return d

def deps(root,lock):
 file=root/'server.lock.json'
 if '--pin-server' in sys.argv or not file.exists():file.write_text(json.dumps(official(root),indent=2)+'\n',encoding='utf8')
 d=json.loads(file.read_bytes())
 assert d[0]['path']==INSTALLER
 for a in lock:
  if a['side']!='both':continue
  f=a['fileID']
  path='.cache/mods/'+a['name']
  urls=[a['url']]+[f"https://{host}.forgecdn.net/files/{f//1000}/{f%1000}/{quote(a['name'])}" for host in ['edge','mediafilez','media']]
  d.append(entry(root/path,'mods/'+a['name'],urls,a['sha1']))
 d.append(entry(root/'build/libs/frontier-1.1.0.jar','mods/frontier-1.1.0.jar',[]))
 assert len(d)==len({r['path'] for r in d})
 assert all(u.startswith('https://') for q in d for u in q['urls'])
 return '# path\tSHA-256\tbytes\tHTTPS sources in priority order\n'+''.join('\t'.join([q['path'],q['sha256'],str(q['size'])]+q['urls'])+'\n' for q in d)
def build(server,lock,copy_pack,root):
 dist=root/'distribution'
 build=root/'build/server-setup'
 build.mkdir(exist_ok=True,parents=True)
 report=deps(root,lock)
 javac=shutil.which('javac')
 if not javac:raise RuntimeError('JDK 21 is required')
 subprocess.run([javac,'-proc:none','--release','17','-encoding','UTF-8','-d',str(build),str(dist/'FrontierSetup.java')],check=True)
 with Archive(build/'frontier-setup.jar','w',compression=8) as jar:
  jar.writestr('META-INF/MANIFEST.MF','Manifest-Version: 1.0\r\nMain-Class: FrontierSetup\r\n\r\n')
  jar.writestr('dependencies.tsv',report)
  for f in sorted(build.glob('FrontierSetup*.class')):jar.write(f,f.name)
 with Archive(server,'w',compression=8,compresslevel=7) as z:
  copy_pack(z,'server')
  z.write(build/'frontier-setup.jar','frontier-setup.jar')
  z.write(root/'src/main/resources/frontier.png','server-icon.png')
  z.write(dist/'DistantHorizons.toml','config/DistantHorizons.toml')
  z.writestr('DEPENDENCIES.tsv',report)
  for f in ('eula.txt','user_jvm_args.txt','server.properties','README-zh.md','start.bat','start.sh'):
   content=(dist/f).read_text('utf8').rstrip()+'\n'
   meta=zipfile.ZipInfo(f)
   meta.create_system=3
   meta.external_attr=(0o100755 if f.endswith('.sh') else 0o100644)<<16
   z.writestr(meta,content.replace('\n','\r\n') if f.endswith('.bat') else content,compress_type=8)
 with zipfile.ZipFile(server) as z:
  assert z.testzip() is None and len(z.namelist())==len(set(z.namelist()))
  assert not any('frontierqa' in n or n.startswith(('world/','logs/')) or 'iris.' in n or 'jecharacters' in n for n in z.namelist())
  assert b'online-mode=true' in z.read('server.properties')
  assert b'eula=false' in z.read('eula.txt')
 print(server.name,server.stat().st_size,'bytes,',len(report.splitlines())-1,'checked files')

