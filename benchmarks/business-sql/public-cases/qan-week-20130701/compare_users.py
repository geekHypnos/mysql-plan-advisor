"""Read pinned QAN rows; never emit user IDs or sample literals."""
import hashlib, json, re, sys, tarfile
from pathlib import Path
from decimal import Decimal as D
from statistics import correlation, median
from datetime import datetime
base=Path(__file__).parent
manifest=json.loads((base/'provenance.json').read_text())
with tarfile.open(sys.argv[1]) as t:
    def rows(name):
        key='003/'+name
        data=t.extractfile('percona-qan-api-'+manifest['commit'][:7]+'/test/qan/'+key+'.tab').read()
        assert hashlib.sha256(data).hexdigest()==manifest['source_sha256'][key]
        return [s.split('\t') for s in data.decode().splitlines()]
    m=rows('query_class_metrics'); e=rows('query_examples')
result={}; buckets=[]; examples=[]
for id,pattern in [('1559',r"\bIN\s*\(\s*['\"]?(\d+)['\"]?\s*\)"),('1560',r"\bID\s*=\s*['\"]?(\d+)['\"]?")]:
    rr=[r for r in m if r[:2]==[id,'3']]
    b={r[2]:int(r[4]) for r in rr}; assert len(b)==len(rr); buckets.append(b)
    total=lambda i:sum(D(r[i]) for r in rr)
    calls=total(4);ms=1000*total(6)
    result['Q'+id]=dict(calls=int(calls),ms=str(ms),mean_ms=str(round(ms/calls,6)),examined=int(total(27)),sent=int(total(20)),examined_per_call=str(round(total(27)/calls,6)),equal_row_buckets=sum(r[20]==r[27] for r in rr),buckets=len(b))
    ex={r[2]:(datetime.fromisoformat(r[3]),int(re.search(pattern,r[6],re.I)[1])) for r in e if r[:2]==[id,'3']}
    examples.append(ex)
a,b=buckets;k=sorted(a.keys()&b.keys());x,y=examples; days=sorted(x.keys()&y.keys())
result['comparison']=dict(both_buckets=len(k),a_only=len(a.keys()-b.keys()),b_only=len(b.keys()-a.keys()),pearson=correlation([a[i] for i in k],[b[i] for i in k]),median_abs_count_diff=median(abs(a[i]-b[i]) for i in k),example_periods=len(days),same_user_example_pairs=sum(x[d][1]==y[d][1] for d in days))
print(json.dumps(result,indent=2))
