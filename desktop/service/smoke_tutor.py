"""Exercise the packaged Windows agent without user data or real model calls."""
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from pathlib import Path
import json, os, subprocess, sys, tempfile, threading, uuid
from unittest.mock import patch
from smoke import run, completed

calls=[]
class Mock(BaseHTTPRequestHandler):
    def do_POST(self):
        body=json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        messages=body['messages']
        assert messages[0]['role']=='system' and 'abandon' in messages[0]['content']
        assert messages[1]['role']=='user'
        prompt=messages[1]['content']
        calls.append(prompt)
        content='abandon 放弃' if body.get('stream') else json.dumps(dict(tool='HELP'))
        if 'would' in prompt and body.get('stream'): content='would 表示委婉请求'
        if 'Choose how to fulfill' in prompt and '工具恢复' in prompt: content=json.dumps(dict(tool='SEARCH_LESSONS',query='missing'))
        if 'decide the next tool' in prompt: content=json.dumps(dict(tool='FINISH' if 'LOOKUP_WORD' in prompt.split('Observations:')[-1] else 'LOOKUP_WORD',query='go'))
        if prompt.startswith('Translate the quoted subtitle'): content=json.dumps(dict(lines=['你好。']))
        data=json.dumps(dict(choices=[dict(message=dict(role='assistant',content=content),finish_reason='stop')])).encode()
        self.send_response(200)
        self.send_header('Content-Type','application/json')
        self.send_header('Content-Length',str(len(data)))
        self.end_headers()
        self.wfile.write(data)

svc=Path(sys.argv[1]).resolve()
with ThreadingHTTPServer(('127.0.0.1',11434),Mock) as server, tempfile.TemporaryDirectory(prefix='Tutor ') as home:
    threading.Thread(target=server.serve_forever,daemon=True).start()
    with patch.dict(os.environ,LINGUA_MEDIA_GRANTS=home,LINGUA_AGENT_RUNTIME="off"),run(svc,'windows-x64',home) as call:
        p=call('/ai/providers',dict(name='Mock',baseUrl='http://127.0.0.1:11434/v1',apiKey='test-only'))
        model=call('/ai/providers/'+p['id']+'/models',dict(modelIdentifier='mock'))
        def chat(mode='AUTO'):
            return '/agent/chats/'+call('/agent/chats',dict(title='Test',approval=mode,strength='BALANCED',modelId=model['id']))['id']
        path=chat()
        def turn(text,**extra):
            task=call(path+'/turns',dict(text=text,attachments=[],**extra))
            completed(call,task['activeTaskId'])
            result=call(path)
            print(text,result['messages'][-1]['text'][:120],flush=True)
            return result['messages'][-1]
        assert '放弃' in turn('abandon')['text'] and len(calls)==1
        assert 'abandon' in turn('加入生词本')['text']
        assert 'abandon' in call('/wordbook/highlights')['en']
        assert 'go' in turn('查词库 go')['text']
        assert '没有匹配' in turn('搜索字幕讲解 missing')['text']
        key=str(uuid.uuid4())
        media=Path(home)/'test.wav'
        subprocess.run(['powershell.exe','-NoProfile','-Command',
            "Add-Type -AssemblyName System.Speech; $voice=New-Object System.Speech.Synthesis.SpeechSynthesizer; $voice.SetOutputToWaveFile('test.wav'); $voice.Speak('Please open the window. Today is a beautiful day.'); $voice.Dispose()"],cwd=home,check=True)
        meta=dict(key=key,filename=media.name,sizeBytes=media.stat().st_size,durationMs=3000)
        video=call('/library/local-files',meta)
        assert video['id']==call('/library/local-files',meta)['id']
        path=chat()
        scene=dict(time='00:01',caption='Would you help me?',before='Excuse me.',after='Of course.',selection='Would')
        assert '委婉' in turn('为什么这里用 would 而不是 will？',contextVideoId=video['id'],scene=scene)['text']
        assert all(s in calls[-1] for s in scene.values())
        assert '读取权限' in turn('生成英文字幕')['text']
        (Path(home)/('1-'+key)).write_text(str(media),encoding='utf8')
        result=turn('生成英文字幕')
        assert result['details']['videoId']==video['id']
        status=call('/tasks/'+result['details']['taskId'])
        print('Recognition',status['status'],status.get('errorCode'),status.get('errorMessage'),flush=True)
        status=completed(call,result['details']['taskId'])
        print(call('/subtitle-tracks/'+result['details']['trackId']+'/segments')['items'][0]['learningText'])
        assert '已完成' in turn('好了吗？')['text']
        turn('翻译成中文')
        next_step=call(path)['pending']
        assert next_step and next_step['tool']=='TRANSLATE_SUBTITLES'
        completed(call,call(path+'/resolve',dict(pendingId=next_step['id'],decision='decline'))['activeTaskId'])
        path=chat()
        video=call('/library/local-files',dict(key=str(uuid.uuid4()),filename='manual.mp4',sizeBytes=1000,durationMs=3000))
        track=call('/videos/'+video['id']+'/subtitle-tracks',dict(title='Test',learningLanguage='en',nativeLanguage='zh-CN'))
        segments='/subtitle-tracks/'+track['id']+'/segments'
        call(segments,dict(startMs=500,endMs=1200,learningText='Hello.',nativeText='旧译文'))
        turn('把字幕翻译成中文',contextVideoId=video['id'],scene=dict(time='00:01'))
        pending=call(path)['pending']
        assert pending and pending['tool']=='TRANSLATE_SUBTITLES'
        assert call(segments)['items'][0]['nativeText']=='旧译文'
        completed(call,call(path+'/resolve',dict(pendingId=pending['id'],decision='approve'))['activeTaskId'])
        print(call(path)['messages'][-1]['text'])
        line=call(segments)['items'][0]
        assert line['learningText']=='Hello.' and line['nativeText']=='你好。' and line['startMs']==500,line
        path=chat()
        turn('测试工具恢复')
        assert any('decide the next tool' in s and '"tool":"LOOKUP_WORD"' in s.split('Observations:')[-1] for s in calls)
        result=turn('查词库 go')
        assert 'go' in result['text']
    server.shutdown()
    print('PASS tutor, tools, permissions, references and recognition')
