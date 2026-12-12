"""Read the current entrypoint matrix and attach measured, per-item offline evidence (not a release gate)."""
import csv
import json
from collections import Counter
from pathlib import Path
from check_levels import audit

HERE=Path(__file__).resolve().parent

def generate():
    cases=json.loads((HERE/'oracle-policy-levels.json').read_text())['fixtures']
    audit(cases)
    rewrites=json.loads((HERE/'rewrite-cli-offline.json').read_text())['fixtures']
    controls=json.loads((HERE/'rewrite-single-controls.json').read_text())['controls']
    with (HERE/'diagnostic-location-offsets.csv').open() as f: anchors=list(csv.DictReader(f))
    with (HERE/'current-entrypoints.csv').open() as f: inventory=list(csv.reader(f))[1:]
    rows=[]
    for family,rule,_,entry,*_ in inventory:
        if family=='diagnostics':
            hits=[(c,next((u['level'] for u in c['upstream'][0]['rules'] if u['id']==rule),None)) for c in cases]
            hits=[(c,lvl) for c,lvl in hits if lvl is not None]
            labels=sorted(set(lvl for _,lvl in hits))
            counts=Counter(r['comparison'] for r in anchors if r['rule']==rule)
            rows.append([family,rule,entry,len(hits),'|'.join(labels),'|'.join(c['fixtureId'] for c,_ in hits),
                         '|'.join(f'{k}:{v}' for k,v in sorted(counts.items())),
                         '仅阳性样本的编号和等级；独立反例、全局定位与动态条件另验' if hits else '本批没有该编号的阳性，不能判通过'])
        elif family=='rewrites':
            singles=[r for r in rewrites if r['rules']==[rule]]
            combos=[r for r in rewrites if len(r['rules'])>1 and rule in r['rules']]
            extra=[r for r in controls if r['control'].split(':')[0]==rule]
            counts=Counter(r['comparison'] for r in singles+extra)
            rows.append([family,rule,entry,len(singles)+len(extra),'','|'.join([f"rewrite_test.go:{r['line']}" for r in singles]+['control:'+r['control'] for r in extra]),
                        '|'.join(f'{k}:{v}' for k,v in sorted(counts.items())),
                        f'组合出现 {len(combos)} 次不算单规则通过；字典、执行结果与幂等性另验'])
    if len(rows)!=148 or len(set((r[0],r[1]) for r in rows))!=148: raise ValueError("lost inventory row")
    return rows

if __name__=='__main__':
    import sys
    w=csv.writer(sys.stdout,lineterminator='\n')
    w.writerow(['清单','编号','入口状态','本批独立上游阳性或单规则输入数','已核对上游等级','样本行','非零位置或单规则改写对照','边界'])
    w.writerows(generate())
