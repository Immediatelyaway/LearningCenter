#!/usr/bin/env python3
"""Validate a 1.0 vocabulary bundle and emit a transactional MySQL import to stdout."""
import argparse
from collections import Counter
import gzip
import json
from pathlib import Path
import sys
import unicodedata
from urllib.parse import urlsplit

from vocabulary_tag_policy import study_tags


NAME = "英语词汇库"
CATEGORY_ALIASES = {"junior_secondary": "JUNIOR", "senior_secondary": "SENIOR", "netem": "POSTGRAD"}
INFLECTIONS = {
    "past_tense": "过去式", "past_participle": "过去分词", "present_participle": "现在分词",
    "third_person_singular": "第三人称单数", "comparative": "比较级", "superlative": "最高级",
    "plural": "复数", "f": "变体",
}
RELATIONS = dict(zip(("p", "d", "i", "3", "r", "t", "s"), list(INFLECTIONS.values())))

STAGING = """
SET NAMES utf8mb4;
CREATE TEMPORARY TABLE bundle_sources (
    code VARCHAR(80) PRIMARY KEY, name VARCHAR(180) NOT NULL, version VARCHAR(64) NOT NULL,
    url VARCHAR(500), license VARCHAR(180) NOT NULL, metadata JSON NOT NULL, source_id BIGINT
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TEMPORARY TABLE bundle_categories (
    code VARCHAR(32) PRIMARY KEY, name VARCHAR(80) NOT NULL, description VARCHAR(200), group_name VARCHAR(80)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TEMPORARY TABLE bundle_entries (
    seq INT PRIMARY KEY, spelling VARCHAR(200) NOT NULL, word_key VARCHAR(200) NOT NULL,
    phonetic_uk VARCHAR(180), phonetic_us VARCHAR(180), phonetic_unspecified VARCHAR(180),
    frequency_rank INT UNSIGNED, metadata JSON NOT NULL, entry_id BIGINT,
    INDEX bundle_word_key (word_key)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TEMPORARY TABLE bundle_keys (
    word_key VARCHAR(200) PRIMARY KEY, canonical_seq INT NOT NULL, spelling_count INT NOT NULL
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TEMPORARY TABLE bundle_senses (
    seq INT NOT NULL, position INT NOT NULL, pos VARCHAR(32) NOT NULL,
    native_text TEXT NOT NULL, english_text TEXT NOT NULL, source_code VARCHAR(80) NOT NULL
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TEMPORARY TABLE bundle_forms (
    seq INT NOT NULL, owner_key VARCHAR(200), spelling VARCHAR(200) NOT NULL,
    form_key VARCHAR(200) NOT NULL, kind VARCHAR(32) NOT NULL
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TEMPORARY TABLE bundle_examples (
    seq INT NOT NULL, position INT NOT NULL, english_text TEXT NOT NULL, native_text TEXT NOT NULL,
    source_code VARCHAR(80) NOT NULL
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE TEMPORARY TABLE bundle_memberships (
    seq INT NOT NULL, category_code VARCHAR(32) NOT NULL, source_code VARCHAR(80) NOT NULL, study_visible BOOLEAN NOT NULL
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
"""

LOCK = """
CREATE TEMPORARY TABLE bundle_lock (acquired INT NOT NULL CHECK (acquired = 1));
INSERT INTO bundle_lock VALUES (GET_LOCK('lingua:dictionary:bundle', 30));
"""

REGISTER = """
INSERT INTO vocabulary_source(name,version,source_url,license,metadata_json)
SELECT name,version,url,license,metadata FROM bundle_sources
ON DUPLICATE KEY UPDATE source_url=bundle_sources.url, license=bundle_sources.license, metadata_json=bundle_sources.metadata;
UPDATE bundle_sources b JOIN vocabulary_source s ON s.name=b.name AND s.version=b.version SET b.source_id=s.id;
SET @bundle_id=(SELECT source_id FROM bundle_sources WHERE code='__bundle__');

INSERT INTO vocabulary_category(code,name,description,group_name)
SELECT code,name,description,group_name FROM bundle_categories
ON DUPLICATE KEY UPDATE name=bundle_categories.name, description=bundle_categories.description, group_name=bundle_categories.group_name;
"""

UPDATE_TAGS = """
-- The initial seed categories were only example data. A loaded entry's real sources take precedence.
UPDATE dictionary_entry_category c JOIN dictionary_entry e ON e.id=c.entry_id
SET c.study_visible=FALSE WHERE c.source_id=1 AND e.source_id=@bundle_id;
DELETE c FROM dictionary_entry_category c JOIN bundle_sources s ON s.source_id=c.source_id;
INSERT INTO dictionary_entry_category(entry_id,category_id,source_id,study_visible)
SELECT e.entry_id,c.id,s.source_id,MIN(t.study_visible)
FROM bundle_memberships t JOIN bundle_entries e ON e.seq=t.seq
JOIN vocabulary_category c ON c.code=t.category_code JOIN bundle_sources s ON s.code=t.source_code
WHERE e.entry_id IS NOT NULL
GROUP BY e.entry_id,c.id,s.source_id;
"""

MAP_ENTRIES = """
UPDATE bundle_entries b JOIN dictionary_entry d ON d.language=@language AND d.normalized_lemma=b.word_key
SET b.entry_id=d.id;
"""

APPLY = """
INSERT INTO bundle_keys
SELECT word_key, COALESCE(MIN(CASE WHEN word_key = spelling THEN seq END), MIN(seq)), COUNT(*)
FROM bundle_entries GROUP BY word_key;
""" + LOCK + "START TRANSACTION;\n" + REGISTER + """
INSERT INTO dictionary_entry(language,lemma,normalized_lemma,phonetic_uk,phonetic_us,phonetic_unspecified,frequency_rank,source_id,metadata_json)
SELECT @language,b.spelling,k.word_key,b.phonetic_uk,b.phonetic_us,b.phonetic_unspecified,b.frequency_rank,@bundle_id,b.metadata
FROM bundle_keys k JOIN bundle_entries b ON b.seq=k.canonical_seq
ON DUPLICATE KEY UPDATE
    source_id=IF(dictionary_entry.source_id=1,@bundle_id,dictionary_entry.source_id),
    phonetic_uk=COALESCE(dictionary_entry.phonetic_uk,b.phonetic_uk),
    phonetic_us=COALESCE(dictionary_entry.phonetic_us,b.phonetic_us),
    phonetic_unspecified=COALESCE(b.phonetic_unspecified,dictionary_entry.phonetic_unspecified),
    frequency_rank=COALESCE(b.frequency_rank,dictionary_entry.frequency_rank),
    metadata_json=JSON_MERGE_PATCH(dictionary_entry.metadata_json,b.metadata);
""" + MAP_ENTRIES + """
UPDATE dictionary_entry d JOIN (
    SELECT b.entry_id, JSON_ARRAYAGG(b.spelling) AS spellings, JSON_ARRAYAGG(b.metadata) AS variants
    FROM bundle_entries b JOIN bundle_keys k ON k.word_key=b.word_key AND k.spelling_count>1
    GROUP BY b.entry_id
) collision ON d.id=collision.entry_id
SET d.metadata_json=JSON_SET(d.metadata_json,'$.spellings',collision.spellings,'$.variants',collision.variants);

DELETE e FROM dictionary_example e JOIN bundle_sources s ON s.source_id=e.source_id;
DELETE s FROM dictionary_sense s JOIN bundle_sources b ON b.source_id=s.source_id;
DELETE f FROM dictionary_form f JOIN bundle_sources s ON s.source_id=f.source_id;

INSERT INTO dictionary_sense(entry_id,part_of_speech,definition_native,definition_learning,sort_order,source_id)
SELECT e.entry_id,s.pos,s.native_text,s.english_text,(s.seq-1)*1000+s.position,b.source_id
FROM bundle_senses s JOIN bundle_entries e ON e.seq=s.seq JOIN bundle_sources b ON b.code=s.source_code;
INSERT INTO dictionary_example(entry_id,learning_text,native_text,source_id)
SELECT e.entry_id,x.english_text,x.native_text,b.source_id
FROM bundle_examples x JOIN bundle_entries e ON e.seq=x.seq JOIN bundle_sources b ON b.code=x.source_code
ORDER BY x.seq,x.position;
INSERT INTO dictionary_form(entry_id,form,normalized_form,form_type,source_id)
SELECT COALESCE(base.id,e.entry_id),MIN(f.spelling),f.form_key,f.kind,@bundle_id
FROM bundle_forms f JOIN bundle_entries e ON e.seq=f.seq
LEFT JOIN dictionary_entry base ON base.language=@language AND base.normalized_lemma=f.owner_key
WHERE f.owner_key IS NULL OR base.id IS NOT NULL
GROUP BY COALESCE(base.id,e.entry_id), f.form_key, f.kind;
""" + UPDATE_TAGS + """
COMMIT;
DO RELEASE_LOCK('lingua:dictionary:bundle');
SELECT COUNT(*) AS source_records, COUNT(DISTINCT entry_id) AS dictionary_entries FROM bundle_entries;
"""

REFRESH_TAGS = LOCK + """
-- This mode requires that the bundle version has already been loaded.
INSERT INTO bundle_lock SELECT EXISTS (
    SELECT 1 FROM bundle_sources b JOIN vocabulary_source s ON s.name=b.name AND s.version=b.version
    WHERE b.code='__bundle__'
);
START TRANSACTION;
""" + REGISTER + MAP_ENTRIES + """
INSERT INTO bundle_lock SELECT COUNT(*) > 0 AND COUNT(*) = COUNT(entry_id) FROM bundle_entries;
""" + UPDATE_TAGS + """
COMMIT;
DO RELEASE_LOCK('lingua:dictionary:bundle');
SELECT COUNT(DISTINCT entry_id) AS tagged_dictionary_entries FROM bundle_entries;
"""


def encoded(value):
    return json.dumps(value, separators=(",", ":"), ensure_ascii=False)


def quote(value):
    if value is None:
        return "NULL"
    if isinstance(value, int):
        return str(value)
    return "CONVERT(X'" + value.encode("utf-8").hex() + "' USING utf8mb4)"


def normalize(value):
    return " ".join(unicodedata.normalize("NFKC", value).replace("’", "'").lower().split())


def valid_text(value, limit, label):
    if not isinstance(value, str) or len(value) > limit:
        raise ValueError(f"{label} 必须是长度不超过 {limit} 的文本")
    return value


def source_url(value):
    if value and len(value) <= 500:
        parsed = urlsplit(value)
        if parsed.scheme in {"https", "http"} and parsed.hostname and not (parsed.username or parsed.password):
            return value
    return None


def category_code(tag):
    return CATEGORY_ALIASES.get(tag, tag.upper())


def tuples_to_sql(out, table, rows):
    if rows:
        values = (",".join(map(quote, row)) for row in rows)
        out.write(f"INSERT INTO {table} VALUES (" + "),\n(".join(values) + ");\n")


def read_header(handle):
    line = handle.readline().strip()
    if not line.endswith('"entries":['):
        raise ValueError("需要 1.0 词库导出格式，包含首行元数据和逐行词条")
    header = json.loads(line + "]}")
    if header.get("schema_version") != "1.0":
        raise ValueError("词库 schema_version 必须为 1.0")
    version = valid_text(header["metadata"]["data_version"], 30, "data_version")
    language = header["metadata"]["entry_language"]
    if language != "en":
        raise ValueError("当前词库导入格式仅支持英语词条")
    return header, version, language


def registry(header, version):
    metadata = {key: value for key, value in header.items() if key != "entries"}
    name = NAME
    sources = [("__bundle__", name, version, None, "多来源，见数据包署名和许可", encoded(metadata), None)]
    for code, source in header["sources"].items():
        sources.append((code, source["name"], valid_text(version + "/" + code, 64, "来源版本"),
                        source_url(source.get("url")), source["license"], encoded(source), None))
    sources.append(("__review__", "映语词库领域复核", version + "/study-review", None, "本项目编制",
                    encoded({"scope": "复核通用英语与专业领域的区分，保留原始词表收录关系"}), None))
    categories = [
        (category_code(tag), info["label_zh"],
         ("第三方雅思备考参考词，筛选时略去基础词。" + (info.get("scope") or ""))[:200]
         if category_code(tag) == "IELTS" else (info.get("scope") or "")[:200] or None,
         info.get("category"))
        for tag, info in header["tag_catalog"].items()
    ]
    return sources, categories, {row[0] for row in categories}


def collect(entry, seq, header, catalog_codes, tables, stats, refresh_tags):
    word = valid_text(entry["word"], 200, "word")
    word_key = valid_text(normalize(word), 200, "normalized word")
    if not word_key:
        raise ValueError("词条为空")
    memberships = collect_tags(entry, seq, word_key, header, catalog_codes, stats)
    tables["bundle_memberships"].extend(memberships)
    stats["entries"] += 1
    stats["senses"] += len(entry["senses"])
    if refresh_tags:
        if memberships:
            tables["bundle_entries"].append((seq, word, word_key, None, None, None, None, "{}", None))
        return
    original_id = valid_text(entry["id"], 80, "id")
    pronunciations = {}
    for pronunciation in entry.get("pronunciations", []):
        ipa = valid_text(pronunciation["ipa"], 180, "IPA")
        pronunciations.setdefault(pronunciation["region"], ipa)
    frequency = entry.get("frequency", {})
    rank = frequency.get("bnc_rank") or frequency.get("frq_rank")
    rank = rank if isinstance(rank, int) and rank > 0 else None
    metadata = {
        "sourceWordId": original_id, "spelling": word, "entryType": entry["type"], "dataStatus": entry["data_status"],
        "spellings": [word],
    }
    for key in ("lemma", "lemma_id", "pronunciations", "frequency", "reference"):
        if key in entry:
            metadata[key] = entry[key]
    tables["bundle_entries"].append((
        seq, word, word_key, pronunciations.get("uk"), pronunciations.get("us"),
        pronunciations.get("unspecified"), rank, encoded(metadata), None,
    ))
    sources = header["sources"]
    positions = header["pos_catalog"]
    senses = entry["senses"]
    if len(senses) >= 999:
        raise ValueError("单一源词条的义项超过 998 条")
    for index, sense in enumerate(senses, 1):
        labels = [positions[pos]["label_zh"] for pos in sense["pos"]]
        pos = valid_text(" / ".join(labels), 32, "词性") or "—"
        source = sense["source_id"]
        if source not in sources:
            raise ValueError(f"找不到义项来源 {source}")
        tables["bundle_senses"].append((seq, index, pos, sense["meaning_zh"], "", source))
        for example in sense.get("examples", []):
            tables["bundle_examples"].append((seq, index, example.get("en", ""), example.get("zh", ""), source))
            stats["examples"] += 1
    definition = entry.get("definition_en")
    if definition:
        source = definition["source_id"]
        if source not in sources:
            raise ValueError(f"找不到英文释义来源 {source}")
        tables["bundle_senses"].append((seq, 999, "—", "", definition["text"], source))
        stats["english"] += 1
    forms = entry.get("forms", {})
    for kind, label in INFLECTIONS.items():
        if (value := forms.get(kind)) and (form_key := normalize(value)) and form_key != word_key:
            tables["bundle_forms"].append((seq, None, value, form_key, label))
    base = entry.get("lemma") or forms.get("source_lemma")
    if base and (lemma_key := normalize(base)) != word_key:
        kind = RELATIONS.get(forms.get("relation_to_lemma"), "变体")
        tables["bundle_forms"].append((seq, lemma_key, word, word_key, kind))


def collect_tags(entry, seq, word_key, header, catalog_codes, stats):
    tags = entry["tags"]
    visible, additions = study_tags(entry, word_key, {category_code(tag["tag_id"]) for tag in tags})
    memberships = []
    for tag in tags:
        code = category_code(tag["tag_id"])
        if tag["tag_id"] not in header["tag_catalog"]:
            raise ValueError(f"找不到词表标签 {tag['tag_id']}")
        evidence = {item["source_id"] for item in tag["evidence"]}
        if not evidence <= header["sources"].keys():
            raise ValueError(f"找不到词表来源 {evidence - header['sources'].keys()}")
        for source in sorted(evidence or {"__bundle__"}):
            memberships.append((seq, code, source, int(code in visible)))
        stats["tags"] += 1
        stats["evidence"] += len(tag["evidence"])
        if code not in visible:
            stats["suppressed"] += 1
    for code in sorted(additions & catalog_codes):
        memberships.append((seq, code, "__review__", 1))
        stats["reviewed_additions"] += 1
    return memberships


def import_bundle(path, out, refresh_tags=False):
    stats = Counter()
    with gzip.open(path, "rt", encoding="utf-8-sig") as handle:
        header, version, language = read_header(handle)
        sources, categories, catalog_codes = registry(header, version)
        tables = {name: [] for name in ("bundle_entries", "bundle_senses", "bundle_forms",
                                       "bundle_examples", "bundle_memberships")}
        if out:
            out.write(STAGING)
            out.write(f"SET @language={quote(language)};\n")
            tuples_to_sql(out, "bundle_sources", sources)
            tuples_to_sql(out, "bundle_categories", categories)

        needs_record = False
        closed = False
        for line_number, line in enumerate(handle, 2):
            item = line.strip()
            if item == "]}":
                if needs_record:
                    raise ValueError(f"第 {line_number} 行的词条数组有额外逗号")
                closed = True
                break
            if not item:
                continue
            if stats["entries"] and not needs_record:
                raise ValueError(f"第 {line_number} 行前缺少逗号")
            needs_record = item.endswith(",")
            try:
                collect(json.loads(item.removesuffix(",")), stats["entries"] + 1, header, catalog_codes, tables, stats, refresh_tags)
            except (ValueError, KeyError, TypeError, AttributeError) as error:
                raise ValueError(f"第 {line_number} 行词条无效：{error}") from error
            if stats["entries"] % 1000 == 0:
                for name, rows in tables.items():
                    if out:
                        tuples_to_sql(out, name, rows)
                    rows.clear()
        if not closed or any(line.strip() for line in handle):
            raise ValueError("词库数据不完整或数组结束后仍有内容")
        declared = header["metadata"]
        expected = {"entries": "word_count", "senses": "sense_count", "evidence": "tag_evidence_count"}
        for key, count_field in expected.items():
            if stats[key] != declared[count_field]:
                raise ValueError(f"{count_field} 与实读数据不符：{declared[count_field]} / {stats[key]}")
        if not stats["entries"] or len(categories) != declared["tag_count"] or len(header["sources"]) != declared["source_count"]:
            raise ValueError("词库词条、词表或来源总数不符")
        if out:
            for name, rows in tables.items():
                tuples_to_sql(out, name, rows)
            out.write(REFRESH_TAGS if refresh_tags else APPLY)
    stats.update(categories=len(categories), sources=len(header["sources"]))
    return dict(stats)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path, help="用户提供的 1.0 .json.gz 文件")
    parser.add_argument("--validate-only", action="store_true", help="只检查格式及数量，不输出 SQL")
    parser.add_argument("--refresh-tags", action="store_true", help="用同版本数据包重算学习标签，不重导释义或词条")
    args = parser.parse_args()
    try:
        counts = import_bundle(args.file, None if args.validate_only else sys.stdout, args.refresh_tags)
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(f"导入中止：{error}", file=sys.stderr)
        return 1
    print(encoded(counts), file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
