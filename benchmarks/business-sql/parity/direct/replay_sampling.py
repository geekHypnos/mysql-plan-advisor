"""I11/I12: compare current sampling decisions, not SQL rows invented from a digest."""
import hashlib,json,os,shutil,subprocess,tempfile
from pathlib import Path
from check_unique_sampling import audit
REFERENCE=Path(__file__).with_name('SamplingReplay.java')


def verify(rows):
    archives={}
    if len(rows)!=14:raise ValueError('incomplete sampling transcript')
    for version in ('8.0.20','8.0.44'):
        src=REFERENCE.parents[1]/'dual-mysql'/f'{version}-unique-sampling.json'
        raw=src.read_bytes();doc=json.loads(raw);audit(doc,version)
        archives[version]=hashlib.sha256(raw).hexdigest()
        baseline={(c['table'],fixed):c[key] for c in doc['cases'] for fixed,key in
                  ((False,'defaultPolicy'),(True,'explicitFixedPolicy'))}
        for r in rows[:8]:
            ref=baseline.pop((r['table'],r['fixed']))
            for a,b in [('aggregateRequests','reportedAggregateRequests'),('observedRequests','serverObservedAggregateQueries'),
                        ('counts','counts'),('uniqueColumns','uniqueColumns'),('fixedPolicyAssumptions','assumptions')]:
                if r[a]!=ref[b]:raise ValueError((version,r['table'],a))
        if baseline:raise ValueError('missing unique-key policy')
    expected=[(4,25,[['k','z']]),(4,25.01,[['k']]),(4,75,[['k']]),(4,75.01,[]),(0,100,[['z','k']]),(5,100,[['z','k']])]
    for r,(n,t,cols) in zip(rows[8:],expected,strict=True):
        if (r['fixtureRows'],r['maxRowsPerTable'],r['minDistinctPercent'],r['columns'],r['aggregateRequests'],r['observedRequests'])!=(n,4,t,cols,1,1):
            raise ValueError('threshold/order/budget mismatch')
        counts=[(c['column'],c['rows'],c['distinctNonNull'],c['percent']) for c in r['counts']]
        if counts!=([('k',4,3,75),('z',4,1,25)] if n==4 else []):raise ValueError('incorrect counts')
        if n!=4 and (not r['warnings'] or r['reasonCode']!='PARTIAL'):raise ValueError('unmeasured table looks measured')
    return dict(archivedUniqueKeys=archives,uniquePolicyCases=8,rankingAndBudgetCases=6,liveMysql=False)


def replay(jar,java):
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE,REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        raw=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.SamplingReplay'],timeout=30)
    return verify([json.loads(line) for line in raw.splitlines()])
