"""Validate all synthetic trials and emit only control metrics, never the private workload, diagnostics or profiles."""
import argparse
import hashlib
import json
from collections import Counter
import subprocess
import importlib.util
import math
from pathlib import Path
from statistics import median
import xml.etree.ElementTree as ET


# Reuse the original round, order, equality, permission and admission checks.
_spec = importlib.util.spec_from_file_location("auto_collect", Path(__file__).resolve().parents[1] / "auto-optimize/collect.py")
auto = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(auto)

TARGET = Path("target")
JAR = TARGET / "mysql-plan-advisor-0.1-SNAPSHOT.jar"
SERVERS = ("8.0.20", "8.0.44", "8.4.4")


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def measure(side):
    require(len(side["rounds"]) == 8 and len(side["accessPlan"]) == 1, "missing rounds or plan")
    node = side["accessPlan"][0]
    require(node["path"] == "root/table" and node["index"] == "ix_created_at" and
            node["access"] in ("index", "range", "ref"), "unexpected plan; review locally")
    result = dict(access=node["access"], index=node["index"], path=node["path"])
    for metric in ("rowsExamined", "serverMs"):
        values = [r[metric] for r in side["rounds"]]
        require(all(type(x) in (int, float) and math.isfinite(x) and x >= 0 for x in values), metric)
        require(math.isclose(median(values), side[metric + "Median"]), "median mismatch")
        result[metric + "Median"] = median(values)
    return result


def control(version, jar):
    root = TARGET / "auto-optimize" / version
    info, _, cases, _, verdicts = auto.collect_trials(version, jar)
    require(len(cases) == 23 and len(verdicts) == 16, "partial trial set")
    for name in verdicts:
        opt = cases[name]
        require(opt["baseline"]["accessPlan"] and all(c["accessPlan"] for c in opt["candidates"]),
                "incomplete plans: " + name)
    negatives = {k: v["decision"]["reasonCode"] for k, v in cases.items() if k not in verdicts}
    checks = dict(syntheticControls=len(cases), measured=len(verdicts), verdicts=dict(Counter(verdicts.values())),
                  unavailable=negatives, safety=["RESULT_MISMATCH", "ORDER_DIFFERENCE", "TIMEOUT", "TEMPORARY_SHADOW"])
    if version in SERVERS[:2]:
        index = auto.index_cases(auto.read(root / "index-experiment.json"), version, jar)
        auto.check_alias_proposals(index, version, jar)
        checks["indexTrials"] = len(index)
    else:
        checks["indexTrials"] = "NOT_ASSESSED"
    require(info["version"] == version and info["jar"] == jar and info["rows"] == 12000, "stale build")
    require(info["dataSha256"] == "b994c50b49cd4d9fd2c26b48b230184f3afc9baef3d45daf33f546a883117138",
            "fixture changed")
    trial = cases["date"]
    candidate, = trial["candidates"]
    require(candidate["equalResults"] is True and candidate["status"] == "COMPARED" and
            candidate["edits"][0]["rule"] == "DATE_EQ_TO_RANGE", "wrong control")
    status = trial["decision"]["status"]
    require(status in ("RECOMMENDED", "NO_GAIN"), "unexpected decision")
    return checks, dict(before=measure(trial["baseline"]), after=measure(candidate), equalResults=True,
                pairedRounds=8, decision=status)


def cli_control(version):
    """Only export stable result codes and coordinates, never SQL, stderr or fixture credentials."""
    folder = TARGET / "release-evidence" / version

    def current(name):
        path = folder / name
        require(path.stat().st_mtime_ns >= JAR.stat().st_mtime_ns, "stale " + name)
        return path.read_text()

    exits = {cmd: int(current(cmd + ".exit")) for cmd in ("inspect", "analyze", "verify", "timeout")}
    require(exits == dict(inspect=0, analyze=0, verify=0, timeout=1), "CLI exits")
    require(not current("timeout.json") and "超时" in current("timeout.stderr"), "missing timeout evidence")
    sql = current("query.sql")
    for cmd in ("inspect", "analyze"):
        data = json.loads(current(cmd + ".json"))
        hit, = [f for f in data["findings"] if f["code"] == "NON_SARGABLE_PREDICATE"]
        pred, = [e for e in hit["evidence"] if e["metric"] == "predicate"]
        span = pred["span"]
        require(span == {"start": 26, "end": 44} and
                sql[span["start"]:span["end"]] == pred["value"] == "YEAR(created)=1900", "predicate offset")
        require(len(data["rewriteCandidates"]) == int(cmd == "analyze"), "unexpected rewrite count")
    data = json.loads(current("verify.json"))
    root = data["plan"]["root"]
    hit, = [f for f in data["findings"] if f["code"] == "ESTIMATE_ACTUAL_DIVERGENCE"]
    values = {e["metric"]: e["value"] for e in hit["evidence"] if e["path"] == "root"}
    require(root["path"] == "root" and values["estimated_rows_per_loop"] == root["estimatedRowsPerLoop"]
            and values["actual_rows_per_loop"] == root["actualRowsPerLoop"] == 0
            and values["loops"] == root["loops"] == 1, "runtime evidence mismatch")
    return dict(exits=exits, predicateSpan=span, runtimePath="root",
                estimatedRowsPerLoop=root["estimatedRowsPerLoop"], actualRowsPerLoop=0, loops=1)


def public_sample(jar):
    # Run against this packaged JAR without replacing the frozen historical after.json.
    import sys
    raw = subprocess.run([sys.executable, str(auto.HERE / "freeze.py"), str(JAR), "--auto"],
                         check=True, capture_output=True, timeout=90).stdout
    result = json.loads(raw)
    require(result["jarSha256"] == jar, "wrong public sample build")
    original = auto.read(auto.HERE / "after.json")
    require({**original, "jarSha256": jar} == result, "public fingerprint regression")
    return dict(imported=result["imported"], seconds=result["seconds"], topCalls=result["topCalls"],
                reasons=result["optimizationCoverage"]["reasons"], weeklySavings=None)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--controls-only", action="store_true", help="explicitly omit the 8.4.4 compatibility gate")
    args = parser.parse_args()
    jar = hashlib.sha256(JAR.read_bytes()).hexdigest()
    suites = {}
    for xml in (TARGET / "failsafe-reports").glob("TEST-advisor.mysql.*IT.xml"):
        root = ET.parse(xml).getroot()
        name = root.attrib["name"]
        if args.controls_only and name in ("advisor.mysql.CompatibilityIT", "advisor.mysql.WorkloadIndexIT", "advisor.mysql.DualIndexIT", "advisor.mysql.AutomaticShapesIT"):
            continue
        require(xml.stat().st_mtime_ns >= JAR.stat().st_mtime_ns, "old XML " + name)
        require(all(int(root.attrib[k]) == 0 for k in ("errors", "failures", "skipped")), "failed " + name)
        suites[name] = int(root.attrib["tests"])
    # Freeze the 18 legacy identities: adding a suite must not mask a missing old one.
    legacy = "DmlPreviewParity YearRangeRewrite SelectEffects Analyze TemporaryShadow IndexExperiment RecursiveCommonIndex MetadataRewriteParity WorkloadRelease FixedAlwaysTrue VerifyRelease PinnedSoarVirtualOracle PlanDispatch IndexBudget Compatibility SoarParity AutoOptimize UniqueSamplingParity".split()
    expected = {f"advisor.mysql.{name}IT": {"Analyze":1, "YearRangeRewrite":1, "RecursiveCommonIndex":4}.get(name,2)
                for name in legacy}
    if args.controls_only:
        del expected["advisor.mysql.CompatibilityIT"]
    else:
        expected["advisor.mysql.WorkloadIndexIT"] = 3
        expected["advisor.mysql.DualIndexIT"] = 3
        expected["advisor.mysql.AutomaticShapesIT"] = 3
    require(suites == expected, "missing or changed integration suites")
    versions = SERVERS[:2] if args.controls_only else SERVERS
    results = {v: control(v, jar) for v in versions}
    print(json.dumps(dict(publicSample=public_sample(jar), jarSha256=jar, javaSourceSha256=auto.source_hash(JAR), integrationTests=sum(suites.values()),
                          legacyIntegrationTests=34 if args.controls_only else 36,
                          automaticShapesTests=0 if args.controls_only else 3,
                          dualIndexTests=0 if args.controls_only else 3,
                          indexMatrixTests=0 if args.controls_only else 3,
                          gates={v: r[0] for v, r in results.items()},
                          cli={v: cli_control(v) for v in versions},
                          compatibility844="NOT_ASSESSED" if args.controls_only else "PASSED",
                          syntheticDate={v: r[1] for v, r in results.items()}), indent=2))


if __name__ == "__main__":
    main()
