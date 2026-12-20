"""Exercise the packaged service with disposable data and a local model stub."""
import json
import platform
import sys
import tempfile
import threading
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from smoke import run

calls = []


class Teacher(BaseHTTPRequestHandler):
    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        assert request["model"] == "teacher"
        prompt = request['messages'][0]['content']
        calls.append(prompt)
        options, _ = json.JSONDecoder().raw_decode(prompt.split('候选：')[1])
        item = next(word for word in options if word['lemma'] == 'ability')
        assert item['favorite'] and '大学英语四级' in item['tags'] and '[ability]' in item['context']
        # First answer is invalid. Never persist unverified model output.
        content = json.dumps(dict(ids=[5000] if len(calls) == 1 else [item['id']]))
        data = json.dumps(dict(choices=[dict(message=dict(role='assistant', content=content),
                                            finish_reason='stop')])).encode()
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)


runtime = 'windows-x64' if platform.system() == 'Windows' else (
    'mac-aarch64' if platform.machine() == 'arm64' else 'mac-x64')
svc = Path(sys.argv[1]).resolve()
with ThreadingHTTPServer(('127.0.0.1', 11434), Teacher) as server, tempfile.TemporaryDirectory() as home:
    threading.Thread(target=server.serve_forever, daemon=True).start()
    with run(svc, runtime, home) as call:
        video = call('/library/local-files', dict(key=str(uuid.uuid4()), filename='test.mp4',
                                                  sizeBytes=1000, durationMs=6000))
        track = call('/videos/'+video['id']+'/subtitle-tracks',
                     dict(title='Script', learningLanguage='en', nativeLanguage='zh-CN'))
        path = '/subtitle-tracks/'+track['id']
        sentence = 'My ability to abolish challenges.'
        call(path+'/segments', dict(startMs=20, endMs=1300, learningText=sentence, nativeText=''))
        call('/wordbook', dict(lemma='ability', language='en', customDefinition='能力'))
        url = path+'/dictations'
        state = call(url)
        assert not state.get('current') and not state['saved']
        rule = dict(level='CET4', mode='RULE', revision=state['revision'])

        def answers(deck):
            return [sentence[b['start']:b['end']] for b in deck['lines'][0]['blanks']]

        four = call(url, rule)
        assert answers(four) == ['ability', 'challenges'], four
        six = call(url, dict(rule, level='CET6'))
        assert answers(six) == ['abolish', 'challenges'], six
        assert call(url, rule) == four and not calls
        call(url, dict(rule, level='invalid'), status=400)
        provider = call('/ai/providers', dict(name='Local', baseUrl='http://127.0.0.1:11434/v1', apiKey='test'))
        model = call('/ai/providers/'+provider['id']+'/models', dict(modelIdentifier='teacher'))
        smart = dict(rule, mode='AI', modelId=model['id'])
        generated = call(url, smart)
        assert answers(generated) == ['ability'] and len(calls) == 2
        assert call(url, rule) == four
        assert call(url, dict(rule, mode='AI')) == generated and len(calls) == 2
    with run(svc, runtime, home) as call:
        state = call(url)
        assert len(state['saved']) == 3 and state['current'] == generated
        call(path+'/segments', dict(startMs=1400, endMs=2000, learningText='New text.', nativeText=''))
        assert not call(url)['saved']
        call(url, smart, status=409)
        assert len(calls) == 2
    server.shutdown()
    print('PASS dictation levels, inflections, favorites, repair, cache, restart, revision protection')
