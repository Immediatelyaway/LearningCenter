"""Run after building the two native archives and the Vue UI."""
import hashlib,os,shutil,sys,zipfile
from pathlib import Path
from html import escape
root=Path(__file__).resolve().parents[1]
out=Path(sys.argv[1]) if len(sys.argv)>1 else root/'frontend/dist/downloads'
out.mkdir(exist_ok=True,parents=True)
version=(root/'desktop/version.txt').read_text().strip()
origin=os.environ.get('LINGUA_ORIGIN')
service='Mac 离线运行 · Windows 连接 '+origin if origin else 'Mac 支持离线使用 · Windows 需启动本机服务'
checks=[]
for platform in ('macOS','Windows-x64'):
    source=Path(os.environ.get('LINGUA_PACKAGE_DIR',root/'desktop/dist'))/f'映语-{platform}.zip'
    with zipfile.ZipFile(source) as z:
        if z.testzip(): raise ValueError('Invalid archive')
    target=out/f'Lingua-{platform}.zip'
    shutil.copyfile(source,target)
    checks.append(hashlib.sha256(target.read_bytes()).hexdigest()+'  '+target.name)
(out/'SHA256SUMS').write_text('\n'.join(checks)+'\n')
(out/'version.txt').write_text(version+'\n')
(out/'index.html').write_text((root/'deploy/downloads/index.html').read_text().replace('{{VERSION}}',version).replace('{{SERVICE}}',escape(service)))
