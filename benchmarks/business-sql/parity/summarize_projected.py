"""Sanitize successful SoarParityIT outputs; no input SQL, example, connection or timing."""
import json
import sys
from pathlib import Path


def summarize(version, run):
    if version not in ("8.0.20", "8.0.44"):
        raise ValueError("unknown fixture")
    result={}
    for kind in ("int", "text"):
        rows=[]
        for step in (1,2,3):
            probe=json.loads((run/f"projected-{kind}-{step}.json").read_text())["orderedDdl"]["indexProbe"]
            cs=probe["candidates"]
            expected=step!=2
            if not (probe["executed"] is False and probe["basis"]=="CONDITIONAL_DECLARED_SCHEMA"
                    and probe["afterStatement"]==step and len(cs)==int(expected)
                    and probe["reasonCode"]==("CANDIDATE_GENERATED" if expected else "NO_NEW_CANDIDATE")):
                raise ValueError("unexpected projection result")
            if expected and (cs[0]["columns"]!=["state"] or cs[0]["prefixLengths"]!=({"state":191} if kind=="text" else {})):
                raise ValueError("unexpected real-dictionary candidate")
            rows.append({"afterStatement":step,"candidateCount":len(cs),"prefixLengths":cs[0]["prefixLengths"] if cs else {}})
        result[kind]=rows
    return {"mysql":version,"oracle":"SDK against physical DDL at the same step, not SOAR", "checkpoints":result}


if __name__=="__main__":
    print(json.dumps(summarize(sys.argv[1],Path(sys.argv[2])),indent=2))
