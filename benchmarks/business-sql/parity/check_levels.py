"""Check final rule levels against actual fixed CLI, including repeated local findings."""
import argparse
import json
from collections import Counter
from pathlib import Path

def audit(rows):
    ids=set()
    counts=Counter()
    for row in rows:
        key=row["fixtureId"]
        if key in ids or not row["comparable"] or len(row["upstream"])!=1:
            raise ValueError("invalid fixture: "+key)
        ids.add(key)
        rules={r["id"]:r for r in row["upstream"][0]["rules"] if r["id"]!="OK"}
        if set(rules)!={r["code"] for r in row["workload"]}:
            raise ValueError("code set mismatch: "+key)
        for f in row["workload"]:
            r=rules[f["code"]]
            if f.get("severity")!=r["level"]:
                raise ValueError(f"{key}: {f['code']} expected {r['level']}, observed {f.get('severity')}")
        counts["fixtures"]+=1
        counts["upstreamRules"]+=len(rules)
        counts["workloadFindings"]+=len(row["workload"])
        counts["upstreamNonzeroPositions"]+=sum(r["position"]!=0 for r in rules.values())
    return dict(counts)

if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("evidence",type=Path);args=p.parse_args()
    results=audit(json.loads(args.evidence.read_text())["fixtures"])
    if results.get("fixtures")!=349:raise ValueError("partial fixed corpus")
    print(json.dumps(results,sort_keys=True))
