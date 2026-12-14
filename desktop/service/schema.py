"""Generate the empty desktop v1 schema from server migrations through V32.
Existing libraries upgrade separately via desktop migrations, never replay this snapshot.
"""
from pathlib import Path
import re
root = Path(__file__).resolve().parents[2]
for version in range(1, 33):
    sql = next((root/'backend/src/main/resources/db/migration').glob(f'V{version}__*.sql')).read_text()
    for statement in re.sub(r'--.*', '', sql).split(';'):
        s = statement.strip()
        if not s.startswith(('CREATE TABLE ', 'CREATE INDEX ', 'CREATE VIEW ', 'ALTER TABLE ')):
            continue
        if 'FULLTEXT' in s or 'active_auto_slot' in s and version == 7:
            continue
        s = re.sub(r' (DEFAULT )?CHARACTER SET \w+| COLLATE \w+| UNSIGNED| STORED| VIRTUAL| AFTER notes', '', s)
        s = re.sub(r'\bJSON\b', 'VARCHAR', s)
        s = s.replace('IF(', 'CASEWHEN(')
        if s.startswith('ALTER TABLE '):
            table, changes = s.split(None, 3)[2:]
            for c in re.split(r',\s*(?=ADD |MODIFY |DROP )', changes):
                if c.startswith('DROP '):
                    continue
                if c.startswith('ADD INDEX '):
                    index, fields = c.split()[2], c[c.index('('):]
                    print(f'CREATE INDEX {index} ON {table} {fields};')
                else:
                    print('ALTER TABLE', table, re.sub(r'ADD UNIQUE KEY (\w+)',r'ADD CONSTRAINT \1 UNIQUE', c),';')
        else:
            print(s+';')
