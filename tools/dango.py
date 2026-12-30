"""Pinned, unmodified Community Edition client. Keep upstream source next to the binary distribution."""
import hashlib
import json
from pathlib import Path
from urllib.parse import quote

ROOT = Path(__file__).resolve().parent.parent
LOCK = json.loads((ROOT / "dango.lock.json").read_bytes())
CACHE = ROOT / ".cache/dango-ce"
PLAYER, SOURCE, SUMS = (f["name"] for f in LOCK["files"])
RELEASE = LOCK["repository"] + "/releases/tag/" + LOCK["version"]


def assets(download=False):
    for row in LOCK["files"]:
        name = row["name"]
        assert Path(name).name == name
        path = CACHE / name
        if not path.exists() or hashlib.sha256(path.read_bytes()).hexdigest() != row["sha256"]:
            if not download:
                raise RuntimeError("Missing or mismatched Community Edition. Run python tools/get_mods.py")
            import requests
            url = LOCK["repository"] + "/releases/download/" + LOCK["version"] + "/" + quote(name)
            res = requests.get(url, timeout=120)
            res.raise_for_status()
            if hashlib.sha256(res.content).hexdigest() != row["sha256"]:
                raise ValueError("Unexpected SHA-256 for " + name)
            CACHE.mkdir(parents=True, exist_ok=True)
            path.write_bytes(res.content)
        yield path, ("mods/" if name == PLAYER else "docs/DangoMusicCE/") + name


if __name__ == "__main__":
    for path, rel in assets(download=True):
        print("Verified", rel)
