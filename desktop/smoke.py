"""Launch the packaged Mac app against an isolated loopback page, without signing in."""
import argparse
import json
import mimetypes
import subprocess
import threading
from urllib.parse import urlsplit
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ready = threading.Event()


class Probe(BaseHTTPRequestHandler):
    def log_message(self, *args):
        if self.server.verbose: print(self.path[:100], flush=True)

    def do_GET(self):
        path = urlsplit(self.path).path
        root = Path(__file__).resolve().parents[1] / 'frontend/dist'
        kind = 'text/html; charset=utf-8'
        if path == '/library' and self.server.full_ui:
            page = (root / 'index.html').read_text()
            probe = """<script>
              const probe = setInterval(() => {
                if (!window.webkit.messageHandlers.linguaLocalMedia) return;
                if (document.querySelector('.setup-steps')) {
                  clearInterval(probe);
                  fetch('/ready');
                } else if (location.pathname === "/library" && document.querySelector("#app button")) {
                  window.dispatchEvent(new CustomEvent('lingua-desktop-command', {detail:'model-settings',cancelable:true}));
                }
              }, 200);
            </script>"""
            body = page.replace('</body>', probe + '</body>').encode()
        elif path.startswith('/api/v1/'):
            if path.endswith('/tasks/events'):
                self.send_response(204)
                self.end_headers()
                return
            values = {
                '/users/me': dict(id='1',username='demo',nickname='Demo',email='demo@example.test'),
                '/users/me/preferences': {}, '/auth/capabilities': {}, '/ai/recognition-capabilities': {},
                '/ai/model-bindings': {}, '/folders/tree': dict(rootId='1',items=[]),
                '/tags': [], '/ai/providers': [], '/auth/csrf': dict(headerName='X-CSRF-TOKEN',token='test')
            }
            body = json.dumps(dict(data=values.get(path.removeprefix('/api/v1'),dict(items=[],total=0)))).encode()
            kind = 'application/json'
        elif path.startswith('/assets/') or path in ['/release.json','/mark.svg']:
            asset = (root / path[1:]).resolve()
            if not asset.is_relative_to(root) or not asset.is_file():
                self.send_error(404)
                return
            body = asset.read_bytes()
            kind = mimetypes.guess_type(path)[0] or 'application/octet-stream'
        elif self.path == '/library':
            body = b"""<html><meta charset="utf-8"><title>Desktop smoke</title>
              <script>
                const handlers = window.webkit.messageHandlers;
                if (['linguaLocalMedia','linguaLocalFiles','linguaLocalAudio','linguaLocalWaveform',
                     'linguaLogin','linguaDesktopGuest'].every(name => !!handlers[name])) {
                  requestAnimationFrame(() => fetch('/ready'));
                }
              </script></html>"""
        elif self.path == '/ready':
            ready.set()
            body = b'ok'
        elif self.path == '/downloads/version.txt':
            body = b'0.0.0'
        else:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header('Content-Type', kind)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def run(binary, port):
    ready.clear()
    process = subprocess.Popen([binary, '-WorkspaceURL', f'http://127.0.0.1:{port}', '-SelectedHost', 'local'])
    try:
        if not ready.wait(15):
            raise RuntimeError(f'No WebKit frame with desktop handlers, exit={process.poll()}')
        try:
            code = process.wait(timeout=2)
        except subprocess.TimeoutExpired:
            return
        raise RuntimeError(f'App exited during launch: {code}')
    finally:
        process.terminate()
        process.wait(timeout=5)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('application', type=Path)
    parser.add_argument('--full-ui', action='store_true', help='Load the production web build and open model settings')
    parser.add_argument('--verbose', action='store_true')
    args = parser.parse_args()
    with ThreadingHTTPServer(('127.0.0.1', 0), Probe) as server:
        server.full_ui = args.full_ui
        server.verbose = args.verbose
        threading.Thread(target=server.serve_forever, daemon=True).start()
        for attempt in range(3):
            run(args.application.resolve() / 'Contents/MacOS/Lingua', server.server_port)
            print(f'Start {attempt+1}: rendered, bridges available')
        server.shutdown()
