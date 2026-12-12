"""Compare direct Vitess SQLVal keys, including statement scope and evidence."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT k FROM t GROUP BY "+key+" ORDER BY "+key
       for key in ("?","NULL","TRUE","(1)","-2","-1.5","+1.5","0x01",'"str"', "n'abc'", "b'1'", ":x","1+1","k","0.0")]
CASES+=["SELECT a,b FROM t GROUP BY 1,2 ORDER BY 2,1",
        "SELECT GROUP_CONCAT(k ORDER BY 1) FROM t","UPDATE t SET k=0 ORDER BY 1",
        "DELETE FROM t ORDER BY 'str' LIMIT 1","SELECT k FROM t UNION ALL SELECT k FROM u ORDER BY 1",
        "(SELECT k FROM u GROUP BY 1 ORDER BY 1 LIMIT 2) UNION SELECT k FROM t",
        "INSERT INTO t(k) SELECT k FROM u GROUP BY 1 ORDER BY 1",
        "SELECT k FROM t WHERE EXISTS(SELECT 1 FROM u GROUP BY 1 ORDER BY 1)",
        "CREATE VIEW v AS SELECT k FROM t GROUP BY 1 ORDER BY 1",
        "SELECT k FROM t GROUP BY (1),2 ORDER BY (1),2",
        "SELECT k FROM t GROUP BY (1,2)", "SELECT k FROM t GROUP BY k ORDER BY COALESCE(1,2)"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'CLA.004','CLA.005'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert text in {"?", "-2", "0x01", '"str"', "b'1'", ":x", "0.0", "1", "2", "'str'"},(sql,text)
                if sql.startswith("SELECT k FROM t GROUP BY (1),2"):assert text=="2",(sql,text)
                assert text and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} CLA.004/005 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
