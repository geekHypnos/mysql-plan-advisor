"""Generate a build-specific evidence index, not a count of equivalent behaviors."""
from collections import Counter
import csv
import json
from pathlib import Path
import sys

from check_live_dispatch import audit as dispatch
from check_live_indexes import VERSIONS, audit as indexes, require
from check_live_rewrites import audit as rewrites
from check_counter_evidence import audit as counters
from oracle_rewrites import ARCHIVE, BINARY, COMMIT, sha

HERE = Path(__file__).resolve().parent

# Paths name measured examples, not replacements for the original per-row exit criteria.
INDEX_EXAMPLES = {
    3: [101, 102, 103, 127], 4: list(range(104, 110)), 5: [110, 111, 112, 113, 130, *range(136, 145)],
    6: [114, 115, 116, *range(145, 164)], 7: [117, 118, 119, 123],
    8: [120, 121, 122, 128, 129], 9: list(range(131, 136)), 14: [102, 124, 125, 126, 127],
    19: [110, 130, 135],
}
INDEX_FILES = {
    6: ["recursive-index"], 10: ["observations:collation", "integration:TemporaryShadowIT"],
    11: ["index-budget:thresholds", "index-budget:unmeasured"], 12: ["unique-sampling"],
    13: ["index-budget:ddl"], 14: ["index-budget:installedByFixtureAdmin"],
    15: ["index-budget:installedByFixtureAdmin"], 16: ["index-budget:ddl"],
    17: ["catalog:schemaIndexReview"], 18: ["catalog:schemaIndexReview", "plan-dispatch:catalogChange"],
    20: ["catalog:nameHistory", "catalog:nameConflict"], 21: ["fixed-soar-virtual", "catalog:intCheckpoints",
                                                           "catalog:textCheckpoints", "observations:buildErrors"]
}


def read(path):
    return json.loads(path.read_text())


def check_repeat(report, build, root=HERE):
    require(report["jarSha256"] == build and report["commit"] == COMMIT, "wrong repeat build")
    files = {"acceptance-balance.json", "release-rows.json", "diagnostics.json", "rewrites.json"}
    files.update("balance-controls/" + p.name for p in (root / "balance-controls").glob("*.json"))
    require(len(files) == 18 and set(report["files"]) == files, "partial repeat")
    for name, pair in report["files"].items():
        require(len(pair) == 2 and pair[0] == pair[1] and len(pair[0]) == 64, name)
        if name not in ("diagnostics.json", "rewrites.json"):
            require(sha(root / name) == pair[0], name)


def classify_rewrites(fixtures, controls, effects):
    pending = {r["line"]: r for r in controls}
    require(len(pending) == len(controls) == 16, "incomplete residual controls")
    summary = {}
    for fixture in fixtures:
        line = fixture["line"]
        comparison = fixture["comparison"]
        if comparison == "NO_LOCAL_CANDIDATE":
            comparison = "UPSTREAM_" + fixture["upstreamVsInput"]
        if comparison in ("UPSTREAM_DIFFERENT", "DIFFERENT"):
            require(line in pending, f"missing residual {line}")
            row = pending.pop(line)
            require(row["inputSha256"] == fixture["inputSha256"] and
                    line in effects[row["rule"]]["ids"], f"wrong input {line}")
            comparison = row["outcome"]
        summary.setdefault(comparison, []).append(line)
    require(not pending, "unlinked residuals")
    return summary


def build_index(folder, build):
    root = folder / "ledger" if (folder / "ledger").is_dir() else HERE
    repeat = read(folder / "offline-repeat.json")
    check_repeat(repeat, build, root)
    if root != HERE:
        controls = repeat["diagnosticControls"]
        require(set(controls) == {"registry.json", "grammar.json", "isolated.json"}, "incomplete diagnostic repeat")
        for name, pair in controls.items():
            require(pair == [sha(folder / name)] * 2, name)
    ledger = read(root / "release-rows.json")
    balance = read(root / "acceptance-balance.json")
    integration = read(folder / "integration.json")
    require(ledger["commit"] == balance["commit"] == COMMIT, "wrong reference")
    for obj in (ledger, balance, integration):
        require(obj["jarSha256"] == build, "mixed builds")
    suites = integration["suites"]
    # Keep historical 15-suite releases auditable. New builds must include both full dual-version gates.
    expanded = {"advisor.mysql.AutoOptimizeIT", "advisor.mysql.IndexExperimentIT"}
    suite_names = {r["suite"] for r in suites}
    auto = bool(expanded & suite_names) or (folder / "auto-optimization.json").exists()
    if auto:
        require(expanded <= suite_names and all(r["tests"] == 2 for r in suites if r["suite"] in expanded),
                "incomplete automatic comparison or index experiment")
        evidence = read(folder / "auto-optimization.json")
        require(evidence["jarSha256"] == build and set(evidence["servers"]) == set(VERSIONS), "wrong auto build")
        for version in VERSIONS:
            require(evidence["servers"][version]["sha256"] == sha(folder / (version + "-auto.json")), "auto evidence")
    require(len(suite_names) == len(suites) == (17 if auto else 15) and sum(r["tests"] for r in suites) == (34 if auto else 30),
            "incomplete integration suites")
    require(all(r["tests"] and not (r["skipped"] or r["errors"] or r["failures"]) for r in suites), "integration errors")
    require(any(r["suite"] == "advisor.mysql.TemporaryShadowIT" and r["tests"] == 2 for r in suites), "shadow tests")
    live = {}
    for v in VERSIONS:
        live[v] = indexes(folder, v, build, union=True)
        doc = read(folder / (v + "-counters.json"))
        counters(doc, v, build)
        require(doc["catalogChange"] == read(folder / (v + "-plan-dispatch.json"))["catalogChange"], v)
        require(doc["publicYear"]["measurement"] == read(folder / (v + ".json"))["measurement"], v)
    dynamic = dispatch(folder, build)
    effects = rewrites(folder, build)
    require(dynamic == read(folder / "dispatch-index.json") and effects == read(folder / "rewrite-index.json"),
            "stale evidence index")
    require(balance["diagnostics"]["fixtures"] == 349 and sum(balance["rewriteFixtures"].values()) == 90,
            "partial offline corpus")
    inputs = read(folder / "rewrite-inputs.json")
    require(inputs["archiveSha256"] == ARCHIVE and inputs["soarBinarySha256"] == BINARY, "wrong oracle")
    fixtures = inputs["fixtures"]
    require(inputs["commit"] == COMMIT and inputs["jarSha256"] == build, "rewrite build mismatch")
    require(len({r["line"] for r in fixtures}) == len(fixtures) == 90 and
            Counter(r["comparison"] for r in fixtures) == inputs["counts"] == balance["rewriteFixtures"],
            "rewrite input mismatch")
    residuals = read(root / "balance-controls/rewrite-residuals.json")
    require(residuals["jarSha256"] == build and residuals["commit"] == COMMIT, "wrong residual build")
    outcomes = classify_rewrites(fixtures, residuals["cases"], effects)
    with (HERE / "current-entrypoints.csv").open() as f:
        csv_rows = list(csv.reader(f))[1:]
    observed = {(r["category"], r["key"]): r for r in balance["items"]}
    gates = {(r["category"], r["key"]): r for r in ledger["rows"]}
    require(len(gates) == len(observed) == len(csv_rows) == 188, "incomplete inventory")
    lifecycle = {}
    callbacks = {}
    inactive = {}
    if (folder / "ddl-locations.json").exists() or (folder / "callbacks.json").exists():
        from check_direct_pairs import verify, INACTIVE, JOINS
        callbacks = verify(folder, build)
        inactive = {name: list(range(i*len(JOINS), (i+1)*len(JOINS))) for i, name in enumerate(INACTIVE)}
        from check_rewrite_lifecycle import SAMPLES, validate
        offline = read(root / "balance-controls/rewrite-lifecycle.json")
        require((offline["jarSha256"], offline["commit"], offline["soarSha256"], offline["liveMysql"])
                == (build, COMMIT, BINARY, False), "wrong lifecycle evidence")
        for i, case in enumerate(offline["cases"]):
            name = case["rule"]
            require(name not in lifecycle and SAMPLES[name] == case["sql"], name)
            validate(case)
            require(not case["disabled"]["steps"] and
                    not any(case[phase]["outputs"] for phase in ("disabled", "negative", "repeat")), name)
            lifecycle[name] = i
        require(set(lifecycle) == set(SAMPLES), "missing rewrite lifecycle")
        spans = read(folder / "ddl-locations.json")
        require(spans["commit"] == COMMIT and spans["jarSha256"] == build and
                spans["diagnostics"] == repeat["files"]["diagnostics.json"][0] and
                spans["totals"] == balance["diagnostics"] and spans["duplicatesAfter"] == 0 and
                spans["changedFixtures"] == len(spans["rows"]) and
                spans["changedFindings"] == sum(map(len, spans["rows"].values())), "wrong DDL spans")
    extra = {}
    if root != HERE:
        from check_registry import audit, regression
        if any("aliasJoins" in live[v] for v in VERSIONS):
            regression(folder, build)
        extra = audit(folder, build)
    prefix = "ledger/" if root != HERE else ""
    result = []
    for group, key, _, entry, limit, criterion in csv_rows:
        row = gates.pop((group, key))
        fact = observed.pop((group, key))
        require(row["entry"] == fact["entry"] == entry and row["criterion"] == criterion == fact["releaseCriterion"], key)
        item = dict(category=group, key=key, entry=entry, review=row["review"], boundary=limit)
        if group == "diagnostics":
            if entry == "workload":
                require(row["pair"] and set(row["pair"]) == {"positive", "negative"}, key)
                item["pair"] = prefix + "release-rows.json#" + key
            if extra:
                item.update(extra.pop(key))
            if key in callbacks:
                item["directCallbackOrdinals"] = callbacks.pop(key)
            if key in inactive:
                item["inactiveCallbackOrdinals"] = inactive.pop(key)
            item["fixedExamples"] = fact["diagnosticFixtures"]
            item["controls"] = fact["directControls"]
        elif group == "rewrites":
            if key in lifecycle:
                item["lifecycleOrdinal"] = lifecycle.pop(key)
            item["live"] = effects[key]
            item["offline"] = fact["singleRuleComparisons"]
        elif group == "dispatch":
            item.update({k: dynamic["evidence"][key][k] for k in ("replay", "dualMysql")})
        elif group == "indexes":
            i = int(key[1:])
            item["catalogOrdinals"] = INDEX_EXAMPLES.get(i, [])
            item["dualMysql"] = INDEX_FILES.get(i, [])
            if i in (5, 6) and any("aliasJoins" in live[v] for v in VERSIONS):
                require(all("aliasJoins" in live[v] for v in VERSIONS), "missing second alias matrix")
                item["dualMysql"] = [*item["dualMysql"], "catalog-boundaries:aliasJoins"]
            if i in (1, 2):
                replay = balance["noenvIndexReplay"]
                require(replay["jarSha256"] == build and replay["counts"]["strict reference DDL match"] == 148, key)
                item["offline"] = prefix + "acceptance-balance.json#noenvIndexReplay"
            require(item.get("offline") or item["catalogOrdinals"] or item["dualMysql"], key)
        else:
            raise ValueError(group)
        result.append(item)
    require(not gates and not observed and not extra and not callbacks and not inactive and not lifecycle, "unmapped rows")
    require(Counter(r["category"] for r in result) == dict(diagnostics=125, rewrites=23, indexes=21, dispatch=19),
            "category drift")
    return dict(commit=COMMIT, jarSha256=build, scope="Evidence only; physical and comparison-only output are distinct.",
                indexes=live, rewriteOutcomes=outcomes, rows=result)


if __name__ == "__main__":
    directory, jar = map(Path, sys.argv[1:])
    print(json.dumps(build_index(directory, sha(jar)), ensure_ascii=False, indent=1))
