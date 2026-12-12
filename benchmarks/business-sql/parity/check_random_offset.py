"""Compare fixed order and offset callbacks, limits and source spans."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT k FROM t ORDER BY RAND()", "SELECT k FROM t ORDER BY rand(2)",
       "SELECT k FROM t ORDER BY s.rand()", "SELECT k FROM t ORDER BY `rand`()",
       "SELECT k FROM t ORDER BY (rand())","SELECT rand() FROM t ORDER BY k",
       "SELECT k FROM t ORDER BY k,rand(),rand()", "SELECT GROUP_CONCAT(k ORDER BY rand()) FROM t",
       "SELECT k FROM t UNION ALL SELECT k FROM u ORDER BY rand()",
       "UPDATE t SET k=1 ORDER BY rand()", "DELETE FROM t ORDER BY rand() LIMIT 1",
       "INSERT INTO t(k) SELECT k FROM u ORDER BY rand() LIMIT 1002,1",
       "SELECT k FROM t LIMIT 1000,1", "SELECT k FROM t LIMIT 1001,1",
       "SELECT k FROM t LIMIT 1 OFFSET '1001'", "SELECT k FROM t LIMIT '1001x',1",
       "SELECT k FROM t LIMIT 9223372036854775808,1","SELECT k FROM t LIMIT 1002",
       "SELECT k FROM t LIMIT +1001,1", "SELECT k FROM t LIMIT ? OFFSET ?",
       "SELECT k FROM t WHERE EXISTS (SELECT 1 FROM u LIMIT 1 OFFSET 1002) LIMIT 1005,1",
       "SELECT ROW_NUMBER() OVER(ORDER BY rand()) FROM t",
       "CREATE VIEW v AS SELECT k FROM t ORDER BY rand()", "UPDATE t SET k=0 LIMIT 1001,1",
       "DELETE FROM t LIMIT 1 OFFSET 1002","SELECT k FROM t UNION SELECT k FROM u LIMIT 1001,1",
       "(SELECT k FROM t ORDER BY rand() LIMIT 1001,1) UNION SELECT k FROM u"]
# Exact source spans for compound offsets: never assume the raw slice parses as a Python integer.
COMPOUND={}
for key in ("+ +1001","- -1001","+ /* keep - signs */ +1001","- +1001","+ -1001","- - -1001",
            "+ +1000","- -9223372036854775807","+ +9223372036854775808"):
    for tail in ("LIMIT 1 OFFSET "+key,"LIMIT "+key+",1"):
        query="SELECT k FROM t "+tail
        COMPOUND[query]=key
CASES.extend(COMPOUND)
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'CLA.002','CLA.003'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                if f['code']=='CLA.002':assert text.endswith(')') and 'rand' in text,(sql,text)
                if f['code']=='CLA.003':
                    if sql in COMPOUND:assert text==COMPOUND[sql],(sql,text)
                    else:assert int(text.strip("'"))>1000,(sql,text)
                assert text and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} CLA.002/003 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
