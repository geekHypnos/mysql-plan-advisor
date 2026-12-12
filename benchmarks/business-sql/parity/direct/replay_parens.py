"""Check DISTINCT/derived UNION formatting against the pinned CLI, with no database."""
import argparse
import json
from pathlib import Path
import sqlite3
import subprocess
import tempfile

CASES = [
    ("SELECT DISTINCT a FROM t WHERE (a=1) UNION ALL SELECT DISTINCT b FROM u WHERE (b=2)",
     "select distinct a from t where a = 1 union all select distinct b from u where b = 2"),
    ("SELECT d.a FROM (SELECT DISTINCT a FROM t WHERE (a=1) UNION ALL SELECT b FROM u WHERE (b=2)) d WHERE (d.a>0)",
     "select d.a from (select distinct a from t where a = 1 union all select b from u where b = 2) as d where d.a > 0"),
    ("SELECT (SELECT a FROM t WHERE (a=1) UNION SELECT b FROM u WHERE (b=2)) AS k FROM v",
     "select (select a from t where a = 1 union select b from u where b = 2) as k from v"),
    ("SELECT k FROM v WHERE EXISTS (SELECT a FROM t WHERE (a=1) UNION ALL SELECT b FROM u WHERE (b=2))",
     "select k from v where exists (select a from t where a = 1 union all select b from u where b = 2)"),
] + [
    (f"SELECT k FROM v WHERE {op} (SELECT a FROM t WHERE (a=1) UNION ALL SELECT b FROM u WHERE (b=2))",
     f"select k from v where {op.lower()} (select a from t where a = 1 union all select b from u where b = 2)")
    for op in ("k IN", "k NOT IN", "NOT EXISTS")
]

def preview(root, i, sql, java, jar):
    digest, private = root/'digest.json', root/f'private-{i}.json'
    digest.write_text(json.dumps({'classes': [dict(attribute='fingerprint', checksum='CA', fingerprint=sql,
        query_count=1, example={'query': sql}, metrics={'Query_time': {'sum': '1'}})]}))
    subprocess.run([java, '-jar', jar, 'workload', '--digest', digest, '--soar-rewrite', 'rmparenthesis',
                    '--include-sql', '--private-report', private, '--format', 'json'], check=True, stdout=subprocess.DEVNULL)
    item, = json.loads(private.read_text())['items']
    candidate, = item['_private']['candidateSql']
    return candidate

def run(soar, java, jar):
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        for i, (sql, expected) in enumerate(CASES):
            upstream = subprocess.check_output([soar, '-report-type', 'rewrite', '-rewrite-rules', 'rmparenthesis',
                                               '-test-dsn=', '-online-dsn=', '-query', sql], cwd=tmp, text=True)
            assert upstream.strip() == expected, upstream
            candidate = preview(root, i, sql, java, jar)
            # Preserve actual source spelling; no general whitespace/parenthesis normalization.
            assert candidate == sql.replace('(a=1)', 'a=1').replace('(b=2)', 'b=2').replace('(d.a>0)', 'd.a>0'), candidate
        fixtures = Path(__file__).resolve().parents[4]/'src/test/resources/fixtures/parens-union-semantics.json'
        with sqlite3.connect(':memory:') as db:
            db.executescript("CREATE TABLE t1(id INTEGER); CREATE TABLE t2(id INTEGER);"
                             "INSERT INTO t1 VALUES(1),(2),(NULL); INSERT INTO t2 VALUES(1),(1),(NULL);")
            checked = 0
            for i, case in enumerate(json.loads(fixtures.read_text())):
                sql = case['sql']
                candidate = preview(root, f'semantic-{i}', sql, java, jar)
                assert candidate != sql
                if 'mysqlError' in case:
                    continue  # SQLite accepts multirow scalar subqueries; only MySQL can prove this case.
                for q in (sql, candidate):
                    cursor = db.execute(q)
                    assert [d[0] for d in cursor.description] == ['k']
                    assert [r[0] for r in cursor] == case['rows'], q
                checked += 1
        print(f'{checked} SQLite row/label controls checked (not MySQL evidence)')
    print(f'{len(CASES)} fixed/workload rewrite pairs checked')

if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('soar', 'java', 'jar'):
        parser.add_argument(arg, type=lambda s: str(Path(s).resolve()))
    run(**vars(parser.parse_args()))
