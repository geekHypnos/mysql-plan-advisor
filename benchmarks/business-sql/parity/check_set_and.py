"""Check fixed UPDATE-assignment text against the packaged Java CLI."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["UPDATE t SET a=1 AND b=2","UPDATE t SET k=x&&y",
       "UPDATE t SET k=a BETWEEN 1 AND 3","UPDATE t SET k=IF(a AND b,1,2)",
       "UPDATE t SET k='a and b'","UPDATE t SET k='a AND b'","UPDATE t SET `a and b`=1",
       "UPDATE t SET k='and b'","UPDATE t SET k=(SELECT k FROM u WHERE a AND b)",
       "UPDATE t SET k=1 /* and */","UPDATE t SET k=1 WHERE a AND b",
       "UPDATE t JOIN u ON t.k=u.k AND u.x=1 SET t.k=1",
       "UPDATE t SET k=1 ORDER BY a AND b","UPDATE t SET a=x AND y,b=u AND v",
       "INSERT INTO t SET k=a AND b","DELETE FROM t WHERE a AND b",
       "UPDATE t SET k='a\\ and b'","UPDATE t SET a=1,b='x and y'"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'RES.005'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert ('and' in text.lower() or text=='&&') and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} RES.005 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
