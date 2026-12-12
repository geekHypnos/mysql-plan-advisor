"""Compare fixed WHERE/HAVING callbacks, statement scope and DUAL spelling."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT * FROM dual d","SELECT * FROM DUAL","SELECT * FROM `dual`",
       "SELECT * FROM `DUAL`","SELECT * FROM d.dual","SELECT * FROM (dual)",
       "SELECT * FROM dual USE INDEX (k)","SELECT 1 HAVING 1","SELECT 1",
       "SELECT a FROM t HAVING a>0 UNION ALL SELECT b FROM u HAVING b>0",
       "SELECT a FROM t WHERE EXISTS (SELECT b FROM u GROUP BY b HAVING b>1)",
       "UPDATE t SET k=(SELECT k FROM u)","UPDATE t SET k=(SELECT k FROM u HAVING k>1) WHERE id=1",
       "UPDATE t SET k=(SELECT k FROM u HAVING k>1)","DELETE FROM t",
       "DELETE FROM t WHERE EXISTS(SELECT k FROM u HAVING k>1)",
       "INSERT INTO t SELECT k FROM u HAVING k>1","REPLACE INTO t SELECT k FROM u HAVING k>1",
       "CREATE VIEW v AS SELECT k FROM t HAVING k>1","CREATE TABLE dst AS SELECT k FROM t HAVING k>1"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'CLA.001','CLA.013','CLA.014','CLA.015'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                if f['code']=='CLA.013':assert 'HAVING '+text in sql,(sql,text)
                if f['code']=='CLA.001':assert text.startswith('SELECT '),(sql,text)
                if f['code'] in ('CLA.014','CLA.015'):assert text=='t',(sql,text)
                assert text and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} WHERE/HAVING controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
