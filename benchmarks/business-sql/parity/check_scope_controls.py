"""Independent fixed-CLI controls: asserting selected codes, NOT full findings equivalence."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

from oracle import COMMIT, observe, run_workload, sha


def cases():
    for expr, expected in [("0","RES.007"),("'word'","RES.007"),("'A' = 'a'","RES.006"),
                           ("'a\\qb' = 'aqb'","RES.007"),("NULL",""),("1 = 01","RES.006"),("1 <=> '1'","RES.007")]:
        yield "SELECT a FROM t WHERE "+expr, {"RES.006","RES.007"}, expected
    for cols, key in [("id INT PRIMARY KEY","KEY.007"),("id INT, PRIMARY KEY(id)","KEY.001"),
                      ("id INT AUTO_INCREMENT, PRIMARY KEY(id)","KEY.007"),("id INT, PRIMARY KEY(ID)",""),
                      ("id INT UNSIGNED AUTO_INCREMENT, PRIMARY KEY(id)","")]:
        yield "CREATE TABLE t("+cols+")", {"KEY.007","KEY.001"}, key
    for sql, has in [
        ("SELECT a FROM t WHERE a IN (SELECT a FROM `t`)",True),
        ("SELECT x.a FROM db1.t x JOIN db2.t y ON x.a=y.a",True),
        ("SELECT a FROM T WHERE a IN (SELECT a FROM t)",False),
        ("SELECT a FROM t UNION SELECT a FROM t",False)
    ]: yield sql, {"JOI.002"}, "JOI.002" if has else ""
    for sql, has in [("SELECT f(a) k FROM t GROUP BY k",True),("SELECT a k FROM t GROUP BY k",False),
                     ("SELECT f(a) K FROM t GROUP BY k",False),("SELECT f(a) k FROM t GROUP BY t.k",False)]:
        yield sql, {"CLA.010"}, "CLA.010" if has else ""
    yield "CREATE TABLE t(a INT) DEFAULT COLLATE=latin1_bin", {"TBL.005","TBL.008"}, ""


def dialect_cases():
    for sql in [
        "CREATE TEMPORARY TABLE scratch(id INT)", "DROP TEMPORARY TABLE scratch",
        "CREATE FUNCTION f(x INT) RETURNS INT RETURN x", "CREATE PROCEDURE p() SELECT 1",
        "CREATE TRIGGER tr AFTER INSERT ON t FOR EACH ROW SET @n=1",
        "SELECT a INTO @v FROM t", "SELECT a INTO OUTFILE 'synthetic' FROM t",
        "SELECT t.* AS nope FROM t", "USE db\nSELECT a FROM t",
    ]: yield sql, {"ERR.000"}, "ERR.000"
    for sql in ["SELECT 'CREATE TEMPORARY TABLE t' AS msg FROM t","SELECT t.* FROM t","SELECT a*b AS c FROM t",
                 "SELECT `into` FROM t","SELECT a /* INTO OUTFILE 'x' */ FROM t","USE `temporary`",
                 "CREATE TABLE t(id INT)","SHOW TABLES"]:
        yield sql, {"ERR.000"}, ""
    for sql,scope,expected in [
        ("SELECT * FROM t WHERE a=b=c",{"COL.001","RES.009"},"RES.009"),
        ("SELECT * FROM t WHERE (a=b)=c",{"COL.001"},"COL.001"),
        ("INSERT INTO dst(a) SELECT * FROM src",{"COL.001"},"COL.001"),
        ("INSERT INTO dst(a) SELECT COUNT(*) FROM src",{"COL.001"},""),
        ("CREATE VIEW v AS SELECT 1",{"KEY.002"},"KEY.002"),
        ("CREATE OR REPLACE VIEW v AS SELECT 1",{"KEY.002"},"KEY.002"),
        ("CREATE VIEW v AS SELECT 'unique key'",{"KEY.002"},""),
        ("CREATE TABLE t(a TEXT,b BLOB,c TEXT)",{"COL.007"},""),
        ("CREATE UNIQUE INDEX wrong ON t(a)",{"STA.003"},""),
        ("ALTER TABLE t ADD UNIQUE INDEX wrong(a)",{"STA.003"},"STA.003"),
    ]: yield sql,scope,expected


def group_cases():
    for fields,keys,hit in [
        ("x,y","1",False),("x","y-x",False),("x-y y","y",True),("f(x) y","y",False),
        ("x","f(y)",False),("*,x","x",False),("x,*","x",True),("t.*","x",False),
        ("x*y","x,y",True),("sum(y)","x",False),("X","x",True),("x","y having exists(select 1 from s)",False),
    ]: yield "SELECT "+fields+" FROM t GROUP BY "+keys, {"RES.001"}, "RES.001" if hit else ""
    for col,partial in [("status int",True),("`status` int",False),("k enum('a','b')",False),
                        ("active boolean",True),("active tinyint(1)",False),("a text, fulltext key ix(a)",True)]:
        yield "CREATE TABLE t("+col+")",{"CLA.011","KEY.002","KEY.007"},"KEY.002" if partial else "CLA.011 KEY.007"
    for expr,hit in [("a b",True),("a AS b",False),("f(x) y",False),("1 y",False),("`select` `order`",True)]:
        yield "SELECT "+expr+" FROM t",{"ALI.001"},"ALI.001" if hit else ""
    for q,code in [
        ("SELECT COUNT(t.a) FROM t WHERE a=1",""),("SELECT COUNT(a_b) FROM t WHERE a=1","FUN.002"),
        ("SELECT COUNT(*) FROM t WHERE a=1","FUN.002"),("SELECT COUNT(a) FROM t WHERE a=1","FUN.002 FUN.005"),
        ("SELECT a FROM t GROUP BY SUM(col1)","FUN.006"),("SELECT ISNULL(SUM(a)) FROM t",""),
        ("SELECT ISNULL( SUM(a) ) FROM t","FUN.006"),("SELECT SUM('literal') FROM t","FUN.006"),
        ("SELECT SUM(`a`) FROM t",""),("SELECT 'sum(a)' FROM t",""),
    ]: yield q,{"FUN.002","FUN.005","FUN.006"},code
    for q,scope,code in [
        ("SELECT id,data INTO @x,@y FROM t LIMIT 1", {"ALI.001","ERR.000"},"ERR.000"),
        ("SELECT a || b FROM t",{"ARG.008"},"ARG.008"),("SELECT 'a || b' FROM t",{"ARG.008"},""),
        ("SELECT a FROM t WHERE a=b OR b=c=d",{"ARG.008"},""),
        ("SELECT col AS 列 FROM t",{"CLA.001","ERR.000"},""),
        ("SELECT col AS `列` FROM t",{"CLA.001","ERR.000"},"CLA.001"),
    ]: yield q,scope,code


LIMITS = dict.fromkeys(("max-in-count","max-value-count","max-index-cols-count",
                        "max-index-count","max-column-count","max-subquery-depth"), 2) | {"spaghetti-query-length":16}


def function_cases():
    for sql,hit in [
        # The original Go test has nested slices; these five inputs are outside
        # the 349 single-slice replay and are compared with final CLI output here.
        ("select id from t where substring(name,1,3)='abc';",True),
        ("SELECT * FROM tbl WHERE UNIX_TIMESTAMP(loginTime) BETWEEN UNIX_TIMESTAMP('2018-11-16 09:46:00 +0800 CST') AND UNIX_TIMESTAMP('2018-11-22 00:00:00 +0800 CST')",True),
        ("select id from t where num/2 = 100",True),
        ("select id from t where 'abc'=substring(name,1,3);",False),
        ("select id from t where col = (select 1)",False),
        ("SELECT a FROM t WHERE 'abc'=SUBSTRING(name,1,3)",False),
        ("SELECT a FROM t WHERE a=(SELECT 1)",False),
        ("SELECT a FROM t WHERE a/2=100",True),
        ("SELECT a FROM t WHERE a BETWEEN f(1) AND 2",True),
        ("SELECT a FROM t WHERE a NOT BETWEEN 1 AND f(2)",True),
        ("SELECT a FROM t WHERE f(a) BETWEEN 1 AND 2",True),
        ("SELECT a FROM t WHERE a BETWEEN b AND 2",False),
        ("SELECT a BETWEEN f(1) AND 2 FROM t",True),
        ("SELECT a FROM t WHERE b=2 AND a BETWEEN f(1) AND 2",True),
        ("SELECT a FROM t JOIN u ON f(t.id)=u.id",True),
        ("SELECT a FROM t HAVING SUM(a)>0",True),
        ("SELECT a FROM t ORDER BY f(a)=2",True),
        ("UPDATE t SET b=1 WHERE f(a)>1",True),
        ("DELETE FROM t WHERE a BETWEEN 1 AND f(2)",True),
        ("INSERT INTO t SELECT f(a)=3 FROM u",True),
        ("SELECT a FROM t WHERE f(a) IN (1,2)",True),
        ("SELECT a FROM t WHERE f(a) LIKE 'ab%'",True),
        ("SELECT a FROM t WHERE f(a) IS NULL",False),
        ("SELECT a FROM t WHERE (a)=1",True),
        ("SELECT a FROM t WHERE a=b=c AND f(z)=1",False),
        ("SELECT a FROM t WHERE (a=b)=c",True),
        ("SELECT a FROM t WHERE NULL=a",True),
        ("SELECT a FROM t WHERE -1=a",False),
        ("SELECT a FROM t WHERE +a=b",True),
        ("SELECT a FROM t WHERE -1.2=b",True),
        ("SELECT a FROM t WHERE 0xff=b",False),
        ("SELECT a FROM t WHERE DATE '2020-01-01'=b",False),
        ("SELECT a FROM t WHERE f(a)<=>b",True),
        ("SELECT a FROM t WHERE TRUE=a",True),
        ("SELECT a FROM t WHERE `true`=a",False),
    ]: yield sql,{"FUN.001"},"FUN.001" if hit else ""


def inactive_cases():
    # A callable SDK heuristic is not necessarily dispatched by the fixed binary.
    for sql,scope in [
        ("SELECT a.id FROM a LEFT JOIN b ON a.id=b.id WHERE b.id>0",{"JOI.003","JOI.004"}),
        ("SELECT a.id FROM a LEFT JOIN b ON a.id=b.id WHERE b.id IS NULL",{"JOI.003","JOI.004"}),
        ("SELECT a.id FROM a JOIN b ON a.id=b.id",{"JOI.003","JOI.004"}),
        ("USE db",{"LIT.004"}),("USE db;",{"LIT.004"}),("SHOW TABLES",{"LIT.004"}),
        ("CREATE TABLE t(c VARCHAR(12)) COLLATE=latin1_bin",{"TBL.008"}),
        ("CREATE TABLE t(c VARCHAR(12) COLLATE latin1_bin)",{"TBL.008"}),
        ("CREATE TABLE t(c INT)",{"TBL.008","COL.007"}),
        ("CREATE TABLE t(a BLOB,b TEXT,c TEXT)",{"COL.007"}),
    ]: yield sql,scope,""


def unmasked_cases():
    for code,sql,hit in [
        ("JOI.006","SELECT a FROM t WHERE a IN (SELECT b FROM u)",True),
        ("JOI.006","SELECT a FROM t WHERE a IN (SELECT b FROM t)",False),  # JOI.002 still active
        ("JOI.006","SELECT a FROM t WHERE a IN (1,2)",False),
        ("COL.011","SELECT NULL FROM t",True),("COL.011","SELECT 'NULL' FROM t",False),
        ("FUN.001","SELECT a FROM t WHERE f(a)=1",True),("FUN.001","SELECT a FROM t WHERE a=f(1)",False),
    ]: yield sql,{code},code if hit else ""


def threshold_cases():
    # Exercise the final CLI, not just the SDK callback: conflict filtering matters.
    for field in ("a","aa","aaa"):
        yield "SELECT "+field+" FROM t", {"CLA.012"}, "CLA.012" if field=="aaa" else ""
    for n in (1, 2, 3):
        cols = list("abc"[:n])
        values = ",".join(str(i) for i in range(n))
        rows = ",".join(f"({i})" for i in range(n))
        defs = ",".join(f"{c} INT" for c in cols)
        keys = ",".join(f"KEY k{i}(a)" for i in range(n))
        for code, sql in [
            ("ARG.005",f"SELECT a FROM t WHERE a IN ({values})"),
            ("ARG.012",f"INSERT INTO t(a) VALUES {rows}"),
            ("ARG.012",f"REPLACE INTO t(a) VALUES {rows}"),
            ("COL.006",f"CREATE TABLE t({defs})"),
            ("KEY.005",f"CREATE TABLE t(a INT,{keys})"),
            ("KEY.006",f"CREATE TABLE t({defs},KEY k({','.join(cols)}))"),
            ("KEY.006",f"ALTER TABLE t ADD KEY k({','.join(cols)})"),
        ]: yield sql, {code}, code if n>2 else ""
    for term, expected in [("IN (1,2,NULL)","ARG.004"),("NOT IN (1,2,3)",""),
                           ("NOT IN (1,2,NULL)","ARG.004")]:
        yield "SELECT a FROM t WHERE a "+term, {"ARG.004","ARG.005"}, expected
    for term, expected in [("a IN (1,NULL) OR b IN (1,2,3)", "ARG.005"),
                           ("a IN (1,2,3) OR b IN (1,NULL)", "ARG.004"),
                           ("(a IN (1,NULL)) IN (1,2,3)", "ARG.005")]:
        yield "SELECT a FROM t WHERE "+term, {"ARG.004","ARG.005"}, expected
    for sql,hit in [("SELECT a FROM t",False),("SELECT a FROM t WHERE a IN (SELECT b FROM u)",False),
                    ("SELECT a FROM t WHERE a IN (SELECT b FROM u WHERE b IN (SELECT c FROM v))",True),
                    ("SELECT a FROM t WHERE a IN (SELECT b FROM u) AND a IN (SELECT c FROM v)",True)]:
        yield sql, {"SUB.004"}, "SUB.004" if hit else ""


def compare(binary, jar, java, dialect=False, grouped=False, thresholds=False, unmasked=False, inactive=False, functions=False):
    if sha(binary.read_bytes())!="a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c":
        raise ValueError("not the pinned reference binary")
    selected=list(function_cases() if functions else inactive_cases() if inactive else unmasked_cases() if unmasked else threshold_cases() if thresholds else group_cases() if grouped else dialect_cases() if dialect else cases()); refs=[]; fingerprints=[]
    with tempfile.TemporaryDirectory() as tmp:
        flags=[]; local_options=[]
        if unmasked:
            flags=["-ignore-rules=SUB.001"];local_options=["--soar-ignore-rules","SUB.001"]
        if thresholds:
            flags=[f"-{k}={v}" for k,v in LIMITS.items()]
            config=Path(tmp)/"limits.json";config.write_text(json.dumps(LIMITS))
            local_options=["--soar-config",str(config)]
        levels=[]
        for sql, codes, _ in selected:
            def run(mode):
                return subprocess.check_output([str(binary.resolve()),"-online-dsn=","-test-dsn=",
                    *flags,"-report-type="+mode,"-query="+sql],cwd=tmp,text=True,timeout=30)
            ref,=observe(run("json"));refs.append(sorted(r["id"] for r in ref["rules"] if r["id"] in codes))
            levels.append({r["id"]:r["level"] for r in ref["rules"] if r["id"] in codes})
            fingerprints.append(run("fingerprint").strip())
        items=run_workload([("scope-control",q) for q,_,_ in selected],fingerprints,tmp,java,jar.resolve(),"--soar-rule-policy",*local_options)
    output=[]
    for (q, scope, expected),ref,item,level in zip(selected,refs,items,levels,strict=True):
        local=sorted({f["code"] for f in item["findings"] if f["code"] in scope})
        if local!=ref or ref!=expected.split():raise ValueError((q,expected,ref,local))
        extra={}
        if thresholds or unmasked or functions:
            for f in item["findings"]:
                if f["code"] in scope and f.get("severity")!=level[f["code"]]:
                    raise ValueError((q,level,f))
            extra["verifiedLevels"]=level
        output.append(dict(input=q,checked=sorted(scope),fixed=ref,local=local,**extra))
    return dict(commit=COMMIT,jarSha256=sha(jar.read_bytes()),controls=output,**({"sharedConfig":LIMITS} if thresholds else {"ignoreRules":["SUB.001"]} if unmasked else {}))


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("binary",type=Path);p.add_argument("jar",type=Path);p.add_argument("--java",default="java")
    group=p.add_mutually_exclusive_group()
    group.add_argument("--functions",action="store_true",help="fixed comparison callback across expressions and statement contexts")
    group.add_argument("--inactive",action="store_true",help="verify absent final diagnostics, not positive implementation coverage")
    group.add_argument("--unmasked",action="store_true",help="replace ignore list to expose normally hidden rules")
    group.add_argument("--thresholds",action="store_true",help="compare configurable limits below, at and above boundaries")
    group.add_argument("--grouped",action="store_true",help="group, lexer, TableSpec and aggregate controls")
    group.add_argument("--dialect",action="store_true",help="use fixed grammar and DDL dispatch controls")
    print(json.dumps(compare(**vars(p.parse_args())),indent=2))
