"""Compare the fixed client formatter to the private output of the packaged workload."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path
from oracle_rewrites import BINARY, COMMIT, sha


def compare(binary, jar, java):
    binary=binary.resolve(); jar=jar.resolve()
    if sha(binary)!=BINARY:raise ValueError("wrong SOAR binary")
    rows=[]
    for sql,term in [("SELECT 1","$$"),("SHOW TABLES","//"),("SELECT 'not_a_terminator' FROM t","||")]:
        with tempfile.TemporaryDirectory() as d:
            cwd=Path(d)
            upstream=subprocess.check_output([str(binary),"-online-dsn=","-test-dsn=","-report-type=rewrite",
                "-rewrite-rules=delimiter","-delimiter="+term,"-query="+sql],cwd=d,text=True,timeout=30).rstrip("\n")
            digest={"classes":[{"attribute":"fingerprint","checksum":"AB","fingerprint":"fixture","query_count":1,
                "metrics":{"Query_time":{"sum":"1"}},"example":{"query":sql}}]}
            (cwd/"digest").write_text(json.dumps(digest))
            public=json.loads(subprocess.check_output([java,"-jar",str(jar),"workload","--digest","digest",
                "--soar-rewrite","delimiter","--client-delimiter",term,"--include-sql","--private-report","private",
                "--format","json"],cwd=d,text=True,timeout=30))
            item=public["items"][0]
            preview=json.loads((cwd/"private").read_text())["items"][0]["_private"]["candidateSql"]
            if preview!=[upstream] or upstream!=sql+term or item["verification"]["reasonCode"]!="OFFLINE_MODE":
                raise ValueError((sql,upstream,preview))
            if "not_a_terminator" in json.dumps(public):raise ValueError("literal in public report")
            rows.append(dict(input=sql,delimiter=term,fixed=upstream,privateCandidate=preview[0]))
    return dict(commit=COMMIT,binarySha256=BINARY,jarSha256=sha(jar),controls=rows)


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("binary",type=Path);p.add_argument("jar",type=Path)
    p.add_argument("--java",default="java");print(json.dumps(compare(**vars(p.parse_args())),indent=2))
