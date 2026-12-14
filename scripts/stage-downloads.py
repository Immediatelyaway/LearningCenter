"""Stage both desktop editions, optionally hosting the large ZIP files on GitHub Releases."""
import hashlib, os, shutil, sys, zipfile
from pathlib import Path

root = Path(__file__).resolve().parents[1]
out = Path(sys.argv[1]) if len(sys.argv)>1 else root/'frontend/dist/downloads'
out.mkdir(exist_ok=True,parents=True)
version = (root/'desktop/version.txt').read_text().strip()
packages = Path(os.environ.get('LINGUA_PACKAGE_DIR',root/'desktop/dist'))
remote = os.environ.get('LINGUA_DOWNLOADS_GITHUB') == '1'
base = f'https://github.com/Immediatelyaway/LearningCenter/releases/download/v{version}/' if remote else ''
page = (root/'deploy/downloads/index.html').read_text().replace('{{VERSION}}',version)
checks = []
for edition, name in [('Lite-', '映语精简版'), ('', '映语')]:
    for platform in ('macOS','Windows-x64'):
        source = packages/f'{name}-{platform}.zip'
        with zipfile.ZipFile(source) as z:
            if z.testzip(): raise ValueError('Invalid archive')
            if not any(f.endswith('/service.jar') for f in z.namelist()): raise ValueError('Missing service')
            if any(f.endswith('/lite') for f in z.namelist()) != bool(edition): raise ValueError('Wrong edition')
        target = f'Lingua-{edition}{platform}.zip'
        if not remote: shutil.copyfile(source,out/target)
        with source.open('rb') as f:
            digest = hashlib.sha256()
            for chunk in iter(lambda: f.read(1024*1024), b''): digest.update(chunk)
        checks.append(digest.hexdigest()+'  '+target)
        page = page.replace(f'href="{target}"',f'href="{base}{target}"')
(out/'SHA256SUMS').write_text('\n'.join(checks)+'\n')
(out/'version.txt').write_text(version+'\n')
(out/'index.html').write_text(page)
