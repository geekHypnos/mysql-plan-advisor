"""Compare 8 CREATE fixtures structurally; scoped grammar, not arbitrary DDL equivalence."""
import argparse,json,re,subprocess,tempfile
from pathlib import Path
from oracle_rewrites import ARCHIVE,BUILDS,COMMIT,sha
from replay_workload_rewrites import read_cases
from replay_rewrites import digest

# Preserve identifier spelling, integer widths, nullability, column AI and table
# options. Reject anything outside these public fixtures rather than stripping tokens.
definition=re.compile(r"\s*CREATE\s+TABLE\s+(\w+)\s*\(\s*(\w+)\s+(BIGINT|INT)(?:\s*\(\s*(\d+)\s*\))?\s+NOT\s+NULL\s+AUTO_INCREMENT\s*\)\s*(?:ENGINE\s*=\s*(\w+))?(?:\s+AUTO_INCREMENT\s*=\s*(\d+))?\s*;?\s*",re.I|re.ASCII)
def shape(sql):
    m=definition.fullmatch(sql)
    if not m:raise ValueError("statement outside fixture grammar")
    table,col,kind,width,engine,start=m.groups()
    return dict(table=table,column=col,type=kind.lower(),width=width,notNull=True,
                columnAutoIncrement=True,engine=engine.lower() if engine else None,tableAutoIncrement=start)

def audit(archive,probe,report,*, soar_build="historical"):
    if sha(archive)!=ARCHIVE:raise ValueError("wrong archive")
    replay=json.loads(report.read_text())
    if replay["commit"]!=COMMIT or replay["soarBinarySha256"]!=BUILDS[soar_build]:raise ValueError("wrong baseline")
    cases,_=read_cases(archive);rows=[]
    with tempfile.TemporaryDirectory() as d:
        for c,r in zip(cases,replay["fixtures"],strict=True):
            if r["comparison"]!="NO_OUTPUT":continue
            if r["line"]!=c.line or r["inputSha256"]!=digest(c.sql) or r["fixedStdout"] or r["exitCode"]!=0:
                raise ValueError("not a verified silent CLI fixture")
            rule,=r["rules"];query,=c.sql;golden,=c.want
            def direct(sql):
                return json.loads(subprocess.check_output([str(probe.resolve()),rule,sql],cwd=d,text=True,timeout=30))
            fixed=direct(query)
            if fixed!=golden:raise ValueError(("callback differs from original Go assertion",c.line))
            local,=r["candidateSql"] or [query]
            result=shape(local)
            if shape(fixed)!=result or shape(direct(fixed))!=result:raise ValueError(("definition differs",c.line))
            changed=shape(query)!=result
            if changed!=bool(r["candidateSql"]):raise ValueError(("unexpected local edit",c.line))
            rows.append(dict(line=c.line,rule=rule,cli="NO_OUTPUT",callbackEqualsGolden=True,
                             definitionChanged=changed,localReason=r["localReason"],result=result))
    if {r["line"] for r in rows}!={350,354,371,375,392,396,400,404}:raise ValueError("fixture inventory changed")
    return dict(commit=COMMIT,jarSha256=replay["jarSha256"],probeSha256=sha(probe),cases=rows)

if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("archive","probe","report"):p.add_argument(name,type=Path)
    print(json.dumps(audit(**vars(p.parse_args())),indent=2))
