"""Integration check against a packaged Service directory and a disposable data directory."""
import os
from unittest.mock import patch
import argparse, hashlib, json, platform, subprocess, tempfile, time, uuid
from contextlib import contextmanager
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, ProxyHandler, build_opener

@contextmanager
def run(service, runtime, home, verify_media=False):
    suffix = '.exe' if platform.system() == 'Windows' else ''
    cmd = [service/runtime/'jre/bin'/('java'+suffix), '-Xmx512m', '-jar', service/'service.jar', service, runtime, suffix]
    with subprocess.Popen(cmd, cwd=home, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as proc:
        try:
            port, ticket = proc.stdout.readline().decode().split()
            api = 'http://127.0.0.1:'+port+'/api/v1'
            client = build_opener(ProxyHandler({}))
            headers = {'Cookie':'LINGUA_APP='+ticket}

            def call(path, data=None, method=None, status=None, anonymous=False):
                h = {} if anonymous else headers.copy()
                if isinstance(data, bytes):
                    h.update({'X-Chunk-SHA256':hashlib.sha256(data).hexdigest(),'Content-Type':'application/octet-stream'})
                elif data is not None:
                    h['Content-Type']='application/json'
                    data=json.dumps(data).encode()
                try:
                    with client.open(Request(api+path,data,headers=h,method=method),timeout=10) as response:
                        assert not status, path
                        for cookie in response.headers.get_all('Set-Cookie') or []:
                            if cookie.startswith('LINGUA_SESSION='):
                                headers['Cookie']+='; '+cookie.split(';')[0]
                        if response.headers.get_content_type() == 'application/x-ndjson':
                            return [json.loads(line) for line in response]
                        return json.loads(response.read() or '{}').get('data')
                except HTTPError as e:
                    if e.code != status: raise AssertionError((path,e.code,e.read()[:150])) from e

            call('/users/me',status=403,anonymous=True)
            csrf=call('/auth/csrf')
            headers[csrf['headerName']]=csrf['token']
            def media_test(folder):
                token=str(uuid.uuid4())
                url=api+'/desktop-media/'+token
                media=folder/'测试 clip.mp4'
                media.write_bytes(bytes(range(256))*128)
                grant=folder/('play-1-'+token)
                grant.write_text(str(media.stat().st_size)+'\n'+str(media),encoding='utf-8')
                call('/desktop-media/'+token,status=403,anonymous=True)
                with client.open(Request(url,headers={**headers,'Range':'bytes=1023-2047'}),timeout=10) as response:
                    assert response.status==206 and response.headers['Content-Type']=='video/mp4'
                    assert response.read()==media.read_bytes()[1023:2048]
                media.write_bytes(b'changed')
                call('/desktop-media/'+token,status=404)
                grant.unlink()
                call('/desktop-media/'+token,status=404)
            if verify_media: media_test(Path(home))
            yield call
        finally:
            proc.stdin.close()
            proc.wait(timeout=60)

def completed(call, task):
    for _ in range(60):
        state=call('/tasks/'+task)
        if state['status']=='SUCCEEDED': return state
        assert state['status'] in ('QUEUED','RUNNING'),state.get('errorSummary')
        time.sleep(1)
    raise TimeoutError(task)

def check(service, sample):
    runtime = 'windows-x64' if platform.system()=='Windows' else (
        'mac-aarch64' if platform.machine()=='arm64' else 'mac-x64')
    lite = (service/'lite').exists()
    with tempfile.TemporaryDirectory(prefix='Lingua test ') as home:
        with patch.dict(os.environ, LINGUA_MEDIA_GRANTS=home), run(service,runtime,home,verify_media=True) as call:
            call('/users/me/preferences',{'theme':'dark'},'PATCH')
            for path in ('/documents','/agent/chats','/practice/rounds'):
                call(path,status=404 if lite else None)
            assert call('/ai/recognition-capabilities')['whisperEnabled']
            call('/agent/models')
            if not lite:
                chat = call('/agent/chats', dict(title='hello', approval='CHANGES', strength='BALANCED'))
                path = '/agent/chats/' + chat['id']
                turn = call(path + '/turns', dict(text='hello', attachments=[]))
                assert turn['chat']['busy'] and turn['activeTaskId']
                completed(call, turn['activeTaskId'])
                result = call(path)
                assert not result['chat']['busy'] and result['activeTaskId'] is None
                assert result['messages'][0]['text'] == 'hello'
                assert any(m['role'] == 'ASSISTANT' and m['text'] for m in result['messages'])
            call('/folders/tree')
            call('/library/local-files',dict(key=str(uuid.uuid4()),filename='test.mkv',sizeBytes=1000,durationMs=9000))
            assert call('/library/search',dict(keyword='test',recursive=True))['total']==1
            for pos in [500,1000]:
                call('/videos/1/study-progress',dict(positionMs=pos),'PUT')
            call('/learning-plans',dict(title='test',startDate='2026-12-01',dueDate='2026-12-30',videoIds=['1']))
            assert call('/learning-plans?from=2026-12-01&to=2026-12-31')[0]['title']=='test'
            call('/learning-plans/1')
            assert call('/dictionary/search?q=went&match=SMART')['items'][0]['lemma']=='go'
            assert call('/dictionary/search?q=%E5%AD%A6%E4%B9%A0&match=SMART')['total']
            assert call('/dictionary/search?category=CET4')['total']
            if sample:
                tool=service/runtime/('ffmpeg.exe' if runtime=='windows-x64' else 'ffmpeg')
                audio=subprocess.check_output([tool,'-v','error','-i',sample,'-t','15','-f','mp3','-'])
                call('/uploads',dict(filename='test.mp3',sizeBytes=len(audio),fingerprint='audio'))
                call('/uploads/1/parts/0',audio,'PUT')
                completed(call,call('/uploads/1/complete',{})['taskId'])
                result=call('/videos/2/recognitions',dict(learningLanguage='en',nativeLanguage='zh',
                    mode='ASR',options=dict(engine='WHISPER')))
                assert completed(call,result['taskId'])['segmentCount']>0
                assert call('/videos/2/subtitle-tracks')
        with patch.dict(os.environ, LINGUA_MEDIA_GRANTS=home), run(service,runtime,home,verify_media=True) as call:
            assert call('/users/me/preferences')['theme']=='dark'
            assert call('/videos/1/study-progress')['positionMs']==1000
            assert call('/study/recent')['items']
        print('Passed',service)

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('service',type=Path)
    parser.add_argument('--speech',type=Path,help='Short English audio sample')
    args=parser.parse_args()
    check(args.service.resolve(),args.speech)
