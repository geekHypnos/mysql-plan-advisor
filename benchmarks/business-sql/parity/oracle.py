"""Record offline *final CLI* observations independently of Go callback assertions."""
import argparse, csv, hashlib, json, subprocess, sys, tarfile, tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent))
from replay_workload_types import COMMIT, SHA256, extract, run_workload

def observe(raw):
    obj=json.loads(raw)
    if not isinstance(obj,dict):raise ValueError('not a SOAR report')
    observed=[]
    for statement,rules in sorted(obj.items()):
        if not isinstance(rules,dict):raise ValueError('not a SOAR rule map')
        items=[]
        for code,r in sorted(rules.items()):
            if not isinstance(r,dict) or r.get('Item')!=code or not isinstance(r.get('Severity'),str) or type(r.get('Position')) is not int:
                raise ValueError('unexpected rule schema')
            items.append(dict(id=code,level=r['Severity'],position=r['Position']))
        observed.append(dict(statement=statement,rules=items))
    return observed

def difference(expected,actual):
    return dict(missing=sorted(set(expected)-set(actual)),extra=sorted(set(actual)-set(expected)))

def sha(buf):return hashlib.sha256(buf).hexdigest()
def main():
    p=argparse.ArgumentParser();p.add_argument('archive',type=Path);p.add_argument('soar',type=Path);p.add_argument('jar',type=Path)
    p.add_argument('--rule-policy',action='store_true',help='apply fixed ignore/conflict ordering in the local workload');p.add_argument('--java',default='java');p.add_argument('--output',type=Path,required=True);a=p.parse_args()
    if sha(a.archive.read_bytes())!='6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6':raise ValueError('SOAR archive mismatch')
    with tarfile.open(a.archive) as t:buf=t.extractfile(f'soar-{COMMIT}/advisor/heuristic_test.go').read()
    if sha(buf)!=SHA256:raise ValueError('fixture mismatch')
    cases=extract(buf.decode())[0];soar=str(a.soar.resolve())
    with tempfile.TemporaryDirectory() as tmp:
        def get(c):
            with tempfile.TemporaryDirectory(dir=tmp) as d:
                def run(mode):
                    return subprocess.run([soar,'-online-dsn=','-test-dsn=','-report-type='+mode,'-query',c.sql],cwd=d,
                                          timeout=30,capture_output=True,text=True,check=True).stdout
                raw=run('json')
                # The CLI may emit no document for skipped statements. Never call that OK.
                return (observe(raw) if raw.strip() else [],run('fingerprint').strip(),sha(raw.encode()))
        with ThreadPoolExecutor(max_workers=4) as executor: upstream=list(executor.map(get,cases))
        local=run_workload([(c.function,c.sql) for c in cases],[o[1] for o in upstream],tmp,a.java,a.jar.resolve(),*(['--soar-rule-policy'] if a.rule_policy else []))
    records=[]
    for c,(report,fp,rawhash),item in zip(cases,upstream,local,strict=True):
        expected={r['id'] for s in report for r in s['rules'] if r['id']!='OK'}
        localcodes=[r['code'] for r in item['findings']]
        records.append(dict(fixtureId=f'heuristic_test.go:{c.line}',callback=c.function,callbackExpectation=c.want,callbackConfig=c.config,
                            inputSha256=sha(c.sql.encode()),fingerprintSha256=sha(fp.encode()),upstream=report,rawReportSha256=rawhash,
                            workload=item['findings'],diagnosis=item['diagnosis'],diff=difference(expected,localcodes),
                            comparable=len(report)==1))
    if len({r['fixtureId'] for r in records})!=len(cases):raise ValueError('fixture identity collision')
    a.output.write_text(json.dumps(dict(commit=COMMIT,soarBinarySha256=sha(a.soar.read_bytes()),jarSha256=sha(a.jar.read_bytes()),
        workloadPolicy=('SOAR-c12ae96' if a.rule_policy else 'native'),config='CLI defaults; both DSNs disabled; isolated cwd; no schema/data/parameters',fixtures=records),ensure_ascii=False,sort_keys=True,indent=1)+'\n')
if __name__=='__main__':main()
