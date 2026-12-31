"""Stage SHA-locked Google landmark heads. No media or accounts required."""
import hashlib, json, sys, urllib.request, zipfile, os, shutil
from pathlib import Path
tools=Path(__file__).resolve().parent
root=tools.parent/'.models'
cache=root/'cache250'
cache.mkdir(parents=True,exist_ok=True)
dst=root/'assets/offline'
dst.mkdir(parents=True,exist_ok=True)
def digest(p):
    with p.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()
def stage(target, expected, writer):
    if target.exists() and digest(target)==expected:
        return
    part=target.with_suffix(target.suffix+'.partial')
    with part.open('wb') as out: writer(out)
    if digest(part)!=expected:raise ValueError('SHA256 mismatch: '+part.name)
    os.replace(part,target)
for name,entry in json.loads((tools/'landmarks250.json').read_text()).items():
    path=cache/name
    def fetch(out):
        if '--fetch' not in sys.argv: raise FileNotFoundError(path)
        with urllib.request.urlopen(entry['url'],timeout=100) as src:
            shutil.copyfileobj(src,out)
    stage(path,entry['sha'],fetch)
    if name.endswith('.aar'):
        stage(root/name,entry['sha'],lambda out:out.write(path.read_bytes()))
    else:
        with zipfile.ZipFile(path) as z:
            stage(dst/(path.stem+'.tflite'),entry['inner'],lambda out:out.write(z.read(entry['member'])))
