"""Check exact routine spelling and statement scope in the pinned SYSDATE callback."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["SELECT sysdate()","SELECT SYSDATE()","SELECT sysDate(3)","SELECT s.sysdate()",
       "SELECT s.SYSDATE()", "SELECT `sysdate`()","SELECT `SYSDATE`()",
       "SELECT 'sysdate()'","SELECT sysdate FROM t","SELECT sysdate(),IFNULL(sysdate(),1)",
       "SELECT 1 FROM t ORDER BY sysdate()", "SELECT 1 UNION SELECT 2 ORDER BY sysdate()",
       "SELECT sysdate() UNION SELECT 1 ORDER BY sysdate()","SELECT ROW_NUMBER() OVER(ORDER BY sysdate()) FROM t",
       "UPDATE t SET k=sysdate()","DELETE FROM t WHERE k<s.sysdate()",
       "INSERT INTO t SELECT sysdate()","REPLACE INTO t VALUES(sysdate())",
       "SET @a=sysdate()","SET @a='sysdate()'", "SET @a=1,@b=COALESCE(s.sysdate(),0)",
       "DO sysdate()", "CREATE VIEW v AS SELECT sysdate()"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            ids={'FUN.004'}
            expected=[(r['id'],r['level']) for r in observe(raw)[0]['rules'] if r['id'] in ids]
            hits=[f for f in item['findings'] if f['code'] in ids]
            assert sorted((f['code'],f['severity']) for f in hits)==sorted(expected),(sql,expected,hits)
            for f in hits:
                sp=f['locations'][0]['span'];text=sql[sp['start']:sp['end']]
                assert "sysdate" in text and text.endswith(")"),(sql,text)
                assert text and 0 <= sp['start'] < sp['end'] <= len(sql),(sql,text)
    print(f'{len(CASES)} FUN.004 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
