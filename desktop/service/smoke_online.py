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
        assert call(endpoint, dict(link=bili.replace('=2', '=3')))['created']
        assert call('/library/search', dict(keyword=bili, recursive=True))['total'] == 1
        assert call(endpoint, dict(link='https://youtu.be/abcdefghijk?t=2m15s'))['video']['online']['startSeconds'] == 135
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
        def helper(path, origin, code, key=launch.fragment):
            conn = HTTPConnection(launch.hostname, launch.port, timeout=4)
            try:
                conn.request('POST', path, headers={'Origin':origin,'X-Lingua-Share':key})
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
        call(bridge + capture['id'], method='DELETE')
        call(bridge + capture['id'], status=404)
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
        assert saved['online'] == video['online'] and saved['favorited']
        assert len(call(base + '/notes')) == len(call(base + '/subtitle-tracks')) == 1
        call(base, method='DELETE')
        call('/trash/video/' + video['id'], method='DELETE')
        assert call(endpoint, dict(link=bili))['created']
print('Online video checks passed')
