"""Exercise practice sources and durable bookmarks against a disposable packaged desktop library."""
import platform
import sys
import tempfile
import time
import uuid
from pathlib import Path
from smoke import run

service = Path(sys.argv[1]).resolve()
runtime = 'windows-x64' if platform.system() == 'Windows' else (
    'mac-aarch64' if platform.machine() == 'arm64' else 'mac-x64')
base = '/practice/rounds'
with tempfile.TemporaryDirectory(prefix='Lingua practice test ') as home:
    with run(service, runtime, home) as call:
        video = call('/library/local-files', dict(key=str(uuid.uuid4()), filename='test.mp4', sizeBytes=1200, durationMs=12000))
        track = call('/videos/'+video['id']+'/subtitle-tracks', dict(title='Practice', learningLanguage='en', nativeLanguage='zh-CN'))
        for i, (text, translation) in enumerate([('We ran out of time.', '没时间了。'), ('They give up easily.', '他们很容易放弃。')]):
            call('/subtitle-tracks/'+track['id']+'/segments', dict(startMs=i*3000, endMs=i*3000+2300,
                 learningText=text, nativeText=translation))
        segment = call('/subtitle-tracks/'+track['id']+'/segments')['items'][0]
        call('/favorite-lines/segments/'+segment['resourceId'], dict(revision=segment['revision']), 'PUT')
        for word in ['ability', 'steer clear of']:
            call('/wordbook', dict(lemma=word, language='en'))

        def draw(source, mode='self', scoped=False, only=False, topics=None, levels=None):
            settings = dict(sources=[source], modes=[mode], favoritesOnly=only, includeLocalMedia=True,
                            videoIds=[video['id']] if scoped else [], topicCodes=topics or [], levelCodes=levels or [])
            result = call(base+'/draw', dict(title='自测20261221', judgeMode='IMMEDIATE', requested=5, settings=settings))
            assert result['questions'] and all(q['mode']==mode for q in result['questions'])
            return result

        def material(result):
            return {q['item']['english'] for q in result['questions']}

        assert material(draw('WORDS', only=True)) == {'ability'}
        assert material(draw('PHRASES', only=True)) == {'steer clear of'}
        assert material(draw('LINES', scoped=True, only=True)) == {segment['learningText']}
        assert len(material(draw('LINES', 'en-zh', scoped=True))) == 2
        assert len(material(draw('LINES', 'listen-line', scoped=True))) == 2
        print('PASS favorite sources and bilingual / audio lines')
        for _ in range(100):
            if call('/dictionary/search?q=go&match=EXACT')['phraseImport'] == 'READY':
                break
            time.sleep(1)
        call('/wordbook', dict(lemma='time', language='en'))
        call('/wordbook', dict(lemma='run out of', language='en'))
        assert material(draw('WORDS', scoped=True, only=True)) == {'time'}
        assert material(draw('PHRASES', scoped=True, only=True)) == {'run out of'}
        assert material(draw('WORDS', scoped=True))
        assert {'run out of', 'give up'} <= material(draw('PHRASES', scoped=True))
        assert all(' ' not in item for item in material(draw('WORDS','fill', levels=['CET4'])))
        assert all(' ' in item for item in material(draw('PHRASES','listen-word', topics=['PHRASE_VERB'])))
        record = draw('PHRASES','zh-en')
        assert len(material(record)) == 5
        print('PASS video phrases, word level and phrase filters')
        key = record['summary']['id']
        path = base+'/'+key
        for number in (0,1,1):
            call(path+'/bookmarks/'+str(number), dict(favorite=True), 'PUT')
        call(path+'/bookmarks/6', dict(favorite=True), 'PUT', status=400)
        state = record['state']
        state['finished'] = True
        saved = call(path, dict(revision=record['revision'], state=state), 'PUT')
        assert saved['summary']['submitted'] and saved['summary']['favorite']
        assert saved['favoriteQuestions'] == [1]
        call(path+'/bookmarks/3', dict(favorite=True), 'PUT')
        call(path+'/bookmarks/1', dict(favorite=False), 'PUT')
    with run(service, runtime, home) as call:
        assert call(path)['favoriteQuestions'] == [3]
        assert [item['id'] for item in call(base+'?favoritesOnly=true')['items']] == [key]
        call(path, method='DELETE')
        call(path, status=404)
        assert not call(base+'?favoritesOnly=true')['items']
        print('PASS bookmarks, completion, restart and deletion')
