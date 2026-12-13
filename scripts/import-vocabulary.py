#!/usr/bin/env python3
"""Validate and import a trusted, licensed dictionary into the migrated MySQL database."""
import argparse
import csv
import json
import re
import subprocess
import sys
import tempfile
import unicodedata
from pathlib import Path
from urllib.parse import urlparse

CATEGORIES = {"PRIMARY", "JUNIOR", "SENIOR", "CET4", "CET6", "POSTGRAD", "IELTS", "TOEFL", "GENERAL"}


def text(value, field, limit=12000, required=False):
    if value is None and not required:
        return ""
    if not isinstance(value, str) or len(value) > limit or required and not value.strip():
        raise ValueError(f"{field} must be a string of at most {limit} characters")
    return value.strip()


def normalize(value):
    return " ".join(unicodedata.normalize("NFKC", value).replace("’", "'").lower().split())


def quote(value):
    if value is None:
        return "NULL"
    return "CONVERT(X'" + value.encode("utf-8").hex() + "' USING utf8mb4)"


def url(value, field, limit):
    value = text(value, field, limit)
    if value:
        parsed = urlparse(value)
        if parsed.scheme not in {"https", "http"} or not parsed.hostname or parsed.username or parsed.password:
            raise ValueError(f"{field} must be a public HTTP(S) address without embedded credentials")
    return value or None


def read_rows(path):
    with path.open(encoding="utf-8-sig", newline="") as handle:
        if path.suffix.lower() == ".json":
            payload = json.load(handle)
            rows = payload.get("entries") if isinstance(payload, dict) else payload
            if not isinstance(rows, list):
                raise ValueError("JSON must contain an entries array")
            return rows
        if path.suffix.lower() != ".csv":
            raise ValueError("input must be a UTF-8 CSV or JSON file")
        rows = []
        for row in csv.DictReader(handle):
            if None in row:
                raise ValueError("CSV row contains more columns than the header")
            rows.append({
                **row,
                "categories": (row.get("categories") or "").split("|") if row.get("categories") else [],
                "forms": [{"form": f, "type": "variant"} for f in (row.get("forms") or "").split("|") if f],
                "senses": [{
                    "partOfSpeech": row.get("partOfSpeech") or "—",
                    "definitionNative": row.get("definitionNative"),
                    "definitionLearning": row.get("definitionLearning"),
                }],
                "examples": [{
                    "learningText": row.get("exampleLearning"),
                    "nativeText": row.get("exampleNative"),
                }] if row.get("exampleLearning") else [],
                "collocations": (row.get("collocations") or "").split("|") if row.get("collocations") else [],
            })
        return rows


def items(row, key):
    value = row.get(key, [])
    if not isinstance(value, list) or len(value) > 200:
        raise ValueError(f"{key} must be a list with up to 200 elements")
    return value


def validate(row):
    if not isinstance(row, dict):
        raise ValueError("entry must be an object")
    lemma = text(row.get("lemma"), "lemma", 200, True)
    language = text(row.get("language") or "en", "language", 64)
    if not re.fullmatch(r"[a-zA-Z]{2,8}(?:-[A-Za-z0-9]{1,8})*", language):
        raise ValueError("language must be a BCP 47 tag")
    language = "-".join(
        part.lower() if index == 0 else part.upper() if len(part) == 2 else part.title() if len(part) == 4 else part.lower()
        for index, part in enumerate(language.split("-"))
    )
    key = text(normalize(lemma), "normalized lemma", 200, True)
    senses = []
    for sense in items(row, "senses"):
        native = text(sense.get("definitionNative"), "definitionNative")
        learning = text(sense.get("definitionLearning"), "definitionLearning")
        if not native and not learning:
            raise ValueError("each sense needs a definition")
        senses.append((text(sense.get("partOfSpeech") or "—", "partOfSpeech", 32), native, learning))
    forms = []
    for item in items(row, "forms"):
        form = text(item.get("form"), "form", 200, True)
        forms.append((form, text(normalize(form), "normalized form", 200, True), text(item.get("type") or "variant", "type", 32)))
    examples = [(text(ex.get("learningText"), "learningText", required=True), text(ex.get("nativeText"), "nativeText"))
                for ex in items(row, "examples")]
    categories = [text(value, "category", 32, True).upper() for value in items(row, "categories")]
    if set(categories) - CATEGORIES:
        raise ValueError("unsupported category: " + ", ".join(sorted(set(categories) - CATEGORIES)))
    return {
        "language": language, "lemma": lemma, "key": key, "senses": senses, "forms": forms,
        "examples": examples, "categories": categories,
        "phoneticUk": text(row.get("phoneticUk"), "phoneticUk", 180) or None,
        "phoneticUs": text(row.get("phoneticUs"), "phoneticUs", 180) or None,
        "audioUk": url(row.get("audioUk"), "audioUk", 1000),
        "audioUs": url(row.get("audioUs"), "audioUs", 1000),
        "collocations": [text(value, "collocation", 200, True) for value in items(row, "collocations")],
    }


def validated_rows(rows):
    entries, errors = {}, []
    for row_number, row in enumerate(rows, 1):
        try:
            entry = validate(row)
        except (ValueError, AttributeError) as exc:
            errors.append(f"entry {row_number}: {exc}")
            continue
        key = entry["language"], entry["key"]
        if key not in entries:
            entries[key] = entry
            continue
        previous = entries[key]
        for key in ("senses", "forms", "examples", "categories", "collocations"):
            previous[key].extend(entry[key])
    if errors:
        sample = "\n".join(errors[:30])
        raise ValueError(f"{len(errors)} invalid entries\n{sample}")
    if not entries:
        raise ValueError("input contains no dictionary entries")
    return entries.values()


def insert_many(out, table, columns, values):
    if values:
        print(f"INSERT INTO {table} ({columns}) VALUES " + ",".join(f"({value})" for value in values) + ";", file=out)


def write_sql(out, source, entries):
    name, version, license_name, source_url = map(quote, source)
    print(f"""SET NAMES utf8mb4;
START TRANSACTION;
INSERT INTO vocabulary_source(name,version,license,source_url,metadata_json)
VALUES({name},{version},{license_name},{source_url},JSON_OBJECT()) AS incoming
ON DUPLICATE KEY UPDATE id=LAST_INSERT_ID(vocabulary_source.id),license=incoming.license,source_url=incoming.source_url;
SET @source_id=LAST_INSERT_ID();""", file=out)
    for e in entries:
        values = ",".join(quote(e[key]) for key in ("language", "lemma", "key", "phoneticUk", "phoneticUs", "audioUk", "audioUs"))
        collocations = quote(json.dumps({"collocations": list(dict.fromkeys(e["collocations"]))}, ensure_ascii=False))
        print(f"""INSERT INTO dictionary_entry(language,lemma,normalized_lemma,phonetic_uk,phonetic_us,audio_uk,audio_us,source_id,metadata_json)
VALUES({values},@source_id,{collocations}) AS incoming ON DUPLICATE KEY UPDATE id=LAST_INSERT_ID(dictionary_entry.id),
    phonetic_uk=IF(dictionary_entry.source_id=@source_id,incoming.phonetic_uk,COALESCE(dictionary_entry.phonetic_uk,incoming.phonetic_uk)),
    phonetic_us=IF(dictionary_entry.source_id=@source_id,incoming.phonetic_us,COALESCE(dictionary_entry.phonetic_us,incoming.phonetic_us)),
    audio_uk=IF(dictionary_entry.source_id=@source_id,incoming.audio_uk,COALESCE(dictionary_entry.audio_uk,incoming.audio_uk)),
    audio_us=IF(dictionary_entry.source_id=@source_id,incoming.audio_us,COALESCE(dictionary_entry.audio_us,incoming.audio_us)),
    metadata_json=IF(dictionary_entry.source_id=@source_id,incoming.metadata_json,dictionary_entry.metadata_json);
SET @entry_id=LAST_INSERT_ID();
DELETE FROM dictionary_example WHERE entry_id=@entry_id AND source_id=@source_id;
DELETE FROM dictionary_sense WHERE entry_id=@entry_id AND source_id=@source_id;
DELETE FROM dictionary_form WHERE entry_id=@entry_id AND source_id=@source_id;
DELETE FROM dictionary_entry_category WHERE entry_id=@entry_id AND source_id=@source_id;""", file=out)
        insert_many(out, "dictionary_sense", "entry_id,part_of_speech,definition_native,definition_learning,sort_order,source_id", [
            f"@entry_id,{quote(pos)},{quote(native)},{quote(learning)},{idx},@source_id"
            for idx, (pos, native, learning) in enumerate(dict.fromkeys(e["senses"]), 1)
        ])
        seen_forms = set()
        forms = []
        for form, normalized, kind in e["forms"]:
            if (normalized, kind) not in seen_forms:
                seen_forms.add((normalized, kind))
                forms.append(f"@entry_id,{quote(form)},{quote(normalized)},{quote(kind)},@source_id")
        insert_many(out, "dictionary_form", "entry_id,form,normalized_form,form_type,source_id", forms)
        insert_many(out, "dictionary_example", "entry_id,learning_text,native_text,source_id", [
            f"@entry_id,{quote(learning)},{quote(native)},@source_id" for learning, native in dict.fromkeys(e["examples"])
        ])
        if e["categories"]:
            codes = ",".join(map(quote, dict.fromkeys(e["categories"])))
            print("INSERT INTO dictionary_entry_category(entry_id,category_id,source_id) "
                  f"SELECT @entry_id,id,@source_id FROM vocabulary_category WHERE code IN ({codes});", file=out)
    print("COMMIT;", file=out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path)
    parser.add_argument("--source", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--license", required=True)
    parser.add_argument("--source-url")
    parser.add_argument("--database", default="lingua")
    parser.add_argument("--defaults-extra-file", type=Path, help="MySQL client configuration for credentials")
    parser.add_argument("--mysql", default="mysql")
    parser.add_argument("--validate-only", action="store_true")
    args = parser.parse_args()
    try:
        source = (
            text(args.source, "source", 180, True), text(args.version, "version", 64, True),
            text(args.license, "license", 180, True), url(args.source_url, "source URL", 500),
        )
        rows = validated_rows(read_rows(args.file))
        if args.validate_only:
            print(f"Validated {len(rows)} unique entries")
            return 0
        command = [args.mysql]
        if args.defaults_extra_file is not None:
            command.append(f"--defaults-extra-file={args.defaults_extra_file}")
        command.extend(["--default-character-set=utf8mb4", "--batch", f"--database={args.database}"])
        with tempfile.TemporaryFile(mode="w+", encoding="utf-8") as sql:
            write_sql(sql, source, rows)
            sql.seek(0)
            subprocess.run(command, stdin=sql, check=True)
        print(f"Imported {len(rows)} unique entries")
        return 0
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        print(f"Import failed: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
