"""Offline structural checks; not a behavioral parity test."""
import csv, hashlib, re, sys, tarfile
from pathlib import Path
base=Path(__file__).resolve().parent
commit='c12ae96ca63adac5eda38ca07b6d0fdf33a8552b'
archive=Path(sys.argv[1])
assert hashlib.sha256(archive.read_bytes()).hexdigest()=='6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6'
def rows(name):
 with (base/name).open() as f:
  r=list(csv.reader(f))
 assert all(len(x)==len(r[0]) and all(x) for x in r[1:]);return r[1:]
with tarfile.open(archive) as t:
 # Keep the local lexical token classification locked to this vendored source, not MySQL's current reserved words.
 kw=t.extractfile(f'soar-{commit}/vendor/vitess.io/vitess/go/vt/sqlparser/token.go').read().decode()
 table=kw.split('var keywords = map[string]int{',1)[1].split('\n}',1)[0]
 keys=re.findall(r'^\s*"([a-z0-9_]+)":\s*(\w+),',table,re.M)
 assert len(keys)>300 and len(keys)==table.count('":') and all(v!='ID' for _,v in keys)
 assert (base.parents[2]/'src/main/resources/advisor/core/fixed-vitess-keywords.txt').read_text().splitlines()==sorted(k for k,_ in keys)
 for name,path,pattern in [('diagnostics.csv','advisor/rules.go',r'^\s*"([A-Z]+\.\d+|OK)": \{'),('rewrites.csv','ast/rewrite.go',r'^\s*Name:\s*"([a-z0-9]+)",')]:
  src=t.extractfile(f'soar-{commit}/{path}').read().decode()
  ids=set(re.findall(pattern,re.sub(r'/\*.*?\*/','',src,flags=re.S),re.M))-{'OK'}
  entries=rows(name);assert len(ids)==len(entries) and ids=={r[0] for r in entries}
  if name=='diagnostics.csv':
   levels=dict(re.findall(r'^\s*"([A-Z]+\.\d+)": \{\s*Item:\s*"\1",\s*Severity:\s*"(L\d+)"',re.sub(r'/\*.*?\*/','',src,flags=re.S),re.M))
   props=(base.parents[2]/'src/main/resources/advisor/cli/fixed-severity.properties').read_text().splitlines()
   assert set(levels)==ids and [line for line in props if not line.startswith('#')]==[k+'='+levels[k] for k in sorted(ids)]
  for r in entries:
   url=next(v for v in r if v.startswith('https://'));assert '"'+r[0]+'"' in '\n'.join(src.splitlines()[int(url.split('#L')[1])-1:][:3])
 for name in ('indexes.csv','dispatch.csv'):
  entries=rows(name);assert len(entries)==len({r[0] for r in entries})
  for r in entries:
   path,line=r[3].split(commit+'/')[1].split('#L');src=t.extractfile(f'soar-{commit}/{path}').read().splitlines()
   assert 0<int(line)<=len(src)
with (base/'workload-controls.csv').open() as f:
 for r in csv.DictReader(f):
  assert (r['callback'].split(':')[1] in r['located_workload_codes'].split('|'))==(r['expected']!='OK')
with (base/'workload-default.csv').open() as f,(base.parent/'soar-static-replay.csv').open() as s:
 left=list(csv.DictReader(f));right=list(csv.DictReader(s))
 assert len(left)==len(right)==349
 assert all((a['callback'],a['line'],a['expected'])==(b['function'],b['line'],b['upstream_expect']) for a,b in zip(left,right))
print('OK: registry sets, pinned source anchors, 349 fixture identities, default threshold controls')
expected={(g,r[0]):r[-1] for g in ('diagnostics','rewrites','indexes','dispatch') for r in rows(g+'.csv')}
current=rows('current-entrypoints.csv')
assert len(current)==len(expected) and {(r[0],r[1]):r[-1] for r in current}==expected
assert all(r[3] in {'workload','仅SDK','缺失','上游未启用','上游空操作'} for r in current)
print('OK:',len(current),'unique current entrypoints with original acceptance gates')
