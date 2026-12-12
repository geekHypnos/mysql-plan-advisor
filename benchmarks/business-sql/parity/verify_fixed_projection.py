"""Replay the same fixed-binary IT checkpoints via the packaged CLI; never open a database."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[3]
SOAR = "a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c"


def checkpoint(row,i):
    # Compare the raw, redacted fixed-CLI statement, not just its summary flag.
    expected=i in (0,2)
    ddl="ALTER TABLE `fixture`.`probe_t` add index `idx_state` (`state`) ;"
    if (i not in range(3) or type(row["afterStatement"]) is not int or row["afterStatement"]!=i or
        row["unexpectedIndexAdvice"] is not False or row["upstreamCandidate"] is not expected or
        [s.strip() for s in row["upstreamIndexCases"]] != ([ddl] if expected else [])):
        raise ValueError("upstream checkpoint mismatch")
    return expected


def verify(raw, jar, java):
    oracle = json.loads(raw.read_bytes())
    if oracle["soarSha256"] != SOAR or oracle["mysql"] not in ("8.0.20", "8.0.44"):
        raise ValueError("unrecognized oracle")
    jar_hash=hashlib.sha256(jar.read_bytes()).hexdigest()
    results = []
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        ddl = ["CREATE TABLE probe_t(id INT PRIMARY KEY, state INT NOT NULL)",
               "ALTER TABLE probe_t ADD INDEX idx_state(state)", "DROP INDEX idx_state ON probe_t"]
        (d/"ddl.json").write_text(json.dumps(ddl))
        for i, row in enumerate(oracle["steps"]):
            present=checkpoint(row,i)
            (d/"probe.json").write_text(json.dumps({"afterStatement":i,"query":"SELECT id FROM probe_t WHERE state=117"}))
            p = subprocess.run([java,"-jar",str(jar.resolve()),"workload","--format","json",
                "--digest",str(ROOT/"src/test/resources/workload/json.fixture.json"),
                "--ordered-ddl",str(d/"ddl.json"),"--ordered-index-probe",str(d/"probe.json")],
                cwd=d,capture_output=True,check=True,timeout=30)
            item=json.loads(p.stdout)["orderedDdl"]["indexProbe"]
            keys=[(k["table"],k["columns"],k["prefixLengths"]) for k in item["candidates"]]
            expected = [("probe_t",["state"],{})] if present else []
            reason="CANDIDATE_GENERATED" if present else "NO_NEW_CANDIDATE"
            if item["reasonCode"]!=reason or item["afterStatement"]!=i or item["executed"] is not False or keys!=expected:
                raise ValueError("packaged CLI differs at checkpoint "+str(i))
            results.append({"afterStatement":i,"upstreamAddIndex":row["upstreamCandidate"],
                            "executed":item["executed"],"cliReason":item["reasonCode"],"columns":keys[0][1] if keys else []})
    if len(results)!=3 or [r["upstreamAddIndex"] for r in results]!=[True,False,True]:
        raise ValueError("missing upstream transitions")
    if hashlib.sha256(jar.read_bytes()).hexdigest()!=jar_hash:raise ValueError("JAR changed during replay")
    return {"mode":"OFFLINE_REPLAY_OF_ARCHIVED_MYSQL_OBSERVATION","mysql":oracle["mysql"],"upstreamBinarySha256":SOAR,
            "upstreamObservationSha256":hashlib.sha256(raw.read_bytes()).hexdigest(),
            "testedJarSha256":jar_hash,"steps":results}

if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("comparison",type=Path);p.add_argument("jar",type=Path)
    p.add_argument("--java",default="java");a=p.parse_args()
    print(json.dumps(verify(a.comparison,a.jar,a.java),indent=2))
