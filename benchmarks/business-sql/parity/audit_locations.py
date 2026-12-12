"""Compare non-global upstream byte offsets to local SQL spans only on coordinate-compatible inputs."""
import argparse
import csv
import json
import sys
import tarfile
from pathlib import Path
from oracle import COMMIT, SHA256, extract, sha

def classify(sql, offset, spans):
    # No guessed byte/UTF-16 conversion or mapping across stripped comments/leading whitespace.
    if not sql.isascii() or sql.strip()!=sql or any(x in sql for x in ("/*","--","#")):
        return "COORDINATE_MAPPING_REQUIRED"
    if not 0<offset<len(sql):raise ValueError("invalid nonzero upstream offset")
    if any(not 0<=start<end<=len(sql) for start,end in spans):raise ValueError("invalid local SQL span")
    if any(start==offset for start,end in spans):return "SAME_START"
    if any(start<offset<end for start,end in spans):return "INSIDE_LOCAL_SPAN"
    return "OUTSIDE_LOCAL_SPANS" if spans else "NO_EXAMPLE_SPAN"

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("archive",type=Path);p.add_argument("evidence",type=Path);args=p.parse_args()
    report=json.loads(args.evidence.read_text())
    if report["commit"]!=COMMIT or report["workloadPolicy"]!="SOAR-c12ae96":raise ValueError("wrong evidence")
    with tarfile.open(args.archive) as t:source=t.extractfile(f"soar-{COMMIT}/advisor/heuristic_test.go").read()
    if sha(source)!=SHA256:raise ValueError("wrong fixtures")
    cases=extract(source.decode())[0]
    w=csv.writer(sys.stdout,lineterminator="\n")
    w.writerow(["fixtureId","rule","fixedByteOffset","localUtf16Spans","comparison"])
    for c,r in zip(cases,report["fixtures"],strict=True):
        if not r["comparable"] or r["inputSha256"]!=sha(c.sql.encode()):raise ValueError("fixture mismatch")
        for f in r["upstream"][0]["rules"]:
            if f["id"]=="OK" or not f["position"]:continue  # zero is not proof of an exact anchor
            spans=sorted(set((s["span"]["start"],s["span"]["end"]) for v in r["workload"] if v["code"]==f["id"]
                           for s in v["locations"] if s.get("source")=="example.query" and "span" in s))
            w.writerow([r["fixtureId"],f["id"],f["position"],"|".join(f"{a}:{b}" for a,b in spans),classify(c.sql,f["position"],spans)])
if __name__=="__main__":main()
