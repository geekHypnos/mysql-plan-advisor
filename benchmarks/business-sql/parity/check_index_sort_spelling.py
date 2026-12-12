"""Check printed ORDER BY suffixes, separately from CLA.007 direction comparison."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT k FROM t ORDER BY "+key for key in
       ("k","k,id","k DESC,id","NULL,k","rand(),k","rand() DESC,rand()",
        "RAND(),rand()","COALESCE(a,b)","CAST(k AS CHAR)","'a,b'","'x asc,rest'",
        "`x asc,rest`","NULL DESC,NULL ASC","(NULL),k","rand(1),rand(2)","k,k ASC",
        "k /* , */,id", "rand(1),rand(1)", "rand('a'),rand(\"a\")",
        "rand(2),`rand`(2)", "COUNT(CAST(k AS CHAR))")]
CASES+=["SELECT k FROM t WHERE EXISTS (SELECT 1 FROM u ORDER BY k DESC) ORDER BY id ASC",
        "UPDATE t SET k=0 ORDER BY k DESC,id","DELETE FROM t ORDER BY NULL,k LIMIT 1",
        "INSERT INTO t(k) SELECT k FROM u ORDER BY k DESC,id",
        "SELECT GROUP_CONCAT(k ORDER BY a DESC,b) FROM t",
        "SELECT k FROM t UNION ALL SELECT k FROM u ORDER BY k DESC,id",
        "CREATE VIEW v AS SELECT k FROM t ORDER BY k DESC,id"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'KEY.008'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                spans=[(l['span']['start'],l['span']['end']) for l in f['locations']]
                assert len(spans)==len(set(spans)) and all(0<=a<b<=len(sql) for a,b in spans),(sql,spans)
                if sql.endswith('ORDER BY COALESCE(a,b)'):assert [sql[a:b] for a,b in spans]==['COALESCE(a,b)']
                if sql.endswith('ORDER BY NULL,k'):assert [sql[a:b] for a,b in spans]==['NULL','k']
    print(f'{len(CASES)} KEY.008 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
