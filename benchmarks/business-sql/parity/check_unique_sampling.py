"""I12: compare structural proof, observed counts and fixed ranking convention (never combine them)."""
import json
from pathlib import Path
from oracle_rewrites import BUILDS
HERE=Path(__file__).resolve().parent
def audit(d,version,*, soar_build="historical"):
    if d['mysql']!=version or d['soarSha256']!=BUILDS[soar_build]:raise ValueError('wrong baseline')
    rows={r['table']:r for r in d['cases']}
    if len(d['cases'])!=4 or set(rows)!={'ipk','iuk','inul','ipair'}:raise ValueError('lost key form')
    for table,r in rows.items():
        if r['fixedUniqueShortcut']!=(table!='ipair') or r['fixedEnteredCardinalityRoutine']!=(table=='ipair'):raise ValueError(table)
        for compat,field in [(False,'defaultPolicy'),(True,'explicitFixedPolicy')]:
            sample=r[field];structural=table in ('ipk','iuk');assumed=compat and table=='inul'
            probes=int(not structural and not assumed)
            if sample['reportedAggregateRequests']!=probes or sample['serverObservedAggregateQueries']!=probes:raise ValueError((table,field))
            if len(sample['uniqueColumns'])!=int(structural) or len(sample['assumptions'])!=int(assumed) or len(sample['counts'])!=probes:raise ValueError((table,field))
            if probes and (sample['counts'][0]['rows'],sample['counts'][0]['distinctNonNull'])!=(4,2):raise ValueError(table)
            if assumed and (sample['assumptions'][0]['rankingPercent']!=100 or sample['assumptions'][0]['measured'] is not False):raise ValueError(table)
if __name__=='__main__':
    for version in ('8.0.20','8.0.44'):audit(json.loads((HERE/'dual-mysql'/(version+'-unique-sampling.json')).read_text()),version)
    print("I12: four key forms, two explicit policies, two servers. Real aggregate submissions independently matched.")
