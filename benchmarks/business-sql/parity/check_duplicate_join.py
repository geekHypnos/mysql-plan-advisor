"""Compare duplicate table references across statement kinds and query blocks."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT a.k FROM db1.t a JOIN db2.t b ON a.k=b.k",
       "SELECT 1 FROM T,t","SELECT (SELECT 1)","SELECT 1 FROM dual WHERE EXISTS(SELECT 1)",
       "SELECT 1 FROM t UNION ALL SELECT 1 FROM t","SELECT * FROM (SELECT 1 FROM t UNION ALL SELECT 1 FROM t) v",
       "SELECT * FROM (a,b) JOIN a a2 ON b.k=a2.k","SELECT a.k FROM a,b",
       "UPDATE t SET k=(SELECT k FROM t)","DELETE FROM t WHERE EXISTS(SELECT 1 FROM t)",
       "INSERT INTO t SELECT * FROM t","INSERT INTO t SELECT a.k FROM t a,t b",
       "UPDATE t a JOIN t b ON a.k=b.k SET a.k=1","SELECT 1"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'JOI.002'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert text and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} JOI.002 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
