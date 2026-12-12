"""Compare registered text callbacks, including cases outside the default fixture corpus."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

from oracle import observe, run_workload
from oracle_rewrites import BINARY, sha

CASES = {
    'CLA.010': ["SELECT a FROM t GROUP BY a,(a+b)", "SELECT a FROM t GROUP BY ((t.a))",
                "SELECT a FROM t GROUP BY -1", "SELECT a FROM t GROUP BY 'x'", "SELECT a FROM t GROUP BY a IS NULL",
                "SELECT a FROM t GROUP BY a BETWEEN 1 AND 2", "SELECT a FROM t GROUP BY a IN (1,2)",
                "INSERT INTO dst SELECT a FROM t GROUP BY (a+1)", "CREATE VIEW v AS SELECT a FROM t GROUP BY (a+1)",
                "UPDATE t SET a=(SELECT b FROM u GROUP BY (b+1))","DELETE FROM t WHERE id IN (SELECT x FROM u GROUP BY (x+1))"],
    'FUN.005': ["INSERT INTO t SELECT count(a) FROM u", "DELETE FROM t WHERE a<(SELECT count(1) FROM u)",
                "SELECT discount(a) FROM t", "SELECT 'count(a)',count('ab') FROM t",
                "SELECT a FROM t WHERE a IN (SELECT count(x) FROM u)", "INSERT INTO t(a) VALUES (count(a)),(count(b))",
                "CALL p(count(1))", "SELECT count( - 1 ) FROM t", "SELECT COUNT(DISTINCT a) FROM t"],
    'FUN.006': ["UPDATE t SET a=(SELECT sum(x) FROM u)", "CREATE VIEW v AS SELECT sum(a) FROM t",
                "SELECT consum(x) FROM t", "SELECT sum(a),isnull(sum(b)) FROM t",
                "SELECT a IN (sum(1),sum(2)) FROM t", "INSERT INTO t VALUES (sum(1)),(count(2)) ON DUPLICATE KEY UPDATE x=sum(y)",
                "SELECT sum(a) FROM t WHERE x IN (SELECT isnull(sum(x)) FROM u)", "SELECT 'sum(a)'"],
    'FUN.007': ["SELECT 'create trigger demo'", "CREATE TRIGGER tr BEFORE UPDATE ON t FOR EACH ROW SET @n=1",
                "SELECT 1 /* create trigger tr */", "SELECT 'create triggers demo'"],
    'FUN.008': ["SELECT 'recreate procedure p'", "CREATE PROCEDURE p() SELECT 1",
                "CREATE DEFINER=CURRENT_USER PROCEDURE p() SELECT 1", "SELECT 'create procedure'"],
    'FUN.009': ["SELECT 'CREATE FUNCTION f'", "CREATE FUNCTION f(x INT) RETURNS INT RETURN x",
                "SELECT 1 /* create function f */", "SELECT 'create functions f'"],
    'TBL.006': ["SELECT 'replace view old', 'create view new'", "SELECT 'rePlace VIEW v'",
                "CREATE OR REPLACE VIEW v AS SELECT 1", "CREATE ALGORITHM=MERGE VIEW v AS SELECT 1",
                "SELECT 1 /* create view v */"],
    'TBL.007': ["SELECT 'create temporary table example'", "CREATE TEMPORARY TABLE t(a INT)",
                "SELECT 'create temporary tables example'", "SELECT 1 /* create temporary table t */"],
    'ARG.006': ["SELECT 'this not Null'", "SELECT `is null` FROM t", "SELECT a FROM t WHERE a IS NULL",
                "SELECT 'is nullish'", "SELECT 1 /* is null */", "SELECT a FROM t UNION SELECT a FROM u WHERE a IS NULL",
                "UPDATE t SET a=2 WHERE a IS NULL", "SELECT (SELECT a FROM t WHERE a IS NULL)"],
    'FUN.003': ["SELECT 'a||b'", "SELECT `a||b` FROM t", "SELECT a || b FROM t",
                "SELECT 1 /* || */", "SELECT 'a| |b'"],
    'ALI.002': ["SELECT '* As not_an_alias'", "SELECT `* as x` FROM t", "SELECT t.* AS nope FROM t",
                "SELECT '* assets'", "SELECT 1 /* * as ignored */"],
    'COL.011': ["SELECT NULL FROM t", "SELECT NULL", "SELECT (NULL)", "SELECT ' null '",
                "SELECT 'is null'", "SELECT 1 /* null */"],
    'STA.001': ["SELECT 'a!=b'", "SELECT `a!=b` FROM t", "SELECT a != b FROM t",
                "CREATE TABLE t(c TEXT COMMENT '!=')", "SELECT 1 /* != */", "SELECT a <> b FROM t"],
    'LIT.001': ["SELECT '999.012.0.12345'", "SELECT 'label ''1.2.3.4'''",
                "CREATE TABLE t(c INT COMMENT '1.2.3.4')", "SELECT /* '1.2.3.4' */ 1", "SELECT 'x1.2.3.4'"],
    'LIT.002': ["SELECT 'log:2024-1-2'", "SELECT 'id=24 - 1 - 2'", "SELECT 2024-1-2",
                "SELECT '2024-1-2'", "SELECT -2024-1-2", "SELECT\n2024-1-2", "SELECT 'x24-1-2'"],
}


def audit(binary, jar, java):
    if sha(binary) != BINARY:
        raise ValueError("wrong reference build")
    cases = [(rule, q) for rule, queries in CASES.items() for q in queries]
    rows = []
    with tempfile.TemporaryDirectory() as tmp:
        def fixed(mode, sql):
            return subprocess.check_output([str(binary.resolve()), '-online-dsn=', '-test-dsn=',
                '-ignore-rules=SUB.001', '-report-type='+mode, '-query', sql], cwd=tmp, text=True, timeout=20).strip()
        fps = [fixed('fingerprint', sql) for _, sql in cases]
        items = run_workload(cases, fps, tmp, java, jar.resolve(), '--soar-rule-policy', '--soar-ignore-rules', 'SUB.001')
        for (rule, sql), item in zip(cases, items, strict=True):
            upstream = [r for stmt in observe(fixed('json', sql)) for r in stmt['rules'] if r['id'] == rule]
            local = [r for r in item['findings'] if r['code'] == rule]
            if [r['level'] for r in upstream] != [r['severity'] for r in local]:
                raise ValueError((rule, sql, upstream, local))
            if upstream and upstream[0]['position']:
                # These ASCII, comment-free controls share Go byte and Java UTF-16 coordinates.
                pos = upstream[0]['position']
                if not any(loc['span']['start'] == pos for loc in local[0]['locations']):
                    raise ValueError((rule, sql, pos))
            rows.append(dict(rule=rule, sql=sql, level=upstream[0]['level'] if upstream else None))
    return dict(soarSha256=BINARY, jarSha256=sha(jar), cases=rows, ignoreRules=["SUB.001"], liveMysql=False)


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('binary', 'jar'):
        p.add_argument(name, type=Path)
    p.add_argument('--java', default='java')
    print(json.dumps(audit(**vars(p.parse_args())), indent=2))
