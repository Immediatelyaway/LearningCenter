"""Run with a packaged Service directory. Requires the local Ollama port (11434) to be free."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import json,sys,tempfile,threading,platform
from smoke import run
calls=[]
class Mock(BaseHTTPRequestHandler):
    def do_POST(self):
        req=json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        assert req["model"]=="mock"
        assert self.path=='/v1/chat/completions'
        calls.append(req['messages'][0]['content'])
        content=dict(senses=[dict(pos='phr.',meaning='避开'),dict(pos='phr.',meaning='与…保持距离')])
        if 'notaterm' in calls[-1]: content=dict(senses=[])
        if 'as far as' in calls[-1]:
            assert 'concerned, this works' in calls[-1]
            content=dict(senses=[dict(pos='phr.',meaning='就我而言')]) if '请翻译字幕' in calls[-1] else dict(senses=[])
        if req.get('stream'):
            self.send_response(200)
            self.send_header('Content-Type','text/event-stream')
            self.end_headers()
            for part in ['选段', '讲解']:
                obj=dict(choices=[dict(delta=dict(content=part))])
                self.wfile.write(('data: '+json.dumps(obj)+'\n\n').encode())
            self.wfile.write(b'data: [DONE]\n\n')
            return
        if '举一反三' in calls[-1]:
            assert 'steer clear of' in calls[-1] and 'trouble' in calls[-1]
            content='## 重点表达\n避开，远离。'
        data=json.dumps(dict(choices=[dict(message=dict(role='assistant',content=content if isinstance(content,str) else json.dumps(content)),finish_reason='stop')])).encode()
        self.send_response(200)
        self.send_header('Content-Type','application/json')
        self.send_header('Content-Length',str(len(data)))
        self.end_headers()
        self.wfile.write(data)
runtime='windows-x64' if platform.system()=='Windows' else ('mac-aarch64' if platform.machine()=='arm64' else 'mac-x64')
svc=Path(sys.argv[1]).resolve()
with ThreadingHTTPServer(('127.0.0.1',11434),Mock) as server, tempfile.TemporaryDirectory(prefix='Lingua dictionary test ') as home:
    threading.Thread(target=server.serve_forever,daemon=True).start()
    with run(svc,runtime,home) as call:
        p=call('/ai/providers',dict(name='Mock',baseUrl='http://127.0.0.1:11434/v1',apiKey='test-only'))
        model=call('/ai/providers/'+p['id']+'/models',dict(modelIdentifier='mock'))
        def generate(word,status=None):
            return call('/dictionary/generate',dict(word=word,language='en',modelId=model['id']),status=status)
        assert generate('go')['lemma']=='go' and not calls
        saved=generate('steer well clear of these test hazards')
        assert 'steer well clear of these test hazards' in calls[0]
        assert len(saved['senses'])==2 and saved['source']['name']=='AI 补词'
        assert generate('STEER  well clear of these test hazards')['id']==saved['id'] and len(calls)==1
        path='/agent/subtitle-lessons'
        call('/library/local-files',dict(key='a2d73189-6236-4930-b55f-921875291423',filename='test.mp4',sizeBytes=1000,durationMs=9000))
        line=dict(videoId='1',startMs=1234,learningText='Steer clear of trouble.',nativeText='远离麻烦。',focus='steer clear of')
        lesson=call(path+'/explain',dict(line=line,question='怎么替换？',modelId=model['id']))
        assert '避开' in lesson['answer'] and not call(path)
        call(path,lesson)
        call(path,lesson)
        assert len(call(path))==1
        events=call(path+'/explain?stream=true',dict(line=line,question='',modelId=model['id']))
        assert ''.join(e.get('delta','') for e in events)=='选段讲解', events
        assert events[-1]['result']['answer']=='选段讲解'
        phrase=call('/dictionary/generate',dict(word='as far as I am concerned, this works',
            sentence='Well, as far as I am concerned, this works today.', language='en',modelId=model['id']))
        assert phrase['senses'][0]['definitionNative']=='就我而言'
        favorites='/documents/favorites'
        doc=call(favorites,{})
        assert doc['title']=='收藏文档' and call(favorites,{})['id']==doc['id']
        for text in ['First quote','Second quote\n第三行']:
            assert call(favorites,dict(text=text))['id']==doc['id']
        generate('notaterm',400)
        assert call('/dictionary/search?q=notaterm&match=EXACT')['total']==0
    with run(svc,runtime,home) as call:
        assert call('/dictionary/search?q=steer%20well%20clear%20of%20these%20test%20hazards&match=EXACT')['items'][0]==saved
        assert call(path)[0]['lesson']==lesson
        assert call(favorites,{})['id']==doc['id']
        lines=call('/documents/'+doc['id'])['content']['doc']['content']
        assert [line['content'][0]['text'] for line in lines if line['type']=='paragraph']==['First quote','Second quote','第三行']
        call('/documents/'+doc['id'],method='DELETE')
        assert call(favorites,dict(text='new'))['id']!=doc['id']
        call(path+'/'+lesson['id'],method='DELETE')
        assert not call(path)
        print('PASS persistence, duplicate, invalid, existing')
    server.shutdown()
