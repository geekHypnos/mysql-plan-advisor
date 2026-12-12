"""Inventory only: replay common.TestSQLs through schema-free index hints, not a golden comparison."""
import argparse
from collections import Counter
import csv
import hashlib
import io
import json
import re
import subprocess
import tarfile
from pathlib import Path

from replay_soar import COMMENTS, COMMIT, HERE, parse_table

SOURCE_SHA = "a8e4d41ca7a0362b64d6aca5799b8686fea97af956e01d3c30aee7f464295843"


def read_cases(archive):
    with tarfile.open(archive,"r:gz") as tar:
        source = tar.extractfile(f"soar-{COMMIT}/common/cases.go").read()
    if hashlib.sha256(source).hexdigest()!=SOURCE_SHA:
        raise ValueError("unexpected common/cases.go")
    clean=COMMENTS.sub(lambda m:m[1] if m[1] else re.sub(r"[^\n]"," ",m[0]),source.decode())
    table=re.search(r"TestSQLs\s*=\s*\[\]string\s*",clean)
    cases,_=parse_table(clean,table.end(),1)
    return [(clean.count("\n",0,pos)+1,sql) for pos,sql in cases]


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("archive",type=Path)
    p.add_argument("--java",default="java")
    p.add_argument("--output",type=Path)
    args = p.parse_args()
    cases=read_cases(args.archive)
    inp="".join(json.dumps({"sql":sql,"limits":{}})+"\n" for _,sql in cases)
    jar=HERE.parents[1]/"target/mysql-plan-advisor-0.1-SNAPSHOT.jar"
    proc=subprocess.run([args.java,"-XX:ActiveProcessorCount=2","-Xmx160m","-cp",str(jar),str(HERE/"StaticReplay.java"),"--noenv"],
                        input=inp,text=True,stdout=subprocess.PIPE,timeout=120,check=True)
    result=io.StringIO(newline="")
    writer=csv.writer(result,lineterminator="\n")
    writer.writerow(["source_line","verb","local_entry","local_status","single_column_targets","checked_spans"])
    counts=Counter()
    for (pos,sql),line in zip(cases,proc.stdout.splitlines(),strict=True):
        actual=json.loads(line)
        status=actual["status"]
        if status not in ("HINT","NO_HINT","UNSUPPORTED","NOT_APPLICABLE"):
            p.exit(1,f"unexpected SDK status: {status}\n")
        counts[status]+=1
        writer.writerow([pos,sql.lstrip().split()[0].upper(),actual["entry"],status,
                         "|".join(actual.get("keys",[])),actual.get("spans",0)])
    if args.output: args.output.write_text(result.getvalue(),encoding="utf-8")
    print(f"{len(cases)} common.TestSQLs inputs; {dict(sorted(counts.items()))} (not an upstream parity score)")


if __name__=="__main__":
    main()
