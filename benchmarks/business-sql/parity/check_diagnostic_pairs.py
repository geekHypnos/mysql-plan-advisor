"""Single-edit SQL controls against both packaged CLIs. No sessions or schema assumptions."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
from oracle import observe, run_workload
from oracle_rewrites import BINARY, COMMIT, sha

# Each tuple is (context with one replacement, trigger, control).
PAIRS = {
    "ALT.001": ("ALTER TABLE t {}", "DEFAULT CHARACTER SET utf8", "ENGINE=InnoDB"),
    "ALT.003": ("ALTER TABLE t {}","DROP COLUMN a", "ADD COLUMN a INT"),
    "ALT.004": ("ALTER TABLE t {}", "DROP PRIMARY KEY", "ADD PRIMARY KEY(a)"),
    "ARG.001": ("SELECT a FROM t WHERE a LIKE '{}x%'", "%", ""),
    "ARG.002": ("SELECT a FROM t WHERE a LIKE 'x{}'", "", "%"),
    "ARG.004": ("SELECT a FROM t WHERE a IN (1,{})", "NULL", "2"),
    "ARG.005": ("SELECT a FROM t WHERE a IN (1,2,3,4,5,6,7,8,9,10{})", ",11", ""),
    "ARG.006": ("SELECT a FROM t WHERE a {}", "IS NULL", "=1"),
    "ARG.007": ("SELECT a FROM t WHERE a {} 'x%'", "REGEXP", "="),
    "ARG.008": ("SELECT a FROM t WHERE a=1 {} a=2", "OR", "AND"),
    "ARG.009": ("SELECT 'abc{}' FROM t", " ", ""),
    "ARG.010": ("SELECT a FROM t{} WHERE a=1", " USE INDEX (ix)", ""),
    "ARG.011": ("SELECT a FROM t WHERE a {}IN (1,2)", "NOT ", ""),
    "ARG.012": ("INSERT INTO t(a) VALUES "+",".join(f"({i})" for i in range(100))+"{}", ",(100)", ""),
    "CLA.001": ("SELECT a FROM t{}", "", " WHERE a=1"),
    "CLA.002": ("SELECT a FROM t ORDER BY {}", "rand()", "RAND()"),
    "CLA.003": ("SELECT a FROM t ORDER BY a LIMIT {},1", "2000", "1"),
    "CLA.004": ("SELECT a FROM t GROUP BY {}", "1", "a"),
    "CLA.005": ("SELECT a FROM t WHERE a=1 ORDER BY {}", "1", "a"),
    "CLA.006": ("SELECT t.a,u.b FROM t,u ORDER BY t.a,{}.b", "u", "t"),
    "CLA.007": ("SELECT a,b FROM t ORDER BY a {}, b ASC", "DESC", "ASC"),
    "CLA.008": ("SELECT a FROM t GROUP BY a{}", "", " ORDER BY a"),
    "CLA.009": ("SELECT a FROM t ORDER BY {}", "ABS(a)", "a"),
    "CLA.010": ("SELECT a FROM t GROUP BY {}", "ABS(a)", "a"),
    "CLA.011": ("CREATE TABLE t(a INT){}", "", " COMMENT='t'"),
    "CLA.014": ("DELETE FROM t{}", "", " WHERE a=1"),
    "CLA.015": ("UPDATE t SET a=1{}", "", " WHERE b=2"),
    "COL.004": ("CREATE TABLE t(a INT{})", "", " DEFAULT 0"),
    "COL.005": ("CREATE TABLE t(a INT{})", "", " COMMENT 'a'"),
    "COL.006": ("CREATE TABLE t("+",".join(f"a{i} INT" for i in range(40))+"{})", ",b INT", ""),
    "COL.009": ("SELECT a FROM t WHERE a={}", "0.00001", "1"),
    "COL.012": ("CREATE TABLE t(a BLOB{})", " NOT NULL", ""),
    "COL.013": ("CREATE TABLE t(a TIMESTAMP{})", "", " DEFAULT CURRENT_TIMESTAMP"),
    "COL.014": ("CREATE TABLE t(a CHAR(10){})", " CHARACTER SET utf8", ""),
    "COL.015": ("CREATE TABLE t(a BLOB DEFAULT {})", "''", "NULL"),
    "COL.016": ("CREATE TABLE t(a INT({}))", "1", "10"),
    "COL.017": ("CREATE TABLE t(a VARCHAR({}))", "3500", "20"),
    "COL.018": ("CREATE TABLE t(a {})", "BOOLEAN", "INT"),
    "COL.019": ("CREATE TABLE t(a TIME{})", "(3)", ""),
    "DIS.001": ("SELECT DISTINCT a,COUNT(DISTINCT b),COUNT(DISTINCT c),COUNT(DISTINCT d),COUNT(DISTINCT e),COUNT({}f) FROM t", "DISTINCT ", ""),
    "DIS.002": ("SELECT COUNT(DISTINCT a{}) FROM t", ",b", ""),
    "DIS.003": ("SELECT DISTINCT {} FROM t", "*", "a"),
    "FUN.002": ("SELECT COUNT(*) FROM t{}", " WHERE a=1", ""),
    "JOI.005": ("SELECT a.id FROM a,b,c,d,e{}", ",f", ""),
    "KEY.001": ("CREATE TABLE t(id INT UNSIGNED{},PRIMARY KEY(id))", "", " AUTO_INCREMENT"),
    "KEY.002": ("CREATE TABLE t(a BOOLEAN{})", "", ", PRIMARY KEY(a)"),
    "KEY.003": ("CREATE TABLE t(a INT{})", ", FOREIGN KEY(a) REFERENCES u(a)", ""),
    "KEY.004": ("CREATE INDEX idx_ab ON t(a{})", ",b", ""),
    "KEY.005": ("CREATE TABLE t(a INT,"+",".join(f"KEY idx_{i}(a)" for i in range(10))+"{})", ",KEY idx_b(a)", ""),
    "KEY.006": ("ALTER TABLE t ADD KEY idx_a(a,b,c,d,e{})", ",f", ""),
    "KEY.007": ("CREATE TABLE t(id INT UNSIGNED AUTO_INCREMENT{})", "", ",PRIMARY KEY(id)"),
    "KEY.008": ("SELECT a FROM t ORDER BY a DESC,b {}", "ASC", "DESC"),
    "KEY.009": ("CREATE {}INDEX idx_a ON t(a)", "UNIQUE ", ""),
    "KEY.010": ("CREATE {}INDEX idx_a ON t(a)", "FULLTEXT ", ""),
    "KWR.002": ("CREATE TABLE t(`{}` INT)", "select", "aid"),
    "KWR.003": ("CREATE TABLE t(`{}` INT)", "books", "book"),
    "KWR.004": ("SELECT a AS `{}` FROM t", "列", "b"),
    "LIT.003": ("ALTER TABLE t MODIFY id {}", "VARCHAR(10)", "INT"),
    "RES.001": ("SELECT {} FROM t GROUP BY a", "b", "a"),
    "RES.003": ("UPDATE t SET a=1 WHERE b=2{}", " LIMIT 1", ""),
    "RES.004": ("UPDATE t SET a=1 WHERE b=2{}", " ORDER BY b", ""),
    "RES.005": ("UPDATE t SET a=1{} b=2 WHERE c=3", " AND", ","),
    "RES.006": ("SELECT a FROM t WHERE 1={}", "2", "b"),
    "RES.007": ("SELECT a FROM t WHERE 1={}", "1", "b"),
    "RES.008": ("SELECT a {}FROM t", "INTO OUTFILE 'results' ", ""),
    "RES.009": ("SELECT a FROM t WHERE a={}1", "b=", ""),
    "STA.002": ("SELECT a FROM db.{}t", " ", ""),
    "STA.003": ("ALTER TABLE t ADD INDEX {}a(a)", "", "idx_"),
    "STA.004": ("CREATE TABLE `{}abc`(a INT)", " ", ""),
    "SUB.003": ("SELECT {}* FROM t,u", "DISTINCT ", ""),
    "SUB.004": ("SELECT a FROM t WHERE a IN (SELECT b FROM u WHERE b IN (SELECT c FROM v WHERE c IN (SELECT d FROM w WHERE d IN (SELECT e FROM x{}))))", " WHERE e IN (SELECT f FROM y)", ""),
    "SUB.005": ("SELECT a FROM t WHERE a IN (SELECT b FROM u ORDER BY b{})", " LIMIT 1", ""),
    "SUB.006": ("SELECT a FROM t WHERE a IN (SELECT {} FROM u)", "MAX(b)", "b"),
    "TBL.001": ("CREATE TABLE t(a INT){}", " PARTITION BY HASH(a) PARTITIONS 2", ""),
    "TBL.002": ("CREATE TABLE t(a INT){}", "", " ENGINE=InnoDB"),
    "TBL.004": ("CREATE TABLE t(a INT){}", " AUTO_INCREMENT=10", ""),
    "TBL.005": ("CREATE TABLE t(a INT) DEFAULT CHARSET={}", "latin1", "utf8mb4"),
    "CLA.012": ("SELECT "+("a,"*1016)+"aa{} FROM t", "x", ""),
    "COL.011": ("SELECT {} FROM t", "NULL", "'NULL'"),
    "JOI.006": ("SELECT a FROM t WHERE a IN ({})", "SELECT b FROM u", "1,2"),
    "ALI.001": ("SELECT a {} FROM t WHERE id=1", "b", "AS b"),
    "ALI.002": ("SELECT t.*{} FROM t WHERE id=1", " AS k", ""),
    "ALI.003": ("SELECT a AS {} FROM t WHERE id=1", "a", "b"),
    "CLA.013": ("SELECT a,COUNT(*) FROM t GROUP BY a{}", " HAVING COUNT(*)>1", ""),
    "COL.001": ("SELECT {} FROM t WHERE id=1", "*", "id"),
    "COL.002": ("INSERT INTO t{} VALUES (123)", "", "(id)"),
    "COL.003": ("CREATE TABLE t(id INT{} AUTO_INCREMENT PRIMARY KEY)", "", " UNSIGNED"),
    "COL.008": ("CREATE TABLE t(a {}(100))", "CHAR", "VARCHAR"),
    "COL.010": ("CREATE TABLE t(a {})", "ENUM('a','b')", "VARCHAR(20)"),
    "FUN.001": ("SELECT a FROM t WHERE {}=1", "YEAR(b)", "b"),
    "FUN.003": ("SELECT a {} b FROM t", "||", "OR"),
    "FUN.004": ("SELECT {}() FROM t", "sysdate", "now"),
    "FUN.005": ("SELECT COUNT({}) FROM t", "a", "*"),
    "FUN.006": ("SELECT {} FROM t", "SUM(a)", "ISNULL(SUM(a))"),
    "FUN.007": ("SELECT '{} trigger tr' FROM t", "create", "drop"),
    "FUN.008": ("SELECT '{} procedure p' FROM t", "create", "drop"),
    "FUN.009": ("SELECT '{} function f' FROM t", "create", "drop"),
    "JOI.001": ("SELECT a.id FROM a {} b JOIN c ON b.id=c.id", ",", "JOIN"),
    "JOI.002": ("SELECT x.id FROM t AS x JOIN {} AS y ON x.id=y.id", "t", "u"),
    "JOI.007": ("UPDATE t {} SET t.a=1 WHERE t.id=1", "JOIN u ON t.id=u.id", ""),
    "JOI.008": ("SELECT a.id FROM s.a JOIN {}.b ON a.id=b.id", "r", "s"),
    "KWR.001": ("SELECT {}a FROM t", "SQL_CALC_FOUND_ROWS ", ""),
    "LCK.001": ("INSERT INTO t(a) {}", "SELECT a FROM u", "VALUES (123)"),
    "LCK.002": ("INSERT INTO t(a) VALUES (123){}", " ON DUPLICATE KEY UPDATE a=2", ""),
    "LIT.001": ("SELECT '{}' FROM t", "192.0.2.140", "192.0.2"),
    "LIT.002": ("SELECT a FROM t WHERE d<{}", "2020-01-01", "'2020-01-01'"),
    "RES.002": ("SELECT a FROM t WHERE b=1{} LIMIT 5", "", " ORDER BY a"),
    "SEC.001": ("{} TABLE t", "TRUNCATE", "ANALYZE"),
    "SEC.002": ("CREATE TABLE t({} VARCHAR(80))", "password", "nickname"),
    "SEC.003": ("{} TABLE t", "DROP", "ANALYZE"),
    "STA.001": ("SELECT a FROM t WHERE a{}1", "!=", "<>"),
    "SUB.001": ("SELECT a FROM t WHERE a IN ({})", "SELECT a FROM u", "1,2"),
    "SUB.002": ("SELECT a FROM t UNION {}SELECT a FROM u", "", "ALL "),
    "TBL.003": ("CREATE TABLE {}(id INT)", "dual", "t"),
    "TBL.006": ("SELECT '{} view v' FROM t", "create", "drop"),
    "TBL.007": ("CREATE {}TABLE t(id INT)", "TEMPORARY ", ""),
}


UNMASKED = {"COL.011","JOI.006"}


def groups(isolated):
    if isolated:
        import csv
        with Path(__file__).with_name("diagnostics.csv").open() as stream:
            registered = {row["规则"] for row in csv.DictReader(stream)}
        if len(registered) != 125 or not PAIRS.keys() <= registered:
            raise ValueError("wrong registry")
        for code in PAIRS:
            # ERR.000 is emitted separately from the heuristic registry, e.g. on
            # wildcard aliases; retain it in the regular run but not this one.
            yield [code], ",".join(sorted((registered - {code}) | {"ERR.000"}))
    else:
        yield [c for c in PAIRS if c not in UNMASKED], ""
        yield [c for c in PAIRS if c in UNMASKED], "SUB.001"


def audit(binary, jar, java, isolated=False, *, rebuilt=False):
    from oracle_rewrites import REBUILT
    expected = REBUILT if rebuilt else BINARY
    if sha(binary)!=expected:
        raise ValueError("wrong SOAR binary")
    build=sha(jar)
    rows=[]
    with tempfile.TemporaryDirectory() as tmp:
        for codes, ignored in groups(isolated):
            cases=[]
            for rule in codes:
                context,on,off=PAIRS[rule]
                cases.extend((rule,context.format(value)) for value in (on,off))
            flags=['-ignore-rules='+ignored] if ignored else []
            options=['--soar-ignore-rules',ignored] if ignored else []
            def fixed(mode,sql):
                return subprocess.check_output([str(binary.resolve()),'-online-dsn=','-test-dsn=',
                    *flags,'-report-type='+mode,'-query',sql],cwd=tmp,text=True,timeout=30).strip()
            fps=[fixed('fingerprint',sql) for _,sql in cases]
            local=run_workload(cases,fps,tmp,java,jar.resolve(),'--soar-rule-policy',*options)
            for i,((rule,sql),item) in enumerate(zip(cases,local,strict=True)):
                raw=fixed('json',sql)
                reports=observe(raw) if raw else []
                if len(reports)!=1:
                    raise ValueError(('no single report',rule,sql))
                rules={r['id']:r['level'] for r in reports[0]['rules'] if r['id']!='OK'}
                findings=item['findings']
                actual={(f['code'],f['severity']) for f in findings}
                locations=[loc for f in findings if f['code']==rule for loc in f['locations']]
                problems=[]
                if (rule in rules)!=(i%2==0): problems.append('unexpected upstream polarity')
                if isolated and set(rules)-{rule}: problems.append('other rule still active')
                if set(rules.items())!=actual: problems.append('code or level difference')
                if i%2==0 and not locations: problems.append('no local evidence')
                for loc in locations:
                    if loc['source']=='example.query':
                        span=loc['span']
                        if not 0<=span['start']<span['end']<=len(sql): problems.append('invalid span')
                rows.append(dict(rule=rule,flags=flags,positive=i%2==0,sql=sql,upstream=rules,
                    workload=sorted(actual),locations=locations,problems=problems))
    if sha(jar)!=build: raise ValueError('JAR changed')
    return dict(commit=COMMIT,jarSha256=build,soarSha256=expected,liveMysql=False,pairs=len(PAIRS),cases=rows)


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    for name in ('binary','jar'):p.add_argument(name,type=Path)
    p.add_argument('--java',default='java')
    p.add_argument('--isolated',action='store_true',help='ignore every other registered diagnostic on both CLIs')
    report=audit(**vars(p.parse_args()))
    print(json.dumps(report,indent=1,ensure_ascii=False))
    if any(r['problems'] for r in report['cases']):raise SystemExit('diagnostic pair mismatch')
