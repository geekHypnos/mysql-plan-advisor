"""Check the Java implementation of SOAR RuleNot in SELECT and write contexts."""
from pathlib import Path
import argparse, subprocess, tempfile
from oracle import observe, run_workload, sha

def run(soar, java, jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    predicates=["k NOT IN (1,2)", "k NOT LIKE '%q'", "k NOT REGEXP 'q'", "k NOT RLIKE 'q'",
                "k NOT BETWEEN 1 AND 4", "k IS NOT NULL", "NOT (k=1)", "NOT EXISTS (SELECT k FROM u)"]
    pairs=[(prefix+p,p) for prefix in ("SELECT k FROM t WHERE ","UPDATE t SET flag=","DELETE FROM t WHERE ") for p in predicates]
    pairs.extend((prefix+p,p) for prefix,p in [
        ("INSERT INTO u SELECT k FROM t WHERE ","k NOT LIKE 'x'"),
        ("SELECT k FROM t ORDER BY ","k NOT IN (1,2)")])
    with tempfile.TemporaryDirectory() as tmp:
        sqls=[sql for sql,_ in pairs]
        local=run_workload(list(enumerate(sqls)),sqls,tmp,java,jar.resolve(),'--soar-rule-policy')
        for (sql,p),item in zip(pairs,local,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            expected=[r['level'] for r in observe(raw)[0]['rules'] if r['id']=='ARG.011']
            hits=[f for f in item['findings'] if f['code']=='ARG.011']
            assert [f['severity'] for f in hits]==expected,(sql,expected,hits)
            for f in hits:
                span=f['locations'][0]['span']
                assert sql[span['start']:span['end']]==p,(sql,span)
    print(f'{len(pairs)} ARG.011 controls passed')
if __name__=='__main__':
    a=argparse.ArgumentParser();a.add_argument('soar',type=Path);a.add_argument('java');a.add_argument('jar',type=Path)
    run(**vars(a.parse_args()))
