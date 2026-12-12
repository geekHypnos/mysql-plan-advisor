"""Compare static ARG.010 (not generated index suggestions) with the pinned CLI."""
from pathlib import Path
import argparse, subprocess, tempfile
from oracle import observe, run_workload, sha

CASES=["SELECT k FROM t x FORCE INDEX (ix,iy)", "UPDATE t USE INDEX(ix) SET k=1",
       "DELETE t FROM t USE INDEX(ix) WHERE k=1", "INSERT INTO u SELECT k FROM t USE INDEX(ix)",
       "SELECT k FROM t USE INDEX(ix) UNION ALL SELECT k FROM u", "SELECT SQL_NO_CACHE k FROM t",
       "SELECT a.k FROM a STRAIGHT_JOIN b ON a.k=b.k","SELECT k FROM t FORCE KEY(ix)",
       "SELECT k FROM t FORCE INDEX FOR JOIN(ix)","DELETE FROM t USE INDEX(ix) WHERE k=1",
       "SELECT k FROM t USE INDEX ()","SELECT k FROM t USE INDEX(ix) IGNORE INDEX(iy)"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            expected=[r['level'] for r in observe(raw)[0]['rules'] if r['id']=='ARG.010']
            hits=[f for f in item['findings'] if f['code']=='ARG.010']
            assert [f['severity'] for f in hits]==expected,(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span']
                assert sql[sp['start']:sp['end']] in ('FORCE INDEX (ix,iy)','USE INDEX(ix)')
    print(f'{len(CASES)} ARG.010 controls passed')
if __name__=='__main__':
    a=argparse.ArgumentParser();a.add_argument('soar',type=Path);a.add_argument('java');a.add_argument('jar',type=Path)
    run(**vars(a.parse_args()))
