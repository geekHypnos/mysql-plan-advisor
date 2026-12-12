"""Recheck I20 without starting a server: distinguish declared DDL from archived 1061."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path
from oracle_rewrites import BINARY, sha
from verify_fixed_projection import ROOT

HERE=Path(__file__).resolve().parent
BATCHES=[
    ["CREATE TABLE probe_t(id INT PRIMARY KEY, state INT NOT NULL, INDEX ix(state))",
     "ALTER TABLE probe_t ADD INDEX ix(id)"],
    ["CREATE TABLE replay_names (a INT PRIMARY KEY,b INT,KEY idx_b(b))",
     "CREATE INDEX idx_also_b ON replay_names(b)", "DROP INDEX idx_b ON replay_names",
     "ALTER TABLE replay_names ADD INDEX idx_b(a)",
     "ALTER TABLE replay_names RENAME INDEX idx_also_b TO idx_new",
     "CREATE INDEX IDX_NEW ON replay_names(a)"]]
REASONS=["DECLARED_TABLE","INDEX_ADDED","INDEX_DROPPED","INDEX_ADDED","INDEX_RENAMED","DUPLICATE_INDEX_NAME"]


def archived(version):
    base=HERE/"dual-mysql"
    errors=base/f"{version}-build-errors.json"
    names=base/f"{version}-index-names.json"
    e=json.loads(errors.read_bytes()); n=json.loads(names.read_bytes())
    if version not in ("8.0.20","8.0.44") or e["mysql"]!=version or n["mysql"]!=version or e["fixedSoarSha256"]!=BINARY:
        raise ValueError("unknown archive")
    hit,=[r for r in e["cases"] if r["fixedCode"]=="IDX.001"]
    local=hit["local"]
    if not (hit["fixedSeverity"]=="L2" and hit["cleanup"]=="REMOVED" and local["statementIndex"]==1
            and local["basis"]=="DISPOSABLE_MYSQL_DDL_EXECUTION" and local["observedServerError"] is True
            and (local["code"],local["severity"],local["mysqlErrno"],local["sqlState"],local["reasonCode"])==
                ("IDX.001","L2",1061,"42000","DUPLICATE_INDEX_NAME") and n["workloadExecutedDdl"] is False
            and n["nameOccupied"] is True and n["differentNameSameColumnsFlagged"] is False
            and n["conditionalSteps"]==REASONS and n["correspondingMysqlErrno"]==1061):
        raise ValueError("unexpected historic evidence")
    return {p.name:sha(p) for p in (errors,names)}


def check_history(history,idx):
    ddl=BATCHES[idx]
    reasons=REASONS if idx else [REASONS[0],REASONS[-1]]
    if history["executed"] is not False or history["basis"]!="DECLARED_DDL_IF_PRIOR_STEPS_SUCCEED":
        raise ValueError("not a conditional prediction")
    rows=history["steps"]
    if [s["reasonCode"] for s in rows]!=reasons or [s["statementIndex"] for s in rows]!=list(range(len(ddl))):
        raise ValueError("incorrect ordered name transitions")
    hit=rows[-1]; loc=hit["location"]; span=loc["span"]; i=len(ddl)-1
    name=("ix","IDX_NEW")[idx]
    if not (loc["source"]=="ordered-ddl" and loc["statementIndex"]==i and
            0<=span["start"]<span["end"]<=len(ddl[i]) and ddl[i][span["start"]:span["end"]]==name
            and hit["table"]==("probe_t","replay_names")[idx]
            and hit["upstreamCode"]=="IDX.001" and hit["upstreamLevel"]=="L2"
            and hit["correspondingMysqlErrno"]==1061 and not hit.get("observedServerError")
            and all("correspondingMysqlErrno" not in r for r in rows[:-1])):
        raise ValueError("incorrect conditional collision evidence")


def verify(jar,java):
    h=sha(jar)
    archives={v:archived(v) for v in ("8.0.20","8.0.44")}
    histories=[]
    with tempfile.TemporaryDirectory() as work:
        p=Path(work)/"ddl.json"
        for i,ddl in enumerate(BATCHES):
            p.write_text(json.dumps(ddl))
            raw=subprocess.check_output([java,"-jar",str(jar.resolve()),"workload","--format","json",
                "--digest",str(ROOT/"src/test/resources/workload/json.fixture.json"),"--ordered-ddl",str(p)],
                cwd=work,timeout=30)
            history=json.loads(raw)["orderedDdl"]["indexNameHistory"]
            check_history(history,i)
            histories.append(history)
    if sha(jar)!=h:raise ValueError("build changed")
    return dict(mode="OFFLINE_CONDITIONAL_INDEX_NAME_REPLAY",testedJarSha256=h,archives=archives,histories=histories)


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("jar",type=Path);p.add_argument("--java",default="java")
    print(json.dumps(verify(**vars(p.parse_args())),indent=2))
