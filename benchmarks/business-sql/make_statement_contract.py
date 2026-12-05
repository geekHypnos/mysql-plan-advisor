"""Build offline Maven contract cases from the pinned upstream examples and independent controls."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path
from replay_workload_types import inputs,DERIVED

# Key is the finding the pair tests, not every incidental code in the positive.
controls={
    'ALI.001':'SELECT col AS c FROM tbl WHERE id<1000',
    'SUB.002':'SELECT a FROM t UNION ALL SELECT a FROM u',
    'COL.001':'SELECT a FROM t WHERE a=1',
    'RES.008':'SELECT a FROM t WHERE a=1',
    'COL.002':'INSERT INTO t(a) VALUES (1)',
    'LCK.001':'INSERT INTO t(a) VALUES (1)',
    'LCK.002':'INSERT INTO t(a) VALUES (1)',
    'CLA.015':'UPDATE t SET a=1 WHERE id=2',
    'CLA.014':'DELETE FROM t WHERE id=2',
    'JOI.007':'DELETE FROM t WHERE id=2',
    'LIT.004':'SHOW DATABASES;',
    'TBL.005':'CREATE TABLE t(a INT) DEFAULT CHARSET=utf8mb4',
    'TBL.007':'CREATE TABLE t(a INT)',
    'KEY.004':'CREATE INDEX idx ON t(a)',
    'KEY.009':'CREATE INDEX idx ON t(a)',
    'TBL.006':'SELECT a FROM t WHERE a=1',
    'FUN.007':'CREATE VIEW v AS SELECT 1',
    'FUN.008':'CREATE FUNCTION f() RETURNS INT RETURN 1',
    'FUN.009':'CREATE PROCEDURE p() SELECT 1',
    'SEC.003':'CREATE TABLE t(id INT)',
    'KEY.010':'CREATE INDEX idx ON t(a)',
    'ALT.003':'ALTER TABLE t ADD COLUMN a INT',
    'CLA.011':"CREATE TABLE t(a INT) COMMENT='fixture'",
}
def pair(kind,q,codes):
    if not codes: return 'CLA.012',q,'fingerprint'
    if kind in DERIVED:
        negative='CREATE TABLE dst(id INT PRIMARY KEY)'
        if kind=='CREATE TABLE AS SELECT':negative+=' AS SELECT id FROM src'
        return DERIVED[kind],negative,'example.query'
    if 'STA.004' in codes and '__' in q:
        return 'STA.004',q.replace('__','_'),'example.query'
    if 'ARG.009' in codes:
        import re
        clean=re.sub(r"'([^']*)'",lambda m:"'"+m[1].strip()+"'",q)
        assert clean!=q
        return 'ARG.009',clean,'example.query'
    if 'TBL.003' in codes:return 'TBL.003',q.replace('dual','events'),'example.query'
    if 'FUN.004' in codes:return 'FUN.004',q.replace('sysdate()',"'sysdate()'"),'example.query'
    if kind=='vitess:stream_statement':return 'COL.001','STREAM a FROM t','example.query'
    if kind=='SELECT UNION ALL':return 'COL.001','SELECT a FROM t UNION ALL SELECT b FROM u','example.query'
    if kind.startswith('REPLACE') or kind=='ReplaceIntoStmt':
        code=codes.split('|')[0]
        return code,controls[code].replace('INSERT','REPLACE'),'example.query'
    if kind=='DELETE':return 'CLA.014',controls['CLA.014'],'example.query'
    if kind in ('UPDATE','UPDATE JOIN'):
        return ('JOI.007' if kind.endswith('JOIN') else 'CLA.015'),'UPDATE t SET a=1 WHERE id=2','example.query'
    if kind.startswith('CREATE DATABASE') or kind in ('CREATE SCHEMA','CreateDatabaseStmt'):return 'TBL.005','CREATE DATABASE d DEFAULT CHARSET=utf8mb4','example.query'
    if kind=='ALTER TABLE':return 'TBL.005','ALTER TABLE t CONVERT TO CHARACTER SET utf8mb4','example.query'
    if kind.startswith('USE '):return 'LIT.004','USE d;','example.query'
    code=next(k for k in controls if k in codes.split('|'))
    return code,controls[code],'example.query'

def main():
    p=argparse.ArgumentParser();p.add_argument('archive',type=Path);p.add_argument('--soar',required=True,type=lambda s:str(Path(s).resolve()))
    p.add_argument('--output',required=True,type=Path);a=p.parse_args()
    out=[]
    with tempfile.TemporaryDirectory() as cwd:
        for kind,q,codes,_,ref in inputs(a.archive):
            c,negative,src=pair(kind,q,codes)
            def fp(query):
                return subprocess.run([a.soar,'-online-dsn=','-test-dsn=','-report-type=fingerprint','-query',query],
                    cwd=cwd,check=True,capture_output=True,text=True,timeout=15).stdout.strip()
            out.append(dict(id=kind,upstream=ref,code=c,source=src,sql=q,control=negative,
                       fingerprint=fp(q),controlFingerprint=fp(negative)))
    a.output.write_text(json.dumps(out,indent=2,ensure_ascii=False)+'\n')

if __name__=='__main__':main()
