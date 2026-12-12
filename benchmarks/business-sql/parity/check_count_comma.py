"""Compare count-prefixed function nodes, including nested punctuation and DML."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT COUNT(DISTINCT a,b) FROM t","SELECT COUNT(a,b) FROM t",
       "SELECT COUNT(COALESCE(a,b)) FROM t","SELECT COUNT(',')","SELECT counter(a,b) FROM t",
       "SELECT s.count(a,b) FROM t","SELECT counting.f(a,b) FROM t","SELECT `countFoo`(a,b) FROM t",
       "SELECT COUNT(a /* , */) FROM t","SELECT COUNT(CAST(a AS DECIMAL(8,2))) FROM t",
       "SELECT COUNT(a) OVER(PARTITION BY b,c) FROM t","SELECT COUNT(0x2c)",
       "SELECT COUNT(a),b FROM t","SELECT COUNT(DISTINCT a) FROM t",
       "SELECT CONCAT(a,b) FROM t","SELECT COUNT(','),count(',')",
       "INSERT INTO dst(k) SELECT COUNT(CONCAT(a,b)) FROM t",
       "UPDATE t SET k=(SELECT COUNT(CONCAT(a,b)) FROM u)",
       "SELECT 1 UNION ALL SELECT COUNT(',')","SELECT COUNT(CAST(a AS CHAR)) FROM t",
       "SELECT COUNT(SUBSTR(a FROM 1 FOR 2)) FROM t","SELECT COUNT(CONVERT(a USING utf8)) FROM t",
       "SELECT COUNT((SELECT a FROM t LIMIT 1 OFFSET 2))","SELECT `count f`.g(a,b) FROM t",
       "SELECT `count`.g(a,b) FROM t"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'DIS.002'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert text.lstrip('`').lower().startswith('count') and text.endswith(')') and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} DIS.002 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
