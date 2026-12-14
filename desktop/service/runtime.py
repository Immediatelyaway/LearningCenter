"""Fetch digest-pinned runtimes at build time. No downloads at launch."""
import gzip,hashlib,json,subprocess,sys,tarfile,tempfile,shutil
from pathlib import Path
cache,output=map(Path,sys.argv[1:3])
manifest=json.loads(Path(__file__).with_name('runtime.json').read_text())
cache.mkdir(exist_ok=True,parents=True)
def archive(name):
    item=manifest[name]
    path=cache/name
    if not path.is_file():
        temp=path.with_suffix('.partial')
        subprocess.run(['curl','--fail','--location','--retry','3',item['url'],'-o',temp],check=True)
        temp.replace(path)
    if hashlib.sha256(path.read_bytes()).hexdigest()!=item['sha256']: raise ValueError(name)
    return path

for platform in sys.argv[3:]:
    win=platform=='windows-x64'
    arch={'mac-aarch64':'darwin-arm64','mac-x64':'darwin-x64','windows-x64':'win32-x64'}[platform]
    folder=output/platform
    folder.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        runtime=archive(platform+'.jre')
        subprocess.run(['unzip','-q',runtime,'-d',tmp] if win else ['tar','xf',runtime,'-C',tmp],check=True)
        home=next(Path(tmp).glob('jdk-*'))
        shutil.copytree(home if win else home/'Contents/Home',folder/'jre',symlinks=True,dirs_exist_ok=True)
    for tool in ['ffmpeg','ffprobe']:
        name=tool+('.exe' if win else '')
        with gzip.open(archive(tool+'-'+arch+'.gz')) as source, (folder/name).open('wb') as dest:
            shutil.copyfileobj(source,dest)
        (folder/name).chmod(0o755)
    for notice in ('.LICENSE','.README'):
        shutil.copyfile(archive(arch+notice),folder/('FFmpeg'+notice))
    shutil.copyfile(Path(__file__).with_name('runtime.json'),folder/'runtime.json')
    if win:
        subprocess.run(['unzip','-ojq',archive('whisper-win.zip'),'Release/whisper-cli.exe','Release/ggml*.dll','Release/whisper.dll','-d',folder],check=True)
    else:
        cpu='arm64' if platform=='mac-aarch64' else 'x86_64'
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(['tar','xf',archive('whisper.tgz'),'-C',tmp],check=True)
            src=Path(tmp)/'whisper.cpp-1.7.6'
            build=src/'build'
            subprocess.run(['cmake','-S',src,'-B',build,'-DCMAKE_OSX_ARCHITECTURES='+cpu,
                '-DCMAKE_OSX_DEPLOYMENT_TARGET=14.0','-DCMAKE_BUILD_TYPE=Release','-DBUILD_SHARED_LIBS=OFF',
                '-DGGML_NATIVE=OFF','-DGGML_OPENMP=OFF','-DGGML_METAL=OFF','-DWHISPER_BUILD_TESTS=OFF',
                '-DWHISPER_BUILD_SERVER=OFF'],check=True)
            subprocess.run(['cmake','--build',build,'--target','whisper-cli','-j6'],check=True)
            shutil.copy2(build/'bin/whisper-cli',folder)
for name in ('ggml-base-q5_1.bin','whisper-license.txt'):
    shutil.copy2(archive(name),output/name)
with tarfile.open(archive('whisper.tgz')) as tar:
    (output/'whisper-cpp-license.txt').write_bytes(tar.extractfile('whisper.cpp-1.7.6/LICENSE').read())
