"""ARG.007 is a SELECT-only raw word check, not proof of regex evaluation."""
from pathlib import Path
import argparse, subprocess, tempfile
from oracle import observe, run_workload, sha

CASES=["SELECT 'regexp'","SELECT 'similar to'","SELECT /* regexp */ '🐱 ReGeXp'",
       "SELECT 'regexp' FROM (SELECT 1 UNION SELECT 2) t","SELECT x FROM t WHERE x REGEXP 'a'",
       "SELECT /* regexp */ 1","SELECT regexp_like(x,'a') FROM t","SELECT x FROM t WHERE x RLIKE 'a'",
       "SELECT x FROM t WHERE x SIMILAR TO 'a'","SELECT 'regexp' UNION SELECT 'a'","UPDATE t SET x='regexp'",
       "SELECT 1 AS `regexp`","SELECT 'similar  to'"]
QUOTES={"SELECT 'a ''b'":"'a '", "SELECT 'x'' b'":"' b'", "SELECT 'a',' b'":"' b'",
        "SELECT ' '":"' '", "SELECT 1 AS \" x\"":'" x"', "SET @v=' abc'":"' abc'",
        "SELECT N' x'":None, "SELECT _utf8mb4' x'":None, "SELECT @' x'":None,
        "SELECT ` x` FROM t":None, "SELECT 'x y'":None, "SELECT '　x'":None,
        "SELECT 1 /* ' x' */":None}
KEY="sql_calc_found_rows"
FOUND_ROWS={"SELECT SQL_CALC_FOUND_ROWS k FROM t":"SQL_CALC_FOUND_ROWS",
            **{"SELECT "+t:t for t in ("'"+KEY+"'",'"'+KEY+'"','`'+KEY+'`',r"'sql\_calc_found_rows'")},
            "UPDATE t SET k='"+KEY+"'":"'"+KEY+"'", "SELECT N'"+KEY+"'":"'"+KEY+"'",
            "SELECT 'SQL_CALC_FOUND_ROWS'":None,"SELECT `SQL_CALC_FOUND_ROWS` FROM t":None,
            "SELECT /* sql_calc_found_rows */ 1":None,"SET @sql_calc_found_rows=1":None,
            "SELECT ' sql_calc_found_rows'":None,"SELECT CONCAT('sql_calc_', 'found_rows')":None}
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        sqls=CASES+list(QUOTES)+list(FOUND_ROWS)
        local=run_workload(list(enumerate(sqls)),sqls,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(sqls,local,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            code='KWR.001' if sql in FOUND_ROWS else 'ARG.009' if sql in QUOTES else 'ARG.007'
            expected=[r['level'] for r in observe(raw)[0]['rules'] if r['id']==code]
            actual=[f for f in item['findings'] if f['code']==code]
            assert [f['severity'] for f in actual]==expected,(sql,expected,actual)
            for f in actual:
                sp=f['locations'][0]['span']
                if sql in FOUND_ROWS:
                    assert sql[sp['start']:sp['end']]==FOUND_ROWS[sql] and f['basis']=='FIXED_TOKEN_VALUE'
                    continue
                if sql in QUOTES:
                    assert sql[sp['start']:sp['end']]==QUOTES[sql] and f['basis']=='FIXED_QUOTE_TOKEN'
                    continue
                assert sql.encode('utf-16le')[2*sp['start']:2*sp['end']].decode('utf-16le').lower() in ('regexp','similar to')
                if '🐱' in sql: assert sp['start']==len(sql.split('ReGeXp')[0].encode('utf-16le'))//2
                assert f['basis']=='FIXED_PATTERN_TEXT'
    print(f'{len(CASES)} ARG.007 and {len(QUOTES)} ARG.009 and {len(FOUND_ROWS)} KWR.001 controls passed')
if __name__=='__main__':
    a=argparse.ArgumentParser();a.add_argument('soar',type=Path);a.add_argument('java');a.add_argument('jar',type=Path)
    run(**vars(a.parse_args()))
