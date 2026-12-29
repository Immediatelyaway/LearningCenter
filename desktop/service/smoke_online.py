"""Offline checks for video links using a disposable desktop library. Pass the packaged Service directory."""
from pathlib import Path
import platform
import sys
import tempfile
import uuid
from urllib.parse import urlsplit
from http.client import HTTPConnection

from smoke import run

service = Path(sys.argv[1]).resolve()
runtime = 'windows-x64' if platform.system() == 'Windows' else (
    'mac-aarch64' if platform.machine() == 'arm64' else 'mac-x64')
endpoint = '/library/online-videos'
bili = 'https://www.bilibili.com/video/BV1xx411c7mD/?p=2'

with tempfile.TemporaryDirectory() as home:
    with run(service, runtime, home) as call:
        for bad in ['https://b23.tv@localhost/test', 'http://127.0.0.1:8080/',
                    'https://vimeo.com/1234/private', 'https://www.bilibili.com.invalid/video/av123',
                    'https://v.douyin.com:9999/abc/', 'https://b23.tv/../../a', bili + ' ' + bili]:
            call(endpoint, dict(link=bad), status=400)
        first = call(endpoint, dict(link='【测试视频】 ' + bili + '&t=35&spm_id_from=tracking', title='学习材料'))
        video = first['video']
        base = '/videos/' + video['id']
        assert first['created'] and video['online']['url'] == bili
        assert video['online']['startSeconds'] == 35 and '&p=2' in video['online']['embedUrl']
        assert not call(endpoint, dict(link=bili))['created']
        duplicate = call(endpoint, dict(link=bili + '&t=1m23s'))
        assert duplicate['openAtMs'] == 83000 and duplicate['video']['id'] == video['id']
        assert duplicate['video']['online']['startSeconds'] == 35
        assert call(endpoint, dict(link=bili.replace('=2', '=3')))['created']
        assert call('/library/search', dict(keyword=bili, recursive=True))['total'] == 1
        assert call(endpoint, dict(link='https://youtu.be/abcdefghijk?t=2m15s'))['video']['online']['startSeconds'] == 135
        for link, seconds in [
            ('https://youtu.be/abcde123456#t=1h2m3s', 3723),
            ('https://www.bilibili.com/video/av8123/?p=4&amp;t=45.51', 45),
            ('https://vimeo.com/56789#t=01:12', 72),
            ('https://player.vimeo.com/video/12345?h=abcd123456#t=145s', 145),
            ('https://www.youtube.com/watch?v=abcdef00000&t=999999', 0),
            ('https://www.douyin.com/video/7355012345678901267?t=60', 60),
        ]:
            parsed = call(endpoint, dict(link=link))['video']['online']
            assert parsed['startSeconds'] == seconds and 't=' not in parsed['url']
        season = call(endpoint, dict(link='https://player.bilibili.com/player.html?seasonId=567&t=30'))['video']['online']
        assert season['url'].endswith('/bangumi/play/ss567') and season['startSeconds'] == 30
        assert call(endpoint, dict(link='https://vimeo.com/1234'))['video']['online']['embedUrl'].endswith('/1234')
        hidden = call(endpoint, dict(link='https://vimeo.com/1234/abcde12345?token=discard'))['video']
        assert hidden['online']['embedUrl'].endswith('1234?h=abcde12345')
        assert 'abcde12345' not in hidden['title'] and 'token' not in hidden['online']['url']
        assert not call(endpoint, dict(link='https://player.vimeo.com/video/1234?h=abcde12345'))['created']
        episode = call(endpoint, dict(link='https://www.bilibili.com/bangumi/play/ep1234?t=55'))['video']
        assert 'episodeId=1234' in episode['online']['embedUrl'] and episode['online']['startSeconds'] == 55
        assert not call(endpoint, dict(link='https://www.bilibili.com/cheese/play/ep1234'))['video']['online'].get('embedUrl')
        assert call(endpoint, dict(link='https://www.douyin.com/jingxuan/7355012345678901235'))['video']['online']['url'].endswith('/video/7355012345678901235')
        assert call(endpoint, dict(link='https://b23.tv/abc'))['video']['online']['url'] == 'https://b23.tv/abc'
        short = call(endpoint, dict(link='复制打开抖音 https://v.douyin.com/abCD/ 复制此链接'))['video']
        assert not short['online'].get('embedUrl')
        path = '/videos/' + short['id'] + '/online-link'
        call(path, dict(link=bili), 'PUT', status=400)
        modal = 'https://www.douyin.com/?modal_id=7355012345678901234'
        restored = call(path, dict(link=modal), 'PUT')
        assert 'vid=7355012345678901234' in restored['online']['embedUrl']
        call(path, dict(link=modal), 'PUT', status=400)
        call(base + '/recognitions', dict(mode='ASR'), status=400)
        bridge = '/desktop/tab-audio/'
        capture = call(bridge + video['id'], {})
        call(bridge + video['id'], {}, status=409)
        launch = urlsplit(capture['href'])
        assert launch.hostname == '127.0.0.1' and not launch.query
        def helper(path, origin, code, key=launch.fragment, body=None, duration=None):
            conn = HTTPConnection(launch.hostname, launch.port, timeout=4)
            try:
                headers = {'Origin':origin,'X-Lingua-Share':key, 'Content-Type':'audio/webm'}
                if duration is not None:
                    headers['X-Duration-Ms'] = str(duration)
                conn.request('POST', path, body=body, headers=headers)
                response = conn.getresponse()
                assert response.status == code
                return response.read().decode()
            finally:
                conn.close()
        origin = 'http://' + launch.netloc
        helper('/source', origin, 403, 'invalid')
        helper('/source', 'https://example.invalid', 403)
        assert helper('/source', origin, 200) == bili
        helper('/api/v1/users/me', origin, 400)
        audio = b'\x1a\x45\xdf\xa3' + bytes(128)
        helper('/audio', origin, 400, body=audio)
        helper('/audio', origin, 400, body=audio, duration='abc')
        helper('/audio', origin, 400, body=bytes(128), duration=2000)
        helper('/audio', origin, 413, body=audio, duration=3600001)
        helper('/audio', origin, 413, body=audio, duration=999)
        helper('/audio', origin, 204, body=audio, duration=3600000)
        helper('/audio', origin, 409, body=audio, duration=5000)
        call(bridge + capture['id'], method='DELETE')
        call(bridge + capture['id'], status=404)
        assert call(base + '/playback')['online']['embedUrl']==video['online']['embedUrl']
        call(base + '/study-progress', dict(positionMs=5000,onlineDurationMs=75000), 'PUT')
        assert call(base)['durationMs']==75000
        call(base + '/study-progress', dict(positionMs=6400,onlineDurationMs=42000), 'PUT')
        assert call(base)['durationMs']==75000
        assert call('/study/recent')['items'][0]['positionMs']==6400
        call(base + '/favorite', dict(favorited=True), 'PUT')
        call(base + '/notes', dict(positionMs=2000, content='Test'))
        call(base + '/subtitle-tracks', dict(title='Test', learningLanguage='en', nativeLanguage='zh-CN'))
        file = dict(key=str(uuid.uuid4()), filename='demo.mp4', sizeBytes=5000, durationMs=60000)
        call(base + '/local-file', dict(file, filename='test.mp3'), 'PUT', status=400)
        attached = call(base + '/local-file', file, 'PUT')
        call(bridge + video['id'], {}, status=400)
        assert attached['localFileKey'] == file['key'] and attached['online'] == video['online']
        call(base + '/local-file', file, 'PUT', status=409)
    with run(service, runtime, home) as call:
        saved = call(base)
        assert saved['durationMs']==60000
        assert saved['online'] == video['online'] and saved['favorited']
        assert len(call(base + '/notes')) == len(call(base + '/subtitle-tracks')) == 1
        call(base, method='DELETE')
        call('/trash/video/' + video['id'], method='DELETE')
        assert call(endpoint, dict(link=bili))['created']
print('Online video checks passed')
