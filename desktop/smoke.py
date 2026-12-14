"""Mac integration check. A temporary signed copy loads its own service with an isolated home."""
import argparse, os, subprocess, tempfile, threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

ready = threading.Event()
class Probe(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == '/rendered': ready.set()
        self.send_response(204)
        self.end_headers()

def check(app, home, port):
    ready.clear()
    child = subprocess.Popen([app/'Contents/MacOS/Lingua'],env=dict(os.environ,CFFIXED_USER_HOME=str(home)))
    try:
        if not ready.wait(40) or child.poll() is not None:
            for log in home.rglob('startup.log'):
                print(log.read_text()[-1400:])
            raise RuntimeError('The packaged UI did not render')
    finally:
        child.terminate()
        child.wait(timeout=5)

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('application',type=Path)
    parser.add_argument('--full-ui',action='store_true',help='Also open model settings')
    args=parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp, HTTPServer(('127.0.0.1',0),Probe) as server:
        home=Path(tmp)
        app=home/'Test Application.app'
        subprocess.run(['ditto','--norsrc','--noextattr',args.application,app],check=True)
        base=app/'Contents/Resources/Service'
        index=base/'ui/index.html'
        probe="""<script>
        const timer=setInterval(()=>{
          if(!window.webkit?.messageHandlers?.linguaLocalMedia) return;
          if(document.querySelector('.setup-steps')) return done();
          if(!document.querySelector('.library-add') || !document.querySelector('a[href="/dictionary"]')) return;
          if(Boolean(document.querySelector('a[href="/agent"],a[href="/practice"]')) === LITE) return;
          if(!SETTINGS) return done();
          window.dispatchEvent(new CustomEvent('lingua-desktop-command',{detail:'model-settings',cancelable:true}));
        },250)
        function done(){
          clearInterval(timer);
          new Image().src='http://127.0.0.1:PORT/rendered';
        }
        </script>""".replace('PORT',str(server.server_port)).replace('SETTINGS',str(args.full_ui).lower()).replace('LITE',str((base/'lite').exists()).lower())
        index.write_text(index.read_text().replace('</body>',probe+'</body>'))
        subprocess.run(['codesign','--force','--sign','-',app],check=True)
        threading.Thread(target=server.serve_forever,daemon=True).start()
        check(app,home,server.server_port)
        print('Native shell, local service and WebKit rendered successfully')
        server.shutdown()

if __name__ == '__main__': main()
