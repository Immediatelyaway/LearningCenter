"""Mac integration check. A temporary signed copy loads its own service with an isolated home."""
import argparse, json, os, plistlib, subprocess, tempfile, threading, uuid
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

ready = threading.Event()
class Probe(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == '/rendered': ready.set()
        self.send_response(204)
        self.end_headers()

def check(app, home, port, arguments):
    ready.clear()
    child = subprocess.Popen([app/'Contents/MacOS/Lingua',*arguments],env=dict(os.environ,CFFIXED_USER_HOME=str(home),TMPDIR=str(home)))
    try:
        if not ready.wait(70) or child.poll() is not None:
            for log in home.rglob('startup.log'):
                print(log.read_text()[-1400:])
            raise RuntimeError('The packaged UI did not render')
    finally:
        child.terminate()
        child.wait(timeout=5)

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('application',type=Path)
    parser.add_argument('--linked-video',type=Path,help='Test the native recognition bridge with a 10-second MKV fixture')
    parser.add_argument('--stream',action='store_true',help='Verify native MKV streaming and seek with the linked H.264/AAC movie')
    parser.add_argument('--full-ui',action='store_true',help='Also open model settings')
    args=parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp, HTTPServer(('127.0.0.1',0),Probe) as server:
        home=Path(tmp)
        app=home/'Test Application.app'
        subprocess.run(['ditto','--norsrc','--noextattr',args.application,app],check=True)
        base=app/'Contents/Resources/Service'
        index=base/'ui/index.html'
        arguments=[]
        verify=''
        if args.linked_video:
            video=args.linked_video.resolve(strict=True)
            key=str(uuid.uuid4())
            # Keep the synthetic bookmark in the test process's argument domain only.
            info=app/'Contents/Info.plist'
            attrs=plistlib.loads(info.read_bytes())
            attrs['CFBundleIdentifier']='io.lingua.smoke.'+key
            info.write_bytes(plistlib.dumps(attrs))
            bookmark=subprocess.check_output(['swift','-e',
                'import Foundation; print(try URL(fileURLWithPath:CommandLine.arguments[1]).bookmarkData().base64EncodedString())',
                str(video)]).decode().strip()
            scope='lite' if (base/'lite').exists() else 'desktop'
            arguments=['-mediaLink.'+scope+'.1.'+key,'<'+json.dumps(dict(bookmark=bookmark)).encode().hex()+'>']
            verify="""
              const send = (action, sizeBytes=TESTSIZE) => window.webkit.messageHandlers.linguaLocalAudio
                .postMessage({action,account:'1',key:'TESTKEY',sizeBytes});
              const duration = await send('recognitionDuration');
              if (STREAM ? !(duration>0) : !(duration>=9900 && duration<=10100)) throw Error('Invalid duration');
              let denied=false;
              try { await send('authorizeRecognition',1); } catch { denied=true; }
              if (!denied || await send('authorizeRecognition')!==true) throw Error('Invalid file grant');
              if(STREAM){
                const url=await window.webkit.messageHandlers.linguaLocalMedia.postMessage({
                  action:'playback',account:'1',key:'TESTKEY',sizeBytes:TESTSIZE,filename:'sample.mkv'});
                if(!url.endsWith('/index.m3u8'))throw Error('Not streaming');
                const video=document.createElement('video');
                video.muted=true;video.crossOrigin='anonymous';video.playsInline=true;
                document.body.appendChild(video);
                const wait=event=>new Promise((ok,fail)=>{video.addEventListener(event,ok,{once:true});video.onerror=fail});
                const ready=wait('loadeddata');
                video.src=url;video.load();await ready;
                if(!(video.videoWidth>0 && Math.abs(video.duration-duration/1000)<1))throw Error('Invalid stream');
                const seek=wait('seeked');
                video.currentTime=video.duration*0.7;await seek;
                if(!(video.currentTime>=video.duration*0.69))throw Error('Seek failed');
                const position=video.currentTime;
                await video.play();
                while(video.currentTime<position+0.5)await wait('timeupdate');
                video.pause();
                if(duration>60000){
                  const again=wait('seeked');
                  video.currentTime=5;await again;
                  if(Math.abs(video.currentTime-5)>0.5)throw Error('Backward seek failed');
                }
                video.removeAttribute('src'); video.load();
              }
            """.replace('STREAM',str(args.stream).lower()).replace('TESTKEY',key).replace('TESTSIZE',str(video.stat().st_size))
        probe="""<script>
        const timer=setInterval(()=>{
          if(!window.webkit?.messageHandlers?.linguaLocalMedia) return;
          if(document.querySelector('.setup-steps')) return done();
          if(!document.querySelector('.library-add') || !document.querySelector('a[href="/dictionary"]')) return;
          if(Boolean(document.querySelector('a[href="/agent"],a[href="/practice"]')) === LITE) return;
          if(!SETTINGS) return done();
          window.dispatchEvent(new CustomEvent('lingua-desktop-command',{detail:'model-settings',cancelable:true}));
        },250)
        async function done(){
          clearInterval(timer);
          VERIFY
          new Image().src='http://127.0.0.1:PORT/rendered';
        }
        </script>""".replace('VERIFY',verify).replace('PORT',str(server.server_port)).replace('SETTINGS',str(args.full_ui).lower()).replace('LITE',str((base/'lite').exists()).lower())
        index.write_text(index.read_text().replace('</body>',probe+'</body>'))
        subprocess.run(['codesign','--force','--sign','-',app],check=True)
        threading.Thread(target=server.serve_forever,daemon=True).start()
        check(app,home,server.server_port,arguments)
        print('Native shell, local service and WebKit rendered successfully')
        server.shutdown()

if __name__ == '__main__': main()
