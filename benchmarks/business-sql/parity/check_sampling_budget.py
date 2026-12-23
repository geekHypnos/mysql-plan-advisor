"""I11/P17: join the two real CLI reports by row budget and threshold, not run order."""
import json
from pathlib import Path
import sys
from check_unique_sampling import audit as check_unique
from oracle_rewrites import sha


def require(ok, context):
    if not ok:
        raise ValueError(context)


def audit(budget, reference, version, build, *, soar_build="historical"):
    check_unique(reference, version, soar_build=soar_build)
    for report in (budget, reference):
        require((report["jarSha256"], report["mysql"]) == (build, version), "mixed run")
    cases = {(4, 50), (4, 51), (5, 50), (5, 51)}
    fixed = {(r["maxTotalRows"], r["minimum"]): r for r in reference["fixedRowBudget"]}
    require(len(reference["fixedRowBudget"]) == 4 and fixed.keys() == cases, "fixed controls")
    expected = {(cap, 8, n, True) for cap, n in cases} | {(8, 4, 49, False), (4, 8, 51, False)}
    for row in budget["configuredSampling"]:
        config = row["config"]
        cap, n = config["max-total-rows"], config["min-cardinality"]
        requested, compat = row["requestedRows"], row["fixedOverBudget"]
        key = cap, requested, n, compat
        require(key in expected, key)
        expected.remove(key)
        limit = min(cap, requested)
        four, five = row["fourRows"], row["fiveRows"]
        for sample in (four, five):
            require((sample["minDistinctPercent"], sample["maxRowsPerTable"], sample["rowGuardRequests"]) ==
                    (n, limit, 1), key)
        require(not four["fixedPolicyAssumptions"] and four["aggregateRequests"] == 1, key)
        require({c["column"]:(c["distinctNonNull"], c["rows"], c["percent"]) for c in four["counts"]} ==
                {"a":(2, 4, 50), "b":(4, 4, 100)}, key)
        require(four["rankedAdvice"]["tables"][0]["actions"][0]["columns"] ==
                (["b", "a"] if n <= 50 else ["b"]), key)
        require(row["serverFiveRowGuards"] == 1 and
                row["serverFiveRowAggregates"] == five["aggregateRequests"] == int(limit == 5), key)
        require(five["counts"] == ([dict(table="over_budget", column="a", distinctNonNull=3, rows=5,
                                         percent=60)] if limit == 5 else []), key)
        assume = compat and limit == 4
        require(five["fixedPolicyAssumptions"] == ([dict(table="over_budget", column="a", rankingPercent=50,
                basis="SOAR_C12AE96_OVER_MAX_TOTAL_ROWS", measured=False)] if assume else []), key)
        tables = five["rankedAdvice"]["tables"]
        require(len(tables) == int(not assume or n <= 50), key)
        if tables:
            action, = tables[0]["actions"]
            require(tables[0]["table"] == "fixture.over_budget" and action["columns"] == ["a"]
                    and action["executed"] is False and action["type"] == "ADD_INDEX", key)
        if compat:
            upstream = fixed[cap, n]
            require(upstream["rows"] == 5 and upstream["suggested"] is bool(tables), key)
            require(upstream.get("displayPercent") == ((50 if assume else 60) if tables else None), key)
    require(not expected, expected)


if __name__ == "__main__":
    root, jar = map(Path, sys.argv[1:])
    for mysql in ("8.0.20", "8.0.44"):
        def read(kind):
            return json.loads((root / f"{mysql}-{kind}.json").read_text())
        audit(read("index-budget"), read("unique-sampling"), mysql, sha(jar))
        print(mysql, "4 pinned threshold comparisons and 2 local controls OK")
