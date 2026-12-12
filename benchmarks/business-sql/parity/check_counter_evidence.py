"""Verify statement-level measurements, unavailable counters and the live P12 catalog race."""
import json
from pathlib import Path
import sys

from check_live_dispatch import check_measurement
from check_live_indexes import VERSIONS, require
from oracle_rewrites import sha


def counters(m, denied):
    require(m["counterSource"] == "performance_schema.events_statements_history"
            and m["counterScope"] == "STATEMENT", "wrong measurement source")
    require(m["metrics"] == {
        "rowsExamined": {"column": "ROWS_EXAMINED", "sourceUnit": "rows", "unit": "rows/statement"},
        "serverMs": {"column": "TIMER_WAIT", "sourceUnit": "ps", "unit": "ms/statement"}}, "metric units")
    require(m["pairOrder"] == "ALTERNATING_OPTIMIZED_FIRST" and m["warmupPairs"] == 1
            and m["measuredPairs"] == 8 and m["equalResults"] is True, "measurement shape")
    if denied:
        require(m["measuredSpeedup"] is None and m["changeAfterMinusBefore"] == {
            key: None for key in ("serverMs", "serverMsPct", "rowsExamined", "rowsExaminedPct")}, "unsupported benefit")
    else:
        check_measurement(m)
    for side in ("before", "after"):
        sample = m[side]
        count = 0 if denied else 8
        require(sample["counters"] == dict(status="UNAVAILABLE" if denied else "COMPLETE",
                rowsExaminedSamples=count, serverMsSamples=count,
                reasons=["COUNTERS_PERMISSION_DENIED"] if denied else []), side)
        if denied:
            require(sample["rowsExaminedMedian"] is None and sample["serverMsMedian"] is None
                    and sample["accessPlan"] and sample["rounds"] == [dict(rowsExamined=None, serverMs=None,
                    reasonCode="COUNTERS_PERMISSION_DENIED")] * 8, "substituted missing counter")


def audit(doc, version, build):
    require((doc["mysql"], doc["jarSha256"]) == (version, build), version)
    for route in ("year", "or2in"):
        for denied in (False, True):
            case = doc[route]["denied" if denied else "enabled"]
            counters(case["measurement"], denied)
            require(case["coverage"]["resultCompared"] == 1
                    and case["coverage"]["equalWithCompleteCounters"] == int(not denied), "coverage")
            require(case["verification"]["reasonCode"] == ("INCOMPLETE_COUNTERS" if denied else "MEASURED"), route)
        require(doc[route]["enabled"]["measurement"]["before"]["accessPlan"] ==
                doc[route]["denied"]["measurement"]["before"]["accessPlan"], route)
    public = doc["publicYear"]
    counters(public["measurement"], False)
    require(public["measurement"]["resultGroups"] == 74 and public["fixtureRows"] == 300004, version)
    for side in ("before", "after"):
        require(public["independent"][side]["rowsExamined"] == public["measurement"][side]["rowsExaminedMedian"], side)
    check_race(doc["catalogChange"])


def check_race(race):
    page = race["page"]
    require(race["exitCode"] == 1 and race["observedMysqlErrno"] == 1146 and page["executedDdl"] is False, "race")
    require(page["hasReadErrors"] and page["reasonCode"] == "PARTIAL"
            and page["failedTableCount"] == page["completeTableCount"] == 1
            and page["inspectedTableCount"] == 2 and page["nextAfter"] == "bb_stable", "page counts")
    first, second = page["tables"]
    require(first["upstreamCode"] == "ERR.003" and first["reasonCode"] == "INDEX_READ_FAILED"
            and second["reasonCode"] == "COMPLETE" and second["overlaps"][0]["shorter"] == "ix_a", "table attribution")


if __name__ == "__main__":
    folder, jar = map(Path, sys.argv[1:])
    for version in VERSIONS:
        audit(json.loads((folder / (version + ".json")).read_text()), version, sha(jar))
        print(version, "YEAR + or2in with/without counters; public YEAR; ERR.003: OK")
