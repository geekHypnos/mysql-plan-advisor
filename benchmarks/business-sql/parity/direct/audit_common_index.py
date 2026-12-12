"""Compare the reference DDL display, not physical advice or actual index benefit."""
import argparse
import hashlib
import json
import tempfile
from collections import Counter
from pathlib import Path
from replay_index_noenv import normalized, run_workload
from replay_noenv import read_cases

HERE = Path(__file__).resolve().parent


def audit(archive, jar, java):
    reference = (HERE/'index-common-cases.jsonl').read_bytes()
    records = [json.loads(line) for line in reference.splitlines()]
    join_ref = (HERE/'join-reference-controls.jsonl').read_bytes()
    joins = [json.loads(line) for line in join_ref.splitlines()]
    cases = read_cases(archive)
    all_cases = cases + [(i,r["sql"]) for i,r in enumerate(joins)]
    results = []
    with tempfile.TemporaryDirectory() as tmp:
        items = run_workload(all_cases, ['fixture']*len(all_cases), tmp, java, jar.resolve(),
                             '--soar-rule-policy', '--soar-index-advice')
        for ordinal, ((line, sql), ref, item) in enumerate(zip(all_cases, records+joins, items, strict=True)):
            if (ordinal if ordinal<len(cases) else ordinal-len(cases), sql) != (ref['ordinal'], ref['sql']):
                raise ValueError('reference input mismatch')
            row = dict(referenceStatus=ref['status'])
            row['sourceLine' if ordinal<len(cases) else 'joinControl']=line
            if ref['status'] == 'OBSERVED':
                displayed = []
                stage = item['indexAdvice']
                groups = [h['fixedReferenceTargets'] for h in stage['suggestions']]
                for target in stage.get('unattachedFixedReferences', []):
                    span=target['location']['span']
                    fragment=sql.encode('utf-16-le')[2*span['start']:2*span['end']].decode('utf-16-le')
                    if target['location']['source']!='example.query' or fragment.split('.')[-1].strip('`') != target['column']:
                        raise ValueError('unlocated join reference')
                for refs in [*groups, stage.get('unattachedFixedReferences', [])]:
                    for target in refs:
                        if target['comparisonOnly'] is not True or target['executed'] is not False:
                            raise ValueError('reference is not a comparison-only display')
                        displayed.append(normalized(target['ddlPreview']))
                actual, expected = Counter(displayed), Counter(map(normalized, ref['ddl']))
                row.update(matched=actual == expected, missing=sorted((expected-actual).elements()),
                           extra=sorted((actual-expected).elements()), referenceCount=sum(expected.values()))
            results.append(row)
    controls=results[len(cases):]
    results=results[:len(cases)]
    return dict(joinReferenceSha256=hashlib.sha256(join_ref).hexdigest(),joinControls=controls,jarSha256=hashlib.sha256(jar.read_bytes()).hexdigest(),
                referenceSha256=hashlib.sha256(reference).hexdigest(), liveMysql=False,
                observed=sum('matched' in r for r in results), matched=sum(r.get('matched', False) for r in results),
                rows=results)


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('archive','jar'):
        p.add_argument(name,type=Path)
    p.add_argument('--java',default='java')
    report = audit(**vars(p.parse_args()))
    print(json.dumps(report,indent=2))
    if len(report['rows']) != 85 or report['observed'] != 79 or report['matched'] != report['observed'] or len(report['joinControls'])!=8 or not all(r['matched'] for r in report['joinControls']):
        raise SystemExit('fixed no-environment DDL comparison changed')
