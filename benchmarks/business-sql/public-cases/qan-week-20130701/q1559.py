"""Offline, class-specific evidence; no query literal or user ID is emitted."""
import hashlib, json, re, sys, tarfile
from collections import Counter
from decimal import Decimal as D
from pathlib import Path
p=Path(__file__).parent
manifest=json.loads((p/'provenance.json').read_text())
root='percona-qan-api-'+manifest['commit'][:7]+'/'
with tarfile.open(sys.argv[1]) as t:
    def rows(n):
        b=t.extractfile(root+'test/qan/'+n+'.tab').read()
        assert hashlib.sha256(b).hexdigest()==manifest['source_sha256'][n]
        return [r.split('\t') for r in b.decode().splitlines()]
    samples=[r for r in rows('003/query_examples') if r[:2]==['1559','3']]
    metrics=[r for r in rows('003/query_class_metrics') if r[:2]==['1559','3']]
    row,=[r for r in rows('003/query_classes') if r[0]=='1559']
    plan=json.loads(t.extractfile(root+'app/controllers/agent/testdata/visual-explain.txt').read())
    assert row[1]=='9E437B2CBBB41257' and plan['Classic'][0]['Table']=='sbtest1'
    ddl=t.extractfile(root+'schema/pmm.sql').read().decode().split('CREATE TABLE IF NOT EXISTS query_class_metrics (')[1].split('PRIMARY KEY (')[0]
cols=[s.strip().split()[0] for s in ddl.splitlines() if s.strip() and not s.strip().startswith('--')]
def values(field):return [D(r[cols.index(field)]) for r in metrics if r[cols.index(field)]!='\\N']
def total(field):
    v=values(field);assert len(v)==len(metrics);return sum(v)
n=total('query_count');tm=total('Query_time_sum');examined=total('Rows_examined_sum');sent=total('Rows_sent_sum')
sizes=[]
for r in samples:
    match=re.fullmatch(r".*?\bIN\s*\(\s*(\d+(?:\s*,\s*\d+)*)\s*\)\s*;?\s*",r[6],re.I);assert match
    sizes.append(len(match[1].split(',')))
report={'query_id':row[1],'metric_buckets':len(metrics),'window_buckets':manifest['global_buckets'],'calls':int(n),'sum_ms':str(tm*1000),'mean_ms':str(round(tm*1000/n,6)),'window_calls_per_sec':str(round(n/D(604800),3)),'top20_time_pct':str(round(tm*100000/D(json.loads((p/'t1.json').read_text())['total_ms']),3)),'max_ms':str(max(values('Query_time_max'))*1000),'rows_examined':int(examined),'rows_sent':int(sent),'rows_examined_per_call':str(round(examined/n,6)),'buckets_with_equal_examined_and_sent':sum(x==y for x,y in zip(values('Rows_examined_sum'),values('Rows_sent_sum'))),'non_null_full_scan_buckets':len(values('Full_scan_sum')),'example_list_sizes':dict(Counter(sizes)),'unrelated_visual_explain_table':plan['Classic'][0]['Table']}
print(json.dumps(report,indent=2))
