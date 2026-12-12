"""Weigh only the evidence actually observed on archived example SQL, not client templates."""
import csv,json,sys
from decimal import Decimal as D
from pathlib import Path
p=Path(sys.argv[1]);load=lambda f:json.loads((p/f).read_text())
def rows(f):
    with (p/f).open() as fp:return list(csv.DictReader(fp))
report=load('t1.json'); selected=report['selected_ids']; weights={x['template_id']:D(x['total_ms']) for x in rows('top-templates.csv')}
def collect(name,field):
    data=rows(name);ans={x['id']:x[field] for x in data}
    assert len(ans)==len(data) and set(ans)==set(selected)
    return ans
guard=collect('example-guard.csv','fixture_online_guard');review=collect('example-review.csv','status')
def stats(fn):
    result={}
    for v in ('是','否','未评估'):
        ids=[i for i in selected if fn(i)==v];ms=sum((weights[i] for i in ids),D(0));result[v]=dict(ids=ids,n=len(ids),n_pct=format(D(100)*len(ids)/len(selected),'.2f'),ms=str(ms),ms_pct=format(100*ms/D(report['total_ms']),'.2f'))
    return result
print(json.dumps(dict(scope='archived representative statements only; not application SQL',calls=load('provenance.json')['selected_calls'],total_ms=report['total_ms'],
    online_guard=stats(lambda i:{'PASS':'是','REFUSED':'否'}[guard[i]]),
    sql_hit=stats(lambda i:{'FINDING':'是','NO_FINDING':'否','REJECTED':'未评估'}[review[i]]),
    plan_hit=stats(lambda i:'未评估'),full_rewrite=stats(lambda i:'否' if guard[i]=='REFUSED' else '未评估')),ensure_ascii=False,indent=2))
