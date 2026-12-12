"""Emit only aggregate, fixture-checked facts from a successful SoarParityIT run."""
import json
import sys
from pathlib import Path


def extract(version, run):
    if version not in ("8.0.20", "8.0.44"):
        raise ValueError("unexpected fixture")
    items=json.loads((run/"public.json").read_text())["items"]
    collision, = [f for f in items[4]["findings"] if f["code"] == "IDX.001"]
    history=json.loads((run/"history-report.json").read_text())["orderedDdl"]["indexNameHistory"]
    expected=["DECLARED_TABLE","INDEX_ADDED","INDEX_DROPPED","INDEX_ADDED","INDEX_RENAMED","DUPLICATE_INDEX_NAME"]
    if not (collision["reasonCode"] == "EXISTING_INDEX_NAME" and collision["executedDdl"] is False
            and collision["correspondingMysqlErrno"] == 1061 and items[5]["verification"]["reasonCode"] == "METADATA_ONLY"
            and all(f["code"] != "IDX.001" for f in items[5]["findings"])
            and [r["reasonCode"] for r in history["steps"]] == expected and history["executed"] is False
            and history["steps"][-1]["correspondingMysqlErrno"] == 1061):
        raise ValueError("unexpected synthetic observations")
    return {"mysql":version, "nameOccupied":True, "differentNameSameColumnsFlagged":False,
            "workloadExecutedDdl":False, "conditionalSteps":expected, "correspondingMysqlErrno":1061}


if __name__ == "__main__":
    print(json.dumps(extract(sys.argv[1],Path(sys.argv[2])),indent=2))
