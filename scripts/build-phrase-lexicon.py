"""Build the public phrase dictionary from the same MIT ECDICT release as words.tsv.

Usage: python scripts/build-phrase-lexicon.py path/to/ecdict.csv
Keep dictionary/ECDICT-LICENSE.txt with the output. Update the importer's
source versions before distributing a changed dataset.
"""
import csv
import hashlib
import re
import sys
import unicodedata
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "backend/src/main/resources/dictionary"
SHA256 = "d1ecbdf9ee2b920afb6f430ca6b6bb9f559588cf0dff86e04bd255f9390843cc"
WORD = r"[a-z]+(?:['-][a-z]+)*"
PHRASE = re.compile(rf"{WORD}(?: {WORD}){{1,11}}")
HAN = re.compile(r"[\u3400-\u9fff]")
SPECIALTY = re.compile(r"^\[(?:医|化|计|经|法|电|机|建|数|天|解剖|物|生|地|商|航|军|药|植|动)\]")
POS = re.compile(r"^(?:(?:&\s*)?(?:na|n|un|ph|exclam|interj|vt?|vi|adv|adj|a|prep|pl|int|pron|conj|phr)\.\s*)+")
# Browsing hints only. Keep explicit classifications from the supplement first.
VERBS = set("""
act add aim allow answer ask back bank bear beat blow boil break bring brush build burn buy call calm
care carry catch check cheer clean clear climb close come count cover crack cross cry cut deal die do
draw dress drive drop eat end face fall feel fight figure fill find finish fit fix fly follow force get
give go grow hand hang head help hit hold hurry jump keep kick knock lay lead leave let lie lift light
line live lock look make meet mess mix move open pass pay pick play point pop pull push put reach read
ride roll round rub rule run rush save see send set settle shake shoot show shut sign sit slow sort speak
split stand start stay step stick stop strike switch take talk tear think throw tie touch track try turn
use wake walk wash watch wear wind wipe work write
""".split())
PARTICLES = set("""
about across after against ahead along apart around aside at away back behind by down for forward from
in into off on onto out over past round through to together under up upon with
""".split())
DAILY = set("""
i i'm i'll i've i'd according after ahead all almost along already always any anything anywhere around as at before behind
between beyond by despite don't during each either even every everyone everything for from good how if
in instead just last like many more most much my neither never no nobody not nothing of often on once
only other out over please quite rather right so some something sometimes still such than that the then
there these this those though through to too under until up very well what when where whether which
while who why with without you your
""".split())


def common_words():
    # Specialist compounds are numerous. Prefer useful ones built of familiar
    # words, including their inflections, over obscure names and Latin terminology.
    result = set()
    with (ROOT / "frontend/src/local/words.tsv").open(encoding="utf8") as src:
        for line in src:
            word, _, _, _, forms, rank = line.split("\t")
            if 0 < int(rank) <= 3000:
                result.add(word.lower())
                result.update(pair.partition(":")[2].lower() for pair in forms.split("/"))
    return result


def meaning(raw):
    glosses = []
    seen = set()
    for line in raw.replace(r"\r", "").replace(r"\n", "\n").splitlines():
        text = POS.sub("", " ".join(line.split())).strip()
        if not text or text.startswith(("[网络]", "[拉]", "[拉丁语]")):
            continue
        gloss = re.sub(r"^\[[^\]]+\]\s*", "", text)
        if not HAN.search(gloss) or gloss.startswith(("见 ", "同 ", "参见", "人名", "地名")):
            continue
        text = re.sub(r"[,;]\s*", lambda m: "，" if m[0][0] == "," else "；", text).strip("，； ")
        text = text.replace("...", "…")
        sense = re.sub(r"^\[[^\]]+\]\s*", "", text)
        if sense not in seen and "\\" not in text:
            seen.add(sense)
            glosses.append(text)
    return "；".join(glosses)


def classify(words, definition, common):
    if SPECIALTY.match(definition):
        return "TERM" if common.issuperset(words) else None
    if words[0] in VERBS and words[1] in PARTICLES:
        return "VERB"
    if words[0] in DAILY and (len(words) >= 3 or words[0] in {"how", "no", "not", "so", "very", "at", "by"}):
        return "DAILY"
    return "GENERAL"


def build(source):
    if hashlib.sha256(source.read_bytes()).hexdigest() != SHA256:
        raise ValueError("Expected ECDICT 39cfb967 ecdict.csv")
    common = common_words()
    rows = {}
    counts = Counter()
    for line in (OUT / "phrase-supplement.tsv").read_text(encoding="utf8").splitlines():
        key, text, category = line.split("\t")
        key = key.lower()
        assert key not in rows and PHRASE.fullmatch(key) and HAN.search(text)
        counts[category] += 1
        rows[key] = None
    with source.open(encoding="utf-8-sig", newline="") as src:
        reader = csv.reader(src)
        header = next(reader)
        w, t = header.index("word"), header.index("translation")
        for record in reader:
            if " " not in record[w]:
                continue
            # Require lower-case English words to avoid most proper names. Retain
            # contractions, possessives and hyphenated words. Fold standalone I.
            key = " ".join(unicodedata.normalize("NFKC", record[w]).replace("’", "'").split())
            key = re.sub(r"\bI\b", "i", key)
            if key in rows or len(key) > 200 or not PHRASE.fullmatch(key):
                continue
            if key in {"a amount of", "spill ver", "arose suspicion", "put one one's thinking cap"}:
                continue
            if re.search(r"\b([a-z]+) \1\b", key) and key not in {
                "so so", "bling bling", "bye bye", "chow chow", "ha ha", "ho ho", "long long ago",
                "night night", "now now", "que sera sera", "short short story", "tsk tsk",
            }:
                continue
            text = meaning(record[t])
            if not text:
                continue
            group = classify(key.split(), text, common)
            if group:
                category = "PHRASE_" + group
                counts[category] += 1
                rows[key] = (category, key, text)
    # Install useful expressions before technical entries, even on interrupted imports.
    order = {name: i for i, name in enumerate(["PHRASE_VERB", "PHRASE_DAILY", "PHRASE_GENERAL", "PHRASE_TERM"])}
    with (OUT / "phrases.tsv").open("w", encoding="utf8", newline="\n") as dest:
        for category, key, text in sorted(filter(None, rows.values()), key=lambda row: (order[row[0]], row[1])):
            display = re.sub(r"\bi\b", "I", key)
            print(display, text, category, sep="\t", file=dest)
    print(len(rows), "phrases including supplement:", dict(counts))


if __name__ == "__main__":
    build(Path(sys.argv[1]))
