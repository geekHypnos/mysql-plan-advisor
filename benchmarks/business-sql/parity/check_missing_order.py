"""Compare missing local order on grouped and limited SELECT blocks."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT k FROM t GROUP BY k","SELECT k FROM t LIMIT 1","SELECT k FROM t GROUP BY k LIMIT 1",
       "SELECT k FROM t GROUP BY k ORDER BY k LIMIT 1","SELECT k FROM t GROUP BY k ORDER BY NULL",
       "SELECT 1 LIMIT 0","SELECT k FROM t UNION ALL SELECT k FROM u LIMIT 1",
       "SELECT k FROM t UNION ALL SELECT k FROM u GROUP BY k ORDER BY k LIMIT 1",
       "(SELECT k FROM t LIMIT 1) UNION SELECT k FROM u",
       "SELECT k FROM t GROUP BY k UNION ALL SELECT k FROM u GROUP BY k",
       "SELECT k FROM (SELECT k FROM t GROUP BY k LIMIT 1) v ORDER BY k",
       "SELECT k FROM (SELECT k FROM t ORDER BY k) v GROUP BY k LIMIT 1",
       "UPDATE t SET k=(SELECT k FROM u LIMIT 1)", "UPDATE t SET k=1 LIMIT 1",
       "DELETE FROM t WHERE EXISTS (SELECT k FROM u GROUP BY k LIMIT 1)",
       "INSERT INTO dst(k) SELECT k FROM u GROUP BY k LIMIT 1",
       "REPLACE INTO dst(k) SELECT k FROM u ORDER BY k LIMIT 1",
       "CREATE VIEW v AS SELECT k FROM t GROUP BY k LIMIT 1",
       "SELECT (SELECT 1 LIMIT 1),(SELECT 2 LIMIT 1)"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'CLA.008','RES.002'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert text.upper().startswith('SELECT') and ('GROUP BY' if f['code']=='CLA.008' else 'LIMIT') in text.upper(),(sql,text)
                assert text and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} CLA.008/RES.002 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
