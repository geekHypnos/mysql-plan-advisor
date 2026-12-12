"""Extract only allowlisted aggregate observations from two synthetic integration reports."""
import argparse
import json
from pathlib import Path


def summarize(version, comparison, advice):
    if version not in ("8.0.20", "8.0.44"):
        raise ValueError("unexpected fixture version")
    item = comparison["items"][1]
    profile, measured = item["profiling"], item["measurement"]
    count = advice["items"][0]["indexSample"]["counts"][0]
    if not (profile["reasonCode"] == "CAPTURED" and profile["stages"]
            and measured["equalResults"] is True and measured["measuredPairs"] == 8
            and count["column"] == "flag" and count["rows"] == count["distinctNonNull"] == 2
            and count["percent"] == 100):
        raise ValueError("synthetic acceptance observations absent or unexpected")
    return {"fixtureMysql": version, "profiling": {"source": "originalWarmup",
            "stagesCaptured": len(profile["stages"]), "measuredPairs": 8, "equalResults": True},
            "indexSample": {k: count[k] for k in ("rows", "distinctNonNull", "percent")}}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("version", "comparison", "advice"):
        parser.add_argument(arg)
    args = parser.parse_args()
    print(json.dumps(summarize(args.version, json.loads(Path(args.comparison).read_text()),
                               json.loads(Path(args.advice).read_text())), indent=2))
