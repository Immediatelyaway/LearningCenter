"""Build only the public dictionary, never include a user's database."""
from pathlib import Path
import unicodedata
from collections import defaultdict
rows = defaultdict(list)
def add(table, *fields):
    rows[table].append('(' + ','.join('NULL' if v is None else "'" + str(v).replace("'", "''") + "'" for v in fields) + ')')
categories = dict(cet4='大学英语四级',cet6='大学英语六级',ielts='雅思',toefl='托福',gre='GRE',ky='考研英语',zk='中考英语',gk='高考英语',common='常用英语')
add('vocabulary_source(id,name,version,license,metadata_json)',1,'ECDICT','39cfb96','MIT','{}')
for i,(key,name) in enumerate(categories.items(),1):
    add('vocabulary_category(id,code,name,group_name)',i,key.upper(),name,'公共词库')
seen = set()
for i,line in enumerate((Path(__file__).resolve().parents[2]/'frontend/src/local/words.tsv').read_text().split('\n'),1):
    if not line: continue
    lemma,phonetic,definition,tags,changes,rank = line.split('\t')
    norm = unicodedata.normalize('NFKC',lemma).strip().lower()
    if norm in seen: continue
    seen.add(norm)
    add('dictionary_entry(id,language,lemma,normalized_lemma,phonetic_unspecified,source_id,metadata_json,frequency_rank)',i,'en',lemma,norm,phonetic or None,1,'{}',int(rank) or None)
    add('dictionary_sense(entry_id,part_of_speech,definition_native,definition_learning,sort_order,source_id)',i,'',definition.replace('\\r','').replace('\\n','\n'),'',1,1)
    for pair in set(changes.split('/')):
        if ':' in pair:
            kind,form=pair.split(':',1)
            if form: add('dictionary_form(entry_id,form,normalized_form,form_type,source_id)',i,form,form.lower(),kind,1)
    for n,tag in enumerate(categories,1):
        if tag in tags.split() or tag=='common' and 0<int(rank)<=3000:
            add('dictionary_entry_category(entry_id,category_id,source_id)',i,n,1)
for table,values in rows.items():
    for start in range(0,len(values),500):
        print('INSERT INTO',table,'VALUES',','.join(values[start:start+500])+';')
print('SHUTDOWN COMPACT;')
