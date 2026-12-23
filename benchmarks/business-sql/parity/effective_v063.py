"""Join actual packaged controls to the pinned ledger. Do not export example SQL."""
from collections import Counter, defaultdict
from pathlib import Path
import json
import os
import check_diagnostic_pairs as pairs
import soar_v062 as pinned

EXCLUDED = {'JOI.003','JOI.004','innull','or2union','join2sub'}


def classify(ledger, controls, jar):
    if controls['jarSha256'] != jar or controls['soarSha256'] != pinned.REBUILT or controls['commit'] != pinned.COMMIT:
        raise ValueError('wrong build')
    observed = defaultdict(dict)
    for case in controls['cases']:
        key, polarity = case['rule'], case['positive']
        if polarity in observed[key] or type(polarity) is not bool:
            raise ValueError('duplicate polarity')
        observed[key][polarity] = case['problems']
    if set(observed) != set(pairs.PAIRS) or any(len(v)!=2 for v in observed.values()):
        raise ValueError('missing polarity')
    rows = {}
    inactive = set()
    for item in ledger:
        cat, key = item['category'], item['key']
        if item['entry'] != 'workload':
            inactive.add(key)
            continue
        if (cat,key) in rows:
            raise ValueError('duplicate id')
        row = rows[cat,key] = dict(category=cat,key=key,source='HISTORICAL',status='INSUFFICIENT',
            reference='ledger/release-rows.json',action='RETEST',mode='workload')
        if cat=='diagnostics' and key in observed:
            failures = [problem for problems in observed[key].values() for problem in problems]
            row.update(source='CURRENT_CLI',mode='isolated offline workload',reference='check_diagnostic_pairs.audit:'+key,
                       status='PARTIAL' if failures else 'VERIFIED', differences=failures,
                       action='REVIEW' if failures else 'REGRESSION')
    if inactive!=EXCLUDED or Counter(k[0] for k in rows)!=dict(diagnostics=123,rewrites=20,indexes=21,dispatch=19):
        raise ValueError('effective ledger drift')
    return list(rows.values())


def collect(binary, jar):
    build = pinned.sha(jar)
    ledger = pinned.summary(pinned.history(),build)['historicalLedger']
    audit = pairs.audit(binary, jar, 'java', isolated=True, rebuilt=True)
    rows = classify(ledger,audit,build)
    return dict(commit=pinned.COMMIT,jarSha256=build,soarSha256=pinned.REBUILT,
                excluded=sorted(EXCLUDED),counts=Counter(r['status'] for r in rows),rows=rows)


if __name__=='__main__':
    import sys
    print(json.dumps(collect(Path(os.environ['MPA_SOAR_ORACLE']),Path(sys.argv[1])),indent=2))
