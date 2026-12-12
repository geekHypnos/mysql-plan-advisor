"""Compare the fixed insert source, duplicate assignment, and parser status independently."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["INSERT INTO t SELECT k FROM u","INSERT INTO t (k) (SELECT 1)",
 "INSERT INTO t ((SELECT 1))","INSERT INTO t SELECT 1 UNION ALL SELECT 2",
 "INSERT INTO t (SELECT k FROM u UNION ALL SELECT k FROM v)",
 "INSERT INTO t (k) SELECT k FROM (SELECT 1 k UNION SELECT 2) u",
 "INSERT INTO t VALUES((SELECT k FROM u))","INSERT IGNORE INTO t SELECT 1",
 "INSERT INTO t SET k=1 ON DUPLICATE KEY UPDATE k=2",
 "INSERT INTO t(k) VALUES (1) ON DUPLICATE KEY UPDATE k=VALUES(k)",
 "INSERT INTO t(k) SELECT k FROM u ON DUPLICATE KEY UPDATE k=1",
 "INSERT INTO t SET k='ON DUPLICATE KEY UPDATE'","REPLACE INTO t SELECT k FROM u",
 "REPLACE INTO t SELECT k FROM u UNION SELECT k FROM v","REPLACE INTO t SET k=1",
 "REPLACE INTO t(k) VALUES (1) ON DUPLICATE KEY UPDATE k=VALUES(k)",
 "REPLACE INTO t SELECT 1 ON DUPLICATE KEY UPDATE k=2",
 "REPLACE INTO t SET k=1 ON DUPLICATE KEY UPDATE k=2",
 "INSERT INTO t(k) (SELECT 1 UNION SELECT 2)","INSERT INTO t WITH q AS (SELECT 1 k) SELECT k FROM q",
 "INSERT INTO t (k) (SELECT 1) UNION ALL SELECT 2",
 "UPDATE t SET k=(SELECT k FROM u)","CREATE TABLE dst AS SELECT k FROM u"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'LCK.001','LCK.002','ERR.000'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                if f['code']=='LCK.001':assert text.upper().startswith('SELECT'),(sql,text)
                if f['code']=='LCK.002':assert text.upper()=='ON DUPLICATE KEY UPDATE',(sql,text)
                if f['code']=='ERR.000':assert f.get('observedServerError') is False,(sql,f)
                assert text and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} insert-source/duplicate controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
