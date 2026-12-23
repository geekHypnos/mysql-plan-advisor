"""Join P01-P19 replay controls to observed workload output. Not a release verdict."""
from collections import defaultdict
import json
from pathlib import Path
import sys
from statistics import median
from math import isclose

from check_live_indexes import require, VERSIONS
from oracle_rewrites import BUILDS, sha

HERE = Path(__file__).resolve().parent
# Each evidence type stays explicit. For example, a filtered catalog page does not prove ERR.003.
SOURCES = {
    **{i: ("planScreenReplay", "plan-dispatch:cases") for i in range(1, 6)},
    6: ("glossaryReplay", "plan-dispatch:cases"),
    7: ("sessionReplay", "plan-dispatch:observed"),
    8: ("sessionReplay", "plan-dispatch:observed"),
    9: ("parserDispatchReplay", None),
    10: ("scratchErrorReplay", "observations:buildErrors"),
    11: ("explainFailureReplay", "plan-dispatch:explainErrors"),
    12: ("indexInventoryReplay", "plan-dispatch:visiblePage (ERR.003 only via transcript)"),
    13: ("ownedObservationReplay", "observations:profiling"),
    14: ("ownedObservationReplay", "catalog:trace"),
    15: ("ignoreBlacklistReplay", None),
    16: ("conflictReplay", None),
    17: ("ddlPolicyReplay", "plan-dispatch:settings (plan options only)"),
    18: ("stepOrderReplay", None),
    19: ("directGroupReplay", "observations:groupPreview (fixture admin checks empty input)"),
}


def check_screen(case):
    name = case["id"]
    enabled = name != "default"
    session = enabled and name != "disabled"
    join = name == "join"
    expected = ["JSON"] + ["TRADITIONAL"] * enabled + ["WARNINGS", "COST"] * session
    require(case["observed"] == expected, (name, "statement budget"))
    if not enabled:
        require("jsonPlanScreen" not in case and "traditionalPlan" not in case, name)
        return
    options = case["settings"]
    tab = case["traditionalPlan"]
    require(tab["reasonCode"] == "CAPTURED" and tab["upstreamCode"] == "EXP.000", name)
    require(("session" in tab) == session, name)
    if session:
        observed = tab["session"]
        require(observed["lastQueryCostUnit"] == "cost units" and observed["lastQueryCost"] > 0, name)
        require(not observed["unavailable"] and {"code": 1003} in observed["warnings"], name)
    require(case["jsonPlanScreen"]["selectTypeReason"] == "SELECT_TYPE_UNAVAILABLE", name)
    for kind, screen, rows in (("traditionalPlan", tab, tab["rows"]),
                               ("originalPlan", case["jsonPlanScreen"], case["originalPlan"])):
        paths = [row["path"] for row in rows]
        require(len(paths) == (2 if join else 1) and len(set(paths)) == len(paths), name)
        actual = defaultdict(list)
        for hit in screen["findings"]:
            loc, = hit["locations"]
            require(loc["source"] == kind, name)
            actual[hit["code"]].append(loc["path"])
            if hit["code"] == "ESTIMATED_ROWS":
                require((loc["value"], loc["unit"]) == (4, "rows/scan"), name)
            if hit["code"] == "HIGH_QUERY_COST":
                require((loc["value"], loc["unit"]) == (tab["session"]["lastQueryCost"], "cost units"), name)
        expected = {"NO_REF": [paths[-1]]}
        if name != "disabled":
            expected.update(ACCESS_TYPE=paths, HIGH_FILTERED=[paths[-1]])
            if kind == "traditionalPlan":
                expected["SELECT_TYPE"] = paths
                if tab["session"]["lastQueryCost"] > options["max-query-cost"]:
                    expected["HIGH_QUERY_COST"] = ["session.lastQueryCost"]
            if options["explain-max-rows"] <= 4:
                expected["ESTIMATED_ROWS"] = paths
        require(actual == expected, (name, kind, actual))
        all_term, = [r for r in screen["explanations"] if r["term"] == "ALL"]
        require(all_term["highlighted"] is (name != "disabled") and all_term["paths"] == paths, name)


def check_measurement(m):
    require(m["equalResults"] is True and m["measuredPairs"] == 8 and m["warmupPairs"] == 1, "pairs")
    for side in ("before", "after"):
        record = m[side]
        require(len(record["rounds"]) == 8 and record["accessPlan"], side)
        for node in record["accessPlan"]:
            require(node["path"].startswith("root/") and node["access"], side)
        for metric in ("rowsExamined", "serverMs"):
            values = [r[metric] for r in record["rounds"]]
            require(all(v is not None and v > 0 for v in values), (side, metric))
            require(isclose(median(values), record[metric + "Median"]), (side, metric))
    for metric in ("rowsExamined", "serverMs"):
        before, after = (m[k][metric + "Median"] for k in ("before", "after"))
        require(isclose(m["changeAfterMinusBefore"][metric], after - before, abs_tol=1e-10), metric)
    require(isclose(m["measuredSpeedup"], m["before"]["serverMsMedian"] / m["after"]["serverMsMedian"]), "speedup")


def check_server(folder, version, build):
    check_plans(folder, version, build)
    data=json.loads((folder/f"{version}-observations.json").read_text())
    require((data["mysql"],data["jarSha256"])==(version,build),version)
    check_observations(data,version,"historical")


def check_plans(folder, version, build):
    def read(name):
        data = json.loads((folder / f"{version}-{name}.json").read_text())
        require((data["mysql"], data["jarSha256"]) == (version, build), name)
        return data

    doc = read("plan-dispatch")
    cases = doc["cases"]
    require([r["id"] for r in cases] == ["default", "boundary", "above", "below", "disabled", "join"], version)
    require([r["settings"]["explain-max-rows"] for r in cases[1:5]] == [4, 5, 3, 0], version)
    require(cases[2]["settings"]["max-query-cost"] == cases[2]["traditionalPlan"]["session"]["lastQueryCost"], version)
    for case in cases:
        check_screen(case)
    require([(r["upstreamCode"], r["reasonCode"], r["mysqlErrno"]) for r in doc["explainErrors"]] == [
        ("ERR.002", "EXPLAIN_PERMISSION_DENIED", 1142), ("ERR.002", "EXPLAIN_SERVER_REJECTED", 1054)], version)
    page = doc["visiblePage"]
    require(page["scope"] == "VISIBLE_BASE_TABLES_PAGE" and page["reasonCode"] == "PARTIAL"
            and page["failedTableCount"] == 0 and page["partialTableCount"] == page["completeTableCount"] == 1
            and page["executedDdl"] is False and "ERR.003" not in str(page), version)
    trace = read("catalog")["trace"]
    require(trace["upstreamCode"] == "TRA.001" and trace["reasonCode"] == "CAPTURED"
            and trace["complete"] and trace["missingBytes"] == 0, version)


def check_observations(data,version,soar_build):
    require(data["collation"]["mysqlErrno"] == 1267 and data["collation"]["upstreamCode"] == "ERR.002", version)
    require(data["measurement"]["resultGroups"] == 2 and data["explicit"]["resultRows"] == 3, version)
    require(data["explicit"]["counterSource"] == "performance_schema.events_statements_history", version)
    check_measurement(data["measurement"])
    check_measurement(data["explicit"])
    require([r["side"] for r in data["independent"]] == ["before", "after"], version)
    for r in data["independent"]:
        require(r["rowsExamined"] == data["measurement"][r["side"]]["rowsExaminedMedian"] and r["serverMs"] > 0, version)
    profile = data["profiling"]
    require(profile["upstreamCode"] == "PRO.001" and profile["reasonCode"] == "CAPTURED"
            and profile["source"] == "originalWarmup" and profile["stages"]
            and all(s["seconds"] >= 0 and s["stage"] for s in profile["stages"]), version)
    require(data["groupPreview"]["executable"] is False
            and data["groupPreview"]["reasonCode"] == "SEMANTICS_CHANGE_PREVIEW", version)
    errors = data["buildErrors"]
    require(errors["fixedSoarSha256"] == BUILDS[soar_build] and errors["mysql"] == version, version)
    require([r["local"]["mysqlErrno"] for r in errors["cases"]] == [1824, 1061, 1064], version)
    for row in errors["cases"]:
        code, level = ("IDX.001", "L2") if row["local"]["mysqlErrno"] == 1061 else ("ERR.001", "L0")
        require(row["cleanup"] == "REMOVED" and row["fixedCode"] == row["local"]["code"] == code
                and row["fixedSeverity"] == row["local"]["severity"] == level
                and row["local"]["observedServerError"] is True, version)
    syntax = errors["cases"][-1]
    require(syntax["fixedOfflineCode"] == "ERR.000" and syntax["fixedOnlineContainsParserCode"] is False, version)


def audit(folder, build):
    root = folder / "ledger" if (folder / "ledger").is_dir() else HERE
    replay = json.loads((root / "acceptance-balance.json").read_text())
    rows = json.loads((root / "release-rows.json").read_text())
    require(rows["jarSha256"] == replay["jarSha256"] == build, "different build")
    for version in VERSIONS:
        check_server(folder, version, build)
    result = {}
    race = all("catalogChange" in json.loads((folder / f"{v}-plan-dispatch.json").read_text()) for v in VERSIONS)
    if race:
        from check_counter_evidence import check_race
        for v in VERSIONS:
            check_race(json.loads((folder / f"{v}-plan-dispatch.json").read_text())["catalogChange"])
    for row in rows["rows"]:
        if row["category"] != "dispatch":
            continue
        key = row["key"]
        name, live = SOURCES[int(key[1:])]
        if key == "P12" and race:
            live = "plan-dispatch:visiblePage + catalogChange (real 1146 after fixture admin rename, in-process CLI)"
        require(replay[name]["jarSha256"] == build and row["entry"] == "workload" and key not in result, key)
        result[key] = dict(replay=name, dualMysql=live, criterion=row["criterion"])
    require(set(result) == {f"P{i:02}" for i in range(1, 20)}, "missing dispatch route")
    return {"jarSha256": build, "evidence": result}


if __name__ == "__main__":
    folder, jar = map(Path, sys.argv[1:])
    print(json.dumps(audit(folder, sha(jar)), ensure_ascii=False, indent=2))
