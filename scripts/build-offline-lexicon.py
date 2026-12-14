"""Extract a compact offline EN/ZH lexicon from skywind3000/ECDICT
39cfb9672c0906b63569e0453c2e6abfb9ab182a. Keep its MIT notice with the data.
"""
import csv
from pathlib import Path
import sys

target = Path(__file__).resolve().parents[1] / "frontend/src/local/words.tsv"
with open(sys.argv[1], encoding="utf-8-sig", newline="") as src, target.open("w", encoding="utf8") as out:
    for row in csv.DictReader(src):
        rank = int(row["frq"] or 0)
        if not (row["tag"] or row["oxford"] or 0 < rank <= 20000):
            continue
        if not row["translation"] or not row["word"].strip():
            continue
        fields = [row[k] for k in ("word", "phonetic", "translation", "tag", "exchange")]
        print("\t".join(" ".join(s.split()) for s in fields) + "\t" + str(rank), file=out)
