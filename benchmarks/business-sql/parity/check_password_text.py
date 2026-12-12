"""Pair DDL column types with statement-wide password-like text; inspect no data."""
import argparse,subprocess,tempfile
from pathlib import Path
from oracle import observe,run_workload,sha

CASES=["CREATE TABLE t(password INT,note VARCHAR(20))","CREATE TABLE pwd_log(k TEXT)",
       "ALTER TABLE t ADD note TEXT COMMENT 'pwd'","ALTER TABLE t CHANGE pwd flag BINARY(16)",
       "ALTER TABLE t MODIFY pwd MEDIUMBLOB","CREATE TABLE t(pwd LONGTEXT)","CREATE TABLE t(pwd LONGBLOB)",
       "CREATE TABLE t(k TEXT) /* pwd */","CREATE TABLE t(k ENUM('pwd'))","ALTER TABLE t RENAME COLUMN pwd TO note",
       "CREATE TABLE t(k MEDIUMTEXT COMMENT '🐱 PWD')","ALTER TABLE t DROP COLUMN password",
       "CREATE TABLE t(a VARBINARY(20),b TINYTEXT COMMENT 'Password')"]
def run(soar,java,jar):
    assert sha(soar.read_bytes())=='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    with tempfile.TemporaryDirectory() as tmp:
        items=run_workload(list(enumerate(CASES)),CASES,tmp,java,jar.resolve(),'--soar-rule-policy')
        for sql,item in zip(CASES,items,strict=True):
            raw=subprocess.check_output([str(soar.resolve()),'-test-dsn=','-online-dsn=','-report-type=json','-query',sql],cwd=tmp,text=True)
            expected=[r['level'] for r in observe(raw)[0]['rules'] if r['id']=='SEC.002']
            hits=[f for f in item['findings'] if f['code']=='SEC.002']
            assert [f['severity'] for f in hits]==expected,(sql,expected,hits)
            for f in hits:
                loc,=f['locations'];sp=loc['span']
                assert sql.encode('utf-16le')[2*sp['start']:2*sp['end']].decode('utf-16le').lower() in ('password','pwd')
                assert loc['metric']=='credential_text'
    print(f'{len(CASES)} SEC.002 controls passed')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
