"""Exercise disabled, selected, control and second-pass behavior of the packaged offline workflow."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile
from oracle_rewrites import COMMIT, compare, require_binary, sha
from replay_workload_rewrites import NAMES, RISK

SAMPLES={
    "dml2select":"UPDATE t SET a=2 WHERE id=1",
    "star2columns":"SELECT * FROM t",
    "insertcolumns":"INSERT INTO t VALUES (123)",
    "having":"SELECT a FROM t GROUP BY a HAVING a=1",
    "orderbynull":"SELECT a FROM t GROUP BY a",
    "unionall":"SELECT a FROM t UNION SELECT a FROM u",
    "or2in":"SELECT a FROM t WHERE a=1 OR a=2",
    "innull":"SELECT a FROM t WHERE a IN (1,NULL)",
    "or2union":"SELECT a FROM t WHERE a=1 OR b=2",
    "dmlorderby":"UPDATE t SET a=2 WHERE id=1 ORDER BY b",
    "sub2join":"SELECT a FROM t WHERE a IN (SELECT b FROM u)",
    "join2sub":"SELECT t.a FROM t JOIN u ON t.a=u.a",
    "distinctstar":"SELECT DISTINCT * FROM t",
    "standard":"SeLeCt  a  FrOm t",
    "mergealter":["ALTER TABLE t ADD a INT","ALTER TABLE t ADD b INT"],
    "alwaystrue":"SELECT a FROM t WHERE 1=1 AND a=1",
    "countstar":"SELECT COUNT(a) FROM t",
    "innodb":"CREATE TABLE t(a INT) ENGINE=MyISAM",
    "autoincrement":"CREATE TABLE t(id INT AUTO_INCREMENT PRIMARY KEY) AUTO_INCREMENT=10",
    "intwidth":"CREATE TABLE t(a INT(5))",
    "truncate":"DELETE FROM t",
    "rmparenthesis":"SELECT a FROM t WHERE (a=1)",
    "delimiter":"SELECT a FROM t",
}
CONSENT=RISK|{"having","or2in","distinctstar"}


def run(jar, java, rule, sql, enabled, *, consent=True):
    ordered=rule=="mergealter"
    with tempfile.TemporaryDirectory() as tmp:
        d=Path(tmp)
        args=[java,"-jar",str(jar.resolve()),"workload","--digest","digest","--format","json"]
        if enabled:args+=["--include-sql","--private-report","private"]
        if ordered:
            (d/"ddl").write_text(json.dumps(sql))
            args+=["--ordered-ddl","ddl"]
        entries=[] if ordered else [dict(checksum="AB",attribute="fingerprint",fingerprint="fixture",query_count=1,
                                          metrics={"Query_time":{"sum":"1"}},example={"query":sql})]
        (d/"digest").write_text(json.dumps(dict(classes=entries)))
        if enabled:
            args+=["--soar-rewrite",rule]
            if consent and rule in CONSENT:args+=["--accept-soar-semantics",rule]
        result=subprocess.run(args,cwd=d,text=True,capture_output=True,timeout=30,check=True)
        report=json.loads((d/"private").read_text() if enabled else result.stdout)
        row=report["orderedDdl"] if ordered else report["items"][0]
        outputs=row.get("_private",{}).get("candidateSql",[])
        if isinstance(outputs,str):outputs=[outputs]
        reason=row["rewrite"]["reasonCode"]
        steps=row.get("rewriteSteps",[])
        if "_private" in result.stdout or (reason=="CANDIDATE_GENERATED")!=bool(outputs):
            raise ValueError(("output contract",rule))
        if rule in RISK and not ordered and outputs:
            candidate,=row["candidates"]
            if (not consent or candidate["kind"]!="SEMANTICS_CHANGE_PREVIEW"
                    or candidate["executableDisplay"] is not False or row["verification"]["reasonCode"]!="OFFLINE_MODE"):
                raise ValueError(("risk preview must not be executable",rule))
        if not enabled and (steps or outputs or row.get("candidates")):raise ValueError(("rule active without request",rule))
        if any(step["rule"]!=rule for step in steps):raise ValueError(("unexpected rule",rule))
        return dict(reason=reason,steps=[s["reasonCode"] for s in steps],outputs=outputs)


def validate(row):
    rule=row["rule"]
    if rule in RISK-{"mergealter"}:
        refused=row["withoutConsent"]
        if refused["outputs"] or refused["steps"]!=["SEMANTIC_CONSENT_REQUIRED"]:
            raise ValueError(("missing semantic consent gate",rule))
    first=row["first"]
    out=first["outputs"]
    status=row["comparison"]
    if row["disabled"]["reason"]!=("NOT_REQUESTED" if rule=="mergealter" else "OFFLINE_MODE"):
        raise ValueError(("unexpected disabled state",rule))
    if rule in {"innull","or2union","join2sub","star2columns","insertcolumns","countstar","sub2join"}:
        reason="UPSTREAM_NO_OP" if rule in {"innull","or2union","join2sub"} else "METADATA_REQUIRED"
        if status!="NO_LOCAL_CANDIDATE" or first["steps"]!=[reason] or out:
            raise ValueError(("wrong offline refusal",rule))
        if rule=="countstar":
            if compare(row["upstream"],"SELECT COUNT(*) FROM t") not in ("EXACT","LEXICAL"):
                raise ValueError("upstream COUNT changed")
        elif row["upstream"]!=row["sql"]:raise ValueError(("upstream changed",rule))
        return
    if len(out)!=1:raise ValueError(("missing candidate",rule))
    expected_ddl={
        "innodb":"CREATE TABLE t(a INT) ENGINE=InnoDB",
        "autoincrement":"CREATE TABLE t(id INT AUTO_INCREMENT PRIMARY KEY) AUTO_INCREMENT=1",
        "intwidth":"CREATE TABLE t(a INT(10))",
    }
    if rule in expected_ddl:
        if status!="NO_OUTPUT" or out[0]!=expected_ddl[rule]:raise ValueError(("DDL changed",rule))
    elif rule=="mergealter":
        if row["upstream"]!="ALTER TABLE `t` ADD a INT, ADD b INT ;" or out[0]!="ALTER TABLE t ADD a INT, ADD b INT;":
            raise ValueError("unexpected merge output")
    elif status not in ("EXACT","LEXICAL"):raise ValueError(("unexpected rewrite mismatch",rule))


def audit(binary,jar,java, *, soar_build="historical"):
    binary_hash = require_binary(binary, soar_build)
    if set(NAMES.values())!=set(SAMPLES):raise ValueError("wrong binary or incomplete rules")
    build=sha(jar)
    rows=[]
    for rule,sql in SAMPLES.items():
        disabled=run(jar,java,rule,sql,False)
        first=run(jar,java,rule,sql,True)
        candidate=first["outputs"]
        control=["ALTER TABLE t ADD a INT","ALTER TABLE u ADD b INT"] if rule=="mergealter" else "SELECT a FROM t"
        if rule=="delimiter":control+=";"
        negative=run(jar,java,rule,control,True)
        if negative["outputs"]:raise ValueError(("unexpected control candidate",rule,negative))
        repeat=run(jar,java,rule,(candidate if isinstance(sql,list) else candidate[0]) if candidate else sql,True)
        if repeat["outputs"] or (not candidate and repeat!=first):raise ValueError(("unstable repeat",rule,repeat))
        with tempfile.TemporaryDirectory() as tmp:
            query=sql if isinstance(sql,str) else ";".join(sql)+";"
            proc=subprocess.run([str(binary.resolve()),"-online-dsn=","-test-dsn=","-report-type=rewrite",
                "-rewrite-rules="+rule,"-query",query],text=True,capture_output=True,cwd=tmp,timeout=30)
        fixed=proc.stdout.strip()
        status=("CLI_ERROR" if proc.returncode else "NO_OUTPUT" if not fixed else
                "NO_LOCAL_CANDIDATE" if not candidate else compare(fixed,";".join(candidate)))
        rows.append(dict(rule=rule,sql=sql,disabled=disabled,first=first,repeat=repeat,control=control,
                         negative=negative,upstream=fixed,comparison=status))
        if rule in RISK-{"mergealter"}:
            rows[-1]["withoutConsent"]=run(jar,java,rule,sql,True,consent=False)
        validate(rows[-1])
    if sha(jar)!=build:raise ValueError("JAR changed")
    return dict(commit=COMMIT,jarSha256=build,soarSha256=binary_hash,liveMysql=False,cases=rows)


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("binary","jar"):p.add_argument(name,type=Path)
    p.add_argument("--java",default="java")
    print(json.dumps(audit(**vars(p.parse_args())),ensure_ascii=False,indent=1))
