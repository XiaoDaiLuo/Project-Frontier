"""Build the launcher archive and server distribution from one immutable file list."""
import json, pathlib, zipfile, hashlib,sys,subprocess,os
import tempfile
from stablezip import Archive
root=pathlib.Path(__file__).resolve().parent.parent
version='1.1.0'
pack_version=version+'-r2'
modname='frontier-'+version+'.jar'
modjar=root/'build/libs'/modname
stage=root/('.cache/candidate' if '--candidate' in sys.argv else 'release')
stage.mkdir(parents=True,exist_ok=True)
lock=json.loads((root/'mods.lock.json').read_bytes())
client=stage/'ProjectFrontier-Client-CurseForge.zip'
server=stage/'ProjectFrontier-Server.zip'
md={'name':'Project Frontier - 拓境工业','author':'Frontier Workshop','version':pack_version,'manifestType':'minecraftModpack','manifestVersion':1,'overrides':'overrides',
'minecraft':{'version':'1.21.1','modLoaders':[{'id':'neoforge-21.1.268','primary':True}]},
'files':[{'projectID':r['projectID'],'fileID':r['fileID'],'required':True} for r in lock]}
def as_json(data):return json.dumps(data,ensure_ascii=False,indent=2)+'\n'
def copy_pack(z,side):
 pre='overrides/' if side=='client' else ''
 for f in sorted((root/'pack').rglob('*')):
  if not f.is_file():continue
  rel=f.relative_to(root/'pack').as_posix()
  if side=='server' and (not rel.startswith(('config/','defaultconfigs/')) or rel in ['config/DistantHorizons.toml','config/iris.properties','config/fml.toml','config/jecharacters-client.toml','config/jecharacters-extra.json']):continue
  z.write(f,pre+rel)
 if '--measurement' in sys.argv:
  if '--candidate' not in sys.argv:raise ValueError('Measurement builds are local candidates only')
  z.write(modjar,pre+'mods/'+modname)
  return
 z.write(modjar,pre+'mods/'+modname)
def client_build():
 with Archive(client,'w',zipfile.ZIP_DEFLATED,compresslevel=7) as z:
  z.writestr('manifest.json',as_json(md))
  z.writestr('modlist.html','<!doctype html><meta charset="utf-8"><h1>拓境工业 · Project Frontier</h1><ul>\n'+''.join(f'<li><a href="https://www.curseforge.com/projects/{r["projectID"]}">{r["name"]}</a></li>\n' for r in lock)+'</ul>')
  copy_pack(z,'client')
 with zipfile.ZipFile(client) as z:
  assert z.testzip() is None
  assert len(z.namelist())==len(set(z.namelist()))
  assert all('/../' not in n and not n.startswith('/') and chr(92) not in n for n in z.namelist())
  assert [n for n in z.namelist() if n.endswith('.jar')]==['overrides/mods/'+modname]
 print(client.name,len(md['files']),client.stat().st_size)
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def server_build():
 from package_server import build
 build(server,lock,copy_pack,root)
if __name__=='__main__':
 if not __debug__:raise SystemExit('Archive validation is required')
 with tempfile.TemporaryDirectory(dir=stage,prefix='assembling-') as raw:
  client=pathlib.Path(raw)/client.name
  server=pathlib.Path(raw)/server.name
  client_build()
  outputs=[client]
  if '--client' not in sys.argv:
   server_build()
   report=pathlib.Path(raw)/'SHA256SUMS.txt'
   report.write_bytes(''.join(sha(f)+'  '+f.name+'\n' for f in (client,server)).encode('ascii'))
   outputs.extend([server,report])
  for f in outputs:os.replace(f,stage/f.name)

