"""Exercise practice sources and durable bookmarks against a disposable packaged desktop library."""
import platform
import sys
import tempfile
import time
import uuid
from pathlib import Path
from urllib.parse import quote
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
            available = call(base+'/available', settings)
            assert available['maximum']==min(available['total'],5000) and available['total']>0
            result = call(base+'/draw', dict(title='自测20261221', judgeMode='IMMEDIATE',
                          requested=min(available['maximum'],5), settings=settings))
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
        mixed = dict(sources=['WORDS','PHRASES','LINES'], modes=['self','fill','listen-line','listen-word'],
                     videoIds=[], topicCodes=[], levelCodes=[], favoritesOnly=True, includeLocalMedia=True)
        available = call(base+'/available', mixed)
        assert available == dict(total=5, maximum=5), available
        payload = dict(title='跨来源', requested=5, settings=mixed, judgeMode='IMMEDIATE')
        call(base+'/draw', dict(payload, requested=6), status=400)
        sample = call(base+'/draw',payload)
        assert len(material(sample))==5 and len({q['mode'] for q in sample['questions']})>=3
        print('PASS distinct mixed count and limit')
        public = dict(mixed, sources=['WORDS','PHRASES'], modes=['en-zh','fill','self','listen-word'], favoritesOnly=False)
        available = call(base+'/available', public)
        assert available['total']>5000 and available['maximum']==5000, available
        print('Public material count',available)
        call(base+'/draw', dict(payload, settings=public,requested=5001), status=400)
        large = call(base+'/draw', dict(payload,title='五千题', settings=public,requested=5000))
        assert len(material(large)) == 5000
        assert {q['mode'] for q in large['questions']} == set(public['modes'])
        paper = base+'/'+large['summary']['id']
        state = large['state']
        for index,q in enumerate(large['questions']):
            state['statuses'][q['id']] = 'incorrect' if index%2 else 'correct'
            state['responses'][q['id']] = 'example answer ' * 5
        state['position']=4999
        state['finished']=True
        updated=call(paper+'/progress',dict(revision=large['revision'],state=state),'PUT')
        assert updated == {'revision':large['revision']+1,'submitted':True}
        call(paper+'/bookmarks/5000', dict(favorite=True),'PUT')
        results='/practice/results?q='+quote('五千题')
        assert call(results+'&result=correct')['total']==2500
        assert call(results+'&result=incorrect')['total']==2500
        assert call(results+'&material=PHRASES')['total']>0
        assert call(results+'&favorite=true')['items'][0]['number']==5000
        call('/practice/results/'+large['summary']['id']+'/5000',method='DELETE')
        assert call(results)['total']==4999
        assert call(paper)['state']==state
        print('PASS 5000 questions, progress, history filters and isolated removal')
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
        assert call(results)['total']==4999
        call(paper, method='DELETE')
        assert call(results)['total']==0
        assert call(path)['favoriteQuestions'] == [3]
        assert [item['id'] for item in call(base+'?favoritesOnly=true')['items']] == [key]
        call(path, method='DELETE')
        call(path, status=404)
        assert not call(base+'?favoritesOnly=true')['items']
        print('PASS bookmarks, completion, restart and deletion')
