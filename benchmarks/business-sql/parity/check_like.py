"""Compare Java fixed policy to the pinned executable, not the optional Go adapter."""
import argparse
from pathlib import Path
import subprocess
import tempfile
from oracle import observe, run_workload, sha

CASES = [
    "LIKE 'a%b'", "LIKE 'a_中'", "LIKE '_z'", "LIKE '%abc'", "LIKE 'ab%'",
    "LIKE +2", "LIKE -2", "LIKE 1.5", "LIKE +1.5", "LIKE -1.5",
    "LIKE 1e3", "LIKE +1e3", "LIKE -1e3", "LIKE :name_", "LIKE (2)",
    "LIKE +?", "LIKE ~2", "LIKE - -2", "LIKE + +2", "LIKE 0x10", "LIKE -0x10", "LIKE x'FF'", "LIKE b'01'",
    "NOT LIKE 'z'", "NOT LIKE '%z'", "LIKE 2", "LIKE ?", "LIKE NULL", "LIKE x",
    r"LIKE '\%foo'", r"LIKE '\_foo'", r"LIKE 'a\%'",
]
CODES = {'ARG.001', 'ARG.002'}

def run(soar, java, jar):
    assert sha(soar.read_bytes()) == 'a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c'
    sqls = ['SELECT x FROM t WHERE x '+case for case in CASES]
    sqls += [
        "UPDATE t SET flag=x LIKE 'a%b'", "DELETE FROM t WHERE x LIKE '_z'",
        "INSERT INTO u SELECT x FROM t WHERE x LIKE 'a%b'",
        "REPLACE INTO u SELECT x FROM t WHERE x LIKE '_z'",
        "SELECT x FROM t ORDER BY x LIKE 'a%b'",
        "UPDATE t SET flag=x LIKE + - +2", "DELETE FROM t WHERE x LIKE - -2",
        "SELECT 'LIKE - -2' FROM t WHERE x LIKE -0.5",
        "UPDATE t SET flag=x NOT LIKE 'z'", "DELETE FROM t WHERE x LIKE 'ab%'",
    ]
    with tempfile.TemporaryDirectory() as d:
        local = run_workload(list(enumerate(sqls)), sqls, d, java, jar.resolve(), '--soar-rule-policy')
        for sql, item in zip(sqls, local, strict=True):
            raw = subprocess.check_output([str(soar.resolve()), '-online-dsn=', '-test-dsn=', '-report-type=json',
                                          '-query', sql], cwd=d, text=True)
            expected = {(r['id'], r['level']) for r in observe(raw)[0]['rules'] if r['id'] in CODES}
            hits = [f for f in item['findings'] if f['code'] in CODES]
            assert {(f['code'],f['severity']) for f in hits} == expected, (sql,hits,expected)
            for f in hits:
                span = f['locations'][0]['span']
                assert sql[span['start']:span['end']] == sql[sql.rindex('x LIKE '):], (sql,span)
    print(f'{len(sqls)} fixed-vs-Java LIKE controls passed')

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('soar',type=Path);p.add_argument('java');p.add_argument('jar',type=Path)
    run(**vars(p.parse_args()))
