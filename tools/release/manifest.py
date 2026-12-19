"""Create a local update manifest from reviewed final artifacts. Never reads a key."""
from pathlib import Path
import hashlib, json, sys, time

root = Path(__file__).resolve().parents[2]
version, = (line.split('=',1)[1] for line in (root/'gradle.properties').read_text().splitlines()
            if line.startswith('desktopVersion='))
directory = Path(sys.argv[1])
names = ['CloudStream-windows-x64.msi', 'CloudStream-windows-x64.zip', f'CloudStream-Desktop-{version}-Setup.exe',
         f'CloudStream-Desktop-{version}-Application-Source.tar.gz',
         f'CloudStream-Desktop-{version}-Player-Source.tar',
         f'CloudStream-Desktop-{version}-Runtime-Source.tar',
         f'CloudStream-Desktop-{version}-Notices.zip', 'SOURCE-ACCESS.md']
assets = []
for name in names:
    path = directory/name
    if path.is_symlink() or not path.is_file() or not 0 < path.stat().st_size <= 1024**3:
        raise SystemExit('Missing or invalid release asset '+name)
    with path.open('rb') as f:
        assets.append(dict(name=name,size=path.stat().st_size,sha256=hashlib.file_digest(f,'sha256').hexdigest()))
with (directory/'cloudstream-update.json').open('x', encoding='utf-8',newline='\n') as stream:
    json.dump(dict(repository='snk-016/cloudstream-desktop',tag='v'+version,
                   expires=int(time.time())+90*86400,assets=assets),stream,indent=2)
    stream.write('\n')
