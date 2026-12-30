"""Write small release ZIPs identically regardless of disk mtimes or user permissions."""
from pathlib import Path
import stat
import zipfile

class Archive(zipfile.ZipFile):
    # Pack release date, deliberately independent of the workstation clock.
    stamp = (2026,12,28,0,0,0)
    def __init__(self,file,*args,**kwargs):
        self.level=kwargs.get('compresslevel',7)
        super().__init__(file,*args,**kwargs)
        if self.mode != 'w':raise ValueError('use ZipFile directly to read an archive')
    def write(self, filename, arcname=None, compress_type=None, compresslevel=None):
        source=Path(filename)
        if not source.is_file():raise ValueError('expected regular file')
        return self.writestr(arcname or source.name,source.read_bytes(),compress_type,compresslevel)
    def writestr(self, zinfo_or_arcname, data, compress_type=None, compresslevel=None):
        if isinstance(zinfo_or_arcname,zipfile.ZipInfo):
            name=zinfo_or_arcname.filename
        else:
            name=zinfo_or_arcname
        if not name or '\\' in name or any(segment in ('','.','..') or ':' in segment for segment in name.split('/')):
            raise ValueError('unsafe release entry')
        if name in self.NameToInfo:raise ValueError('duplicate release entry')
        info=zipfile.ZipInfo(name,self.stamp)
        info.create_system=3
        info.external_attr=(stat.S_IFREG|(0o755 if name=='start.sh' else 0o644)) << 16
        kind=self.compression if compress_type is None else compress_type
        level=self.level if compresslevel is None else compresslevel
        return super().writestr(info, data, compress_type=kind, compresslevel=level)

