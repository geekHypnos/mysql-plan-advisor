"""Check top-level SUB.002/003 callbacks, without assuming nested duplicates are harmless."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT 1 UNION SELECT 2","SELECT 1 UNION ALL SELECT 2 UNION SELECT 3",
       "(SELECT 1) UNION (SELECT 2)","SELECT 1 UNION (SELECT 2 UNION ALL SELECT 3)",
       "SELECT 1 UNION DISTINCT SELECT 2","SELECT 1 UNION SELECT 2 UNION ALL SELECT 3",
       "SELECT k FROM (SELECT 1 k UNION SELECT 2) v","(SELECT 1 UNION SELECT 2)",
       "SELECT DISTINCT a.k FROM a,b","SELECT DISTINCT a.k FROM a JOIN b ON a.k=b.k,c",
       "SELECT DISTINCT a.k FROM a JOIN b ON a.k=b.k","SELECT DISTINCT a.k FROM (a,b)",
       "SELECT k FROM (SELECT DISTINCT a.k FROM a,b) u","SELECT DISTINCT a.k FROM a,b UNION ALL SELECT k FROM u"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'SUB.002','SUB.003'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert text==('UNION' if f['code']=='SUB.002' else sql),(sql,text)
    print(f'{len(CASES)} SUB.002/003 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
