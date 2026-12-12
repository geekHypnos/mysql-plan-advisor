"""Audit the eleven DIFFERENT rows; do not convert lexical differences into a global pass rate."""
import argparse,json
from pathlib import Path
from oracle_rewrites import ARCHIVE,sha
from replay_workload_rewrites import read_cases
HERE=Path(__file__).resolve().parent
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('archive',type=Path);a=p.parse_args()
    if sha(a.archive)!=ARCHIVE:raise ValueError("wrong archive")
    cases,_=read_cases(a.archive)
    records=json.loads((HERE/'rewrite-cli-offline.json').read_text())['fixtures']
    refs={r['line']:(c,r) for c,r in zip(cases,records,strict=True) if r['comparison']=='DIFFERENT' and c.line==r['line']}
    frozen=json.loads((HERE.parents[2]/'src/test/resources/fixtures/soar-dml-preview-7.json').read_text())
    controls=json.loads((HERE/'fixed-true-controls.json').read_text())['cases']
    dml={r['line'] for r in frozen};truth={k for k in refs if refs[k][1]['rules']==['alwaystrue']}
    if len(dml)!=7 or len(truth)!=4 or dml|truth!=set(refs):raise ValueError("unexpected difference inventory")
    for r in frozen:
        c,rec=refs[r['line']]
        if rec['rules']!=['dml2select'] or c.sql!=[r['sql']] or rec['fixedStdout']!=r['fixed']:raise ValueError(r['line'])
    for line in truth:
        [control]=[r for r in controls if r['source']=='TestRewriteAlwaysTrue' and r['line']==line]
        if control['sql']!=refs[line][0].sql[0] or control['fixed']!=refs[line][1]['fixedStdout']:raise ValueError(line)
    for version in ('8.0.20','8.0.44'):
        for name,expected in [('fixed-alwaystrue',truth),('dml-preview',dml)]:
            d=json.loads((HERE/'dual-mysql'/(version+'-'+name+'.json')).read_text())
            if d['mysql']!=version or len(d['cases'])!=len(expected) or {r['line'] for r in d['cases']}!=expected:raise ValueError(name)
            for r in d['cases']:
                if name=='fixed-alwaystrue':
                    if not (r['original']==r['defaultCandidate']==3 and r['explicitPreview']==r['fixedCli']==(1 if r['line']==485 else 0)):raise ValueError(r)
                elif not (r['equalReadProjection'] and r['fixtureDataRestored'] and r['candidate'] in refs[r['line']][1]['candidateSql']):raise ValueError(r)
    print("11/11 prior lexical differences classified on two versions: 4 non-equivalent fixed callbacks, 7 matching access previews; not 11 equivalent optimizations.")
if __name__=='__main__':main()
