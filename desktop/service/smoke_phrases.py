"""Run with a packaged Service directory and a disposable dictionary (no network or model)."""
from collections import Counter
from pathlib import Path
import platform
import sys
import tempfile
import time
from urllib.parse import urlencode

from smoke import run

service = Path(sys.argv[1]).resolve()
runtime = 'windows-x64' if platform.system() == 'Windows' else (
    'mac-aarch64' if platform.machine() == 'arm64' else 'mac-x64')
folder = Path(__file__).resolve().parents[2] / 'backend/src/main/resources/dictionary'
expected = Counter()
unique = set()
for file in ('phrases.tsv', 'phrase-supplement.tsv'):
    for line in (folder / file).read_text(encoding='utf8').splitlines():
        key, definition, category = line.split('\t')
        assert key.lower() not in unique and ' ' in key and len(key) <= 200 and definition
        unique.add(key.lower())
        expected[category] += 1
    if file == 'phrases.tsv':
        last = key
expected['PHRASE_ALL'] = len(unique)
assert len(unique) > 100000


def search(call, term='', category='', match='EXACT'):
    return call('/dictionary/search?' + urlencode(dict(q=term, category=category, match=match, size=5)))


with tempfile.TemporaryDirectory(prefix='Lingua phrase test ') as home:
    with run(service, runtime, home) as call:
        assert expected.keys() <= {c['code'] for c in call('/dictionary/categories')}
        # The last technical expression acts as a low-cost readiness probe.
        deadline = time.monotonic() + 120
        while True:
            probe = search(call, last)
            assert probe['phraseImport'] != 'FAILED'
            if probe['phraseImport'] == 'READY' and probe['items']:
                break
            assert time.monotonic() < deadline, 'Phrase import timed out'
            time.sleep(1)
        for code, count in expected.items():
            actual = search(call, category=code)['total']
            print(code, actual, flush=True)
            assert actual == count, (actual, count)
        for term, lemma in [('STEER  clear of', 'steer clear of'), ('steered clear of', 'steer clear of'),
                            ('ran out of', 'run out of'), ('looked forward to', 'look forward to'),
                            ('at the end of the day', 'at the end of the day'), ('by and large', 'by and large'),
                            ('get the hang of', 'get the hang of'), ('went', 'go')]:
            entry = search(call, term)['items'][0]
            assert entry['lemma'] == lemma, (term, entry['lemma'])
            assert entry['senses'][0]['definitionNative']
        variants = search(call, 'looking forward to')['items']
        assert [entry['lemma'] for entry in variants[:2]] == ['looking forward to', 'look forward to']
        assert search(call, '期待', 'PHRASE_VERB', 'SMART')['total'] > 0
        assert not search(call, 'ran out of patience today')['items']
        item = search(call, 'steer clear of')['items'][0]
        assert item['entryType'] == 'phrase'
        assert '避开' in item['senses'][0]['definitionNative']
        call('/wordbook', dict(entryId=item['id'], lemma=item['lemma'], language='en'))
    with run(service, runtime, home) as call:
        assert search(call, category='PHRASE_ALL')['total'] == len(unique)
        assert search(call, 'steer clear of')['items'][0] == item
        assert item['id'] in call('/wordbook/favorites?entryIds=' + item['id'])
        print('PASS packaged phrases, categories, inflections, definitions and favorites across restarts')
