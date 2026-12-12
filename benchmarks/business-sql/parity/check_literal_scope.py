"""Compare literal byte matching and signed machine-integer range conversion."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT 1=1","SELECT 2='02'","SELECT * FROM t WHERE 0","SELECT * FROM t WHERE (1)",
       "SELECT 1 WHERE EXISTS(SELECT * FROM u WHERE 0)","SELECT 1 FROM t WHERE 1=1 AND 2=2 AND 1=2",
       "SELECT * FROM a JOIN b ON 1=1","SELECT k FROM t HAVING 0!=1",
       "SELECT * FROM t WHERE k BETWEEN 1 AND bound","SELECT * FROM t WHERE k BETWEEN bound AND -1",
       "SELECT * FROM t WHERE k BETWEEN '5' AND '12'","SELECT * FROM t WHERE k NOT BETWEEN 9 AND 2",
       "UPDATE t SET k=(1=2)","DELETE FROM t WHERE 1=1","INSERT INTO u(k) SELECT 1=2",
       "SELECT -1.5=-1.5","SELECT * FROM t WHERE (1)=1","SELECT ?=?","SELECT * FROM t WHERE ?",
       "SELECT 0x61='0x61'","SELECT -1=-1","SELECT * FROM t WHERE k BETWEEN 9223372036854775808 AND 1",
       "SELECT * FROM t WHERE id=1 AND k BETWEEN 2 AND 1","UPDATE t SET k=1 WHERE v BETWEEN 2 AND 1",
       "SELECT * FROM t WHERE 1<=>2","SELECT ?=':v1'","SELECT * FROM t WHERE x'61'='61'",
       "SELECT * FROM t WHERE b'1'='1'","SELECT k FROM t WHERE k BETWEEN 1.5 AND 0"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'RES.006','RES.007'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert text and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} RES.006/007 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
