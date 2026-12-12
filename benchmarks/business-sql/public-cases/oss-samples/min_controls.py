"""Create non-executable grammar probes for this pinned JOB corpus, not equivalent rewrites."""
import csv, hashlib, re, sys
from pathlib import Path

src, dst = map(Path,sys.argv[1:])
dst.mkdir(exist_ok=False)
identifier = r'[A-Za-z_][A-Za-z_0-9]*'
minimum = re.compile(rf'MIN\(({identifier}\.{identifier})\)(\s+AS\s+{identifier})', re.I)
with Path(__file__).with_name('job.csv').open() as manifest:
    for row in csv.DictReader(manifest):
        raw=(src/(row['id']+'.sql')).read_bytes()
        if hashlib.sha256(raw).hexdigest()!=row['sql_sha256']:raise ValueError(row['id'])
        head,body=raw.decode().split('\nFROM ',1)
        if not head.startswith('SELECT '):raise ValueError(head)
        # Assert the entire projection fits the restricted grammar before replacing it.
        items=[minimum.fullmatch(item.strip()) for item in head[7:].split(',')]
        if not all(items):raise ValueError(head)
        probe='SELECT '+', '.join(m[1]+m[2] for m in items)+'\nFROM '+body
        (dst/(row['id']+'.sql')).write_text(probe)
        # Second control only for exact line-start conjuncts present in this fixture.
        positive,n=re.subn(rf'^(  AND {identifier}\.{identifier}) NOT LIKE (?=\')',r'\1 LIKE ',probe,flags=re.M)
        if n:(dst/('positive-'+row['id']+'.sql')).write_text(positive)

for name,sql in {
    'plain-column':'SELECT t.id AS id FROM t',
    'min-column':'SELECT MIN(t.id) AS id FROM t',
    'two-tables':'SELECT t.id FROM t, u WHERE t.id=u.id',
    'two-tables-min':'SELECT MIN(t.id) FROM t, u WHERE t.id=u.id',
    'count-star':'SELECT COUNT(*) FROM t',
    'not-like':"SELECT id FROM t WHERE name NOT LIKE '%a%'",
    'like':"SELECT id FROM t WHERE name LIKE '%a%'",
    'unbound':'SELECT t.id FROM t WHERE t.id=?',
}.items():
    (dst/(name+'.sql')).write_text(sql)
