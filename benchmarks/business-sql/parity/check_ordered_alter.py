"""Keep fixed JSON dispatch, fixed rewrite text and local ordered diagnostics distinct."""
import argparse
import json
import re
import subprocess
import tempfile
from pathlib import Path
from oracle import COMMIT, observe, sha
from oracle_rewrites import BINARY

CASES = [
    ([("t","a")], {}),
    ([("t","a"),("t","b")], {"t":[0,1]}),
    ([("t","b"),("t","a"),("t","c")], {"t":[0,1,2]}),
    ([("t","a"),("u","b")], {}),
    ([("T","a"),("t","b")], {}),  # server case policy unknown locally; upstream folds names
    ([("t","a"),("u","x"),("t","b"),("u","y")], {"t":[0,2],"u":[1,3]}),
]


def compare(binary,jar,java):
    binary=binary.resolve(); jar=jar.resolve()
    if sha(binary.read_bytes())!=BINARY: raise ValueError("wrong SOAR")
    fixture=Path(__file__).resolve().parents[3]/"src/test/resources/workload/json.fixture.json"
    rows=[]
    with tempfile.TemporaryDirectory() as tmp:
        path=Path(tmp)/"ordered.json"
        def fixed(mode,sql):
            return subprocess.check_output([str(binary),"-online-dsn=","-test-dsn=",*(["-rewrite-rules=mergealter"] if mode=="rewrite" else []),
                "-report-type="+mode,"-query="+";".join(sql)+";"],cwd=tmp,text=True,timeout=30)
        for operations,expected in CASES:
            sql=[f"ALTER TABLE {table} ADD {col} INT" for table,col in operations]
            path.write_text(json.dumps(sql))
            reports=observe(fixed("json",sql))
            if len(reports)!=len(set(sql)) or any(r["id"]=="ALT.002" for s in reports for r in s["rules"]):
                raise ValueError(("unexpected JSON dispatch",sql,reports))
            rewrite=fixed("rewrite",sql); groups={}
            for line in rewrite.strip().splitlines():
                m=re.fullmatch(r"ALTER TABLE `(\w+)` (.*?)\s*;",line,re.I)
                if not m or m[1] in groups:raise ValueError(line)
                groups[m[1]]=[re.fullmatch(r"ADD (\w+) INT",x.strip(),re.I)[1] for x in m[2].split(",")]
            want={t.lower():[c for name,c in operations if name.lower()==t.lower()] for t,_ in operations}
            if groups!=want:raise ValueError(("upstream grouping",groups,want))
            report=json.loads(subprocess.check_output([java,"-jar",str(jar),"workload","--digest",str(fixture),
                "--ordered-ddl",str(path),"--soar-rule-policy","--format","json"],cwd=tmp,text=True,timeout=60))
            ddl=report["orderedDdl"];actual={}
            for f in ddl["findings"]:
                if (f["code"],f["basis"],f["severity"])!=("ALT.002","ORDERED_TARGET_LOCATIONS","L2"):raise ValueError(f)
                t=f["target"]
                if t in actual:raise ValueError(t)
                actual[t]=[]
                for loc in f["locations"]:
                    i=loc["statementIndex"];s=loc["span"]
                    if loc["source"]!="ordered-ddl" or sql[i][s["start"]:s["end"]]!=t:raise ValueError(loc)
                    actual[t].append(i)
            if actual!=expected or ddl["rewrite"]["reasonCode"]!="NOT_REQUESTED":raise ValueError(ddl)
            explicit=None
            if len({t for t,_ in operations})>1:
                private=Path(tmp)/f"private-{len(rows)}.json"
                public=json.loads(subprocess.check_output([java,"-jar",str(jar),"workload","--digest",str(fixture),
                    "--ordered-ddl",str(path),"--soar-rewrite","mergealter","--accept-soar-semantics","mergealter",
                    "--independent-ddl-targets","--include-sql","--private-report",str(private),"--format","json"],
                    cwd=tmp,text=True,timeout=60))["orderedDdl"]
                local=json.loads(private.read_text())["orderedDdl"]
                if "_private" in public:raise ValueError("public candidate leak")
                if len(groups)!=len(set(t for t,_ in operations)):
                    explicit=local["rewrite"].get("detail")
                    if explicit!="AMBIGUOUS_TABLE_IDENTITY" or "_private" in local:raise ValueError(local)
                else:
                    expected_sql=["ALTER TABLE "+t+" "+", ".join("ADD "+c+" INT" for c in cols)+";"
                                  for t,cols in want.items()]
                    if local["_private"]["candidateSql"]!=expected_sql or local["rewrite"]["reasonCode"]!="CANDIDATE_GENERATED":
                        raise ValueError(local)
                    explicit=expected_sql
            rows.append(dict(explicitMultitablePreview=explicit,statements=sql,fixedJsonALT002=False,fixedRewriteColumnsByTable=dict(sorted(groups.items())),
                             localTargetOrdinals=actual,localRewriteReason="NOT_REQUESTED"))
        sql=["ALTER TABLE a ADD x INT","RENAME TABLE a TO b"]
        path.write_text(json.dumps(sql))
        fixed_sql=fixed("rewrite",sql).strip()
        if fixed_sql!="ALTER TABLE `a` ADD x INT ;":raise ValueError(fixed_sql)
        private=Path(tmp)/"rename-private.json"
        proc=subprocess.run([java,"-jar",str(jar),"workload","--digest",str(fixture),"--ordered-ddl",str(path),
            "--soar-rewrite","mergealter","--accept-soar-semantics","mergealter","--include-sql","--private-report",
            str(private),"--format","json"],capture_output=True,text=True,check=True,timeout=60,cwd=tmp)
        public=json.loads(proc.stdout)["orderedDdl"]
        local_sql=json.loads(private.read_text())["orderedDdl"]["_private"]["candidateSql"]
        if "_private" in public or public["rewrite"]["executableDisplay"] or local_sql!="ALTER TABLE a ADD x INT, RENAME TO b;":
            raise ValueError(public)
        terminal=dict(statements=sql,fixedOutput=fixed_sql,localPreview=local_sql,executed=False)
    return dict(standaloneRename=terminal,commit=COMMIT,soarSha256=BINARY,jarSha256=sha(jar.read_bytes()),cases=rows)


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("binary",type=Path);p.add_argument("jar",type=Path);p.add_argument("--java",default="java")
    print(json.dumps(compare(**vars(p.parse_args())),indent=2))
