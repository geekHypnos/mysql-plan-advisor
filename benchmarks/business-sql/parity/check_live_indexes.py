"""Validate public dual-server index evidence. Known differences are not passes."""
import hashlib
import json
import re
from collections import Counter
from pathlib import Path

from check_sampling_budget import audit as audit_budget
from check_unique_sampling import audit as audit_unique
from oracle_rewrites import BUILDS

VERSIONS = ("8.0.20", "8.0.44")
ORACLE = {"catalog-boundaries", "recursive-index", "fixed-soar-virtual", "unique-sampling"}
DIFF = {111, 112, 114, 115}
ERROR = {133, 134}


def require(condition, context):
    if not condition:
        raise ValueError(context)


def matrix(data, catalog, *, correlated=False):
    expected = {0, *range(101, 139)} if catalog else {0, 47, 48, 66, 67, 69, 73}
    require(data["sourceUnchanged"] is True and re.fullmatch("[0-9a-f]{64}", data["sourceSnapshotSha256"]), "source")
    counts = Counter()
    for row in data["cases"]:
        n = row["ordinal"]
        expected.remove(n)
        status = "MISMATCH" if n in DIFF else "UNCOMPARABLE" if n in ERROR else "MATCH"
        if correlated and n == 116:
            status = "MISMATCH"
            require(row['sqlSha256']=='bd73071305c6be1be3d8e0827c6ecfbee55a1cb159c2201133e9c853c50b8bb6'
                    and not row['upstreamIndexCases'] and row['comparison']['missing']==[]
                    and row['comparison']['extra']==['`sakila`.`peers` `idx_a` (`a`)'], n)
            require([(t['table'],a['columns'],a['sources']) for t in row['catalogTables'] for a in t['actions']]
                    == [('sakila.peers',['a'],[dict(queryBlock=1,alias='peers')])],n)
        cmp = row["comparison"]
        require(cmp["status"] == status, n)
        if status == "MATCH":
            require(not cmp["missing"] and not cmp["extra"], n)
        if n in DIFF:
            prefix = "`sakila`.`tickets` "
            missing = {111: prefix + "`idx_a` (`a`)", 112: "`sakila`.`peers` `idx_a` (`a`)"}
            extra = [] if n in missing else [prefix + f"`idx_{c}` (`{c}`)" for c in "ab"]
            require(cmp["missing"] == [missing.get(n, prefix + "`idx_a_b` (`a`,`b`)")]
                    and cmp["extra"] == extra, n)
        if n in ERROR:
            require(len(row["upstreamIndexCases"]) == 1 and "`idx_c` (`c`)" in row["upstreamIndexCases"][0], n)
            require([(t["table"], a["columns"]) for t in row["catalogTables"] for a in t["actions"]]
                    == [("sakila.tickets", ["c"])], n)
        if catalog:
            require(hashlib.sha256(row["sql"].encode()).hexdigest() == row["sqlSha256"], n)
            require(row["upstreamErrors"] == (["ERR.002"] if n in ERROR else []), n)
        if 131 <= n <= 135:
            require(row["verificationReason"] == "METADATA_ONLY", n)
        for table in row["catalogTables"]:
            for action in table["actions"]:
                require(action["executed"] is False and action["type"] == "ADD_INDEX"
                        and action["sources"] and action["columns"], n)
        counts[status] += 1
    require(not expected, expected)
    return counts


def audit(folder, version, build, *, grouped=False, union=False, soar_build="historical", correlated=False):
    def read(name):
        data = json.loads((folder / f"{version}-{name}.json").read_text())
        require(data["mysql"] == version and data["jarSha256"] == build, name)
        if name in ORACLE:
            require(data["soarSha256"] == BUILDS[soar_build], name)
        return data

    catalog = read("catalog-boundaries")
    results = {"recursive-index": matrix(read("recursive-index"), False)}
    if grouped or union:
        results["physical"] = Counter(r["comparison"]["status"] for r in catalog["cases"])
        results["fixedDisplay"] = grouping_references(catalog, version, build, union=union, soar_build=soar_build, correlated=correlated)
        if union:
            results["separateIndexOnlyControls"] = Counter(
                row["indexOnlyControl"]["comparison"]["status"] for row in catalog["cases"] if row["ordinal"] in ERROR)
    else:
        results["catalog-boundaries"] = matrix(catalog, True)
    if "aliasJoins" in catalog:
        results["aliasJoins"] = alias_joins(catalog["aliasJoins"])
    if "indexEffects" in catalog:
        results["indexEffects"] = index_effects(catalog, correlated=correlated)
    unique = read("unique-sampling")
    budget = read("index-budget")
    if "configuredSampling" in budget or "fixedRowBudget" in unique:
        audit_budget(budget, unique, version, build, soar_build=soar_build)
    else:
        audit_unique(unique, version, soar_build=soar_build)
    for threshold in (49, 50, 51):
        sample = budget["thresholds"][str(threshold)]
        require(sample["aggregateRequests"] == 1 and sample["minDistinctPercent"] == threshold, threshold)
        cols = sample["rankedAdvice"]["tables"][0]["actions"][0]["columns"]
        require(cols == (["b", "a"] if threshold <= 50 else ["b"]), threshold)
    require(set(budget["unmeasured"]) == {"A2", "A3"} and all(budget["unmeasured"].values()), "warnings")
    require(budget["installedByFixtureAdmin"] == {
        "qa_label_2": 191, "qa_memo": 191, "qa_payload": 765, "qa_short_label": 0}, "prefix")
    steps = read("fixed-soar-virtual")["steps"]
    require([s["afterStatement"] for s in steps] == [0, 1, 2], "order")
    for i, step in enumerate(steps):
        require(step["workloadCandidate"] is step["upstreamCandidate"] is (i != 1)
                and step["unexpectedIndexAdvice"] is False, i)
    catalog = read("catalog")
    page = catalog["schemaIndexReview"]
    proposal = page["proposedReplacements"][0]
    require(page["dropPreview"]["executed"] is False and proposal["executed"] is False
            and proposal["reasonCode"] == "REPLACEMENT_NOT_INSTALLED" and "ddlPreview" not in proposal, "drop")
    require(catalog["nameHistory"]["steps"][5]["correspondingMysqlErrno"] ==
            catalog["nameConflict"]["correspondingMysqlErrno"] == 1061, "name conflict")
    for kind in ("int", "text"):
        require([bool(s["candidates"]) for s in catalog[kind + "Checkpoints"]] == [True, False, True], kind)
    return results


def join_references(data, version, build, *, soar_build="historical", correlated=False):
    """Check both the physical and display views, without upgrading a physical mismatch."""
    require((data["mysql"], data["jarSha256"], data["soarSha256"]) == (version, build, BUILDS[soar_build]), version)
    preserved = {111, 112, *range(139, 145)}
    rows = data["cases"]
    require([r["ordinal"] for r in rows] == [0, *range(101, 145)], "catalog fixture inventory")
    matrix(dict(data, cases=rows[:39]), True, correlated=correlated)
    for row in rows:
        n = row["ordinal"]
        if n not in preserved:
            require("additionalFixedReferences" not in row and "fixedComparison" not in row, n)
            continue
        require(hashlib.sha256(row["sql"].encode()).hexdigest() == row["sqlSha256"], n)
        require(not row["upstreamErrors"] and row["comparison"]["status"] == "MISMATCH", n)
        reference = row["additionalFixedReferences"]
        require(reference["comparisonOnly"] is True and reference["reasonCode"] == "CATALOG_CHECKED", n)
        table, = reference["tables"]
        action, = table["actions"]
        right = n in (112, 140, 143)
        target, alias = ("peers", "p") if right else ("tickets", "t")
        cols = ["a", "b"] if n in (142, 143) else ["a"]
        require(table["table"] == "sakila." + target and action["columns"] == cols, n)
        require(action["sources"] == [{"queryBlock": 0, "alias": alias}], n)
        require(action["comparisonOnly"] is True and action["executed"] is False, n)
        require(action["ddlPreview"].removeprefix("ALTER TABLE ").replace(" ADD INDEX ", " ").replace(", ", ",")
                == row["comparison"]["missing"][0] and len(row["comparison"]["missing"]) == 1
                and not row["comparison"]["extra"], n)
        for physical in row["catalogTables"]:
            for candidate in physical["actions"]:
                require(candidate["executed"] is False and "comparisonOnly" not in candidate, n)
                require((physical["table"], candidate["columns"]) != (table["table"], cols), n)
        result = row["fixedComparison"]
        require(result["status"] == "MATCH" and not result["missing"] and not result["extra"], n)
    return Counter(row.get("fixedComparison", row["comparison"])["status"] for row in rows)


def check_union_display(row):
    n = row["ordinal"]
    view = row["fixedReferenceView"]
    require(view["basis"] == "FIXED_UNQUALIFIED_UNION_DISPLAY" and view["orderGuaranteed"] is False
            and view["comparisonOnly"] is True and row["fixedComparison"]["status"] == "MATCH", n)
    bindings = view["displayBindings"]
    physical = {(s["queryBlock"], s["alias"], t["table"], c) for t in row["catalogTables"]
                for a in t["actions"] for s in a["sources"] for c in a["columns"]}
    require(physical == {(b["queryBlock"], b["alias"], "sakila." + b["physicalTable"], b["column"])
                         for b in bindings}, n)
    require(len(physical) == len(bindings) == (3 if n == 161 else 2), n)
    require({b["displayTable"] for b in bindings} == {"tickets"}, n)
    require({b["physicalTable"] for b in bindings} == {"tickets", "covered" if n == 162 else "peers"}, n)
    require(all(len(a["columns"]) == 1 for t in row["catalogTables"] for a in t["actions"]), n)
    table, = view["tables"]
    action, = table["actions"]
    require(table["table"] == "sakila.tickets" and action["executed"] is False and action["comparisonOnly"] is True, n)
    require(action["columns"] == list({155: "ba", 159: "ba", 160: "a", 161: "abc"}.get(n, "ab")), n)


def grouping_references(data, version, build, *, union=False, soar_build="historical", correlated=False):
    rows = data["cases"]
    require([r["ordinal"] for r in rows] == [0, *range(101, 164 if union else 155)], "group fixture inventory")
    grouped = {114, 115, 145, 146, 148, 149, 152, 153, 154}
    prior = [{k: v for k, v in row.items() if k not in ("fixedComparison", "fixedReferenceView")}
             if row["ordinal"] in grouped else row for row in rows[:45]]
    join_references(dict(data, cases=prior), version, build, soar_build=soar_build, correlated=correlated)
    for row in rows:
        n = row["ordinal"]
        if union and n in ERROR:
            control = row["indexOnlyControl"]
            require(control["soarExplain"] is False and control["comparison"]["status"] == "MATCH"
                    and control["readerExplainErrno"] == 1142 and control["fixtureAdminExplainHasRow"] is True, n)
        else:
            require("indexOnlyControl" not in row, n)
        if n >= 145:
            require(hashlib.sha256(row["sql"].encode()).hexdigest() == row["sqlSha256"], n)
            require(not row["upstreamErrors"] and "additionalFixedReferences" not in row, n)
            if n == 148 and any(e["ordinal"] == n and "matchingRows" in e for e in data.get("indexEffects", [])):
                require(row["comparison"] == dict(status="MATCH", missing=[], extra=[], reason=""), n)
                require([(a["columns"], a["sources"]) for t in row["catalogTables"] for a in t["actions"]] ==
                        [(["a", "b"], [{"queryBlock": 0, "alias": "y"}]),
                         (["c", "a"], [{"queryBlock": 0, "alias": "x"}])], n)
            else:
                require(row["comparison"]["status"] == ("MATCH" if n in (147, 150, 156, 157) else "MISMATCH"), n)
            for t in row["catalogTables"]:
                for a in t["actions"]:
                    require(a["executed"] is False and "comparisonOnly" not in a and a["sources"], n)
        if union and n in (151, 155, 158, 159, 160, 161, 162, 163):
            check_union_display(row)
            continue
        if n not in grouped:
            require("fixedReferenceView" not in row, n)
            if n >= 145:
                require("fixedComparison" not in row, n)
            continue
        view = row["fixedReferenceView"]
        require(view["comparisonOnly"] is True and view["basis"] == "FIXED_TABLE_GROUPING", n)
        require(row["fixedComparison"]["status"] == "MATCH", n)
        table, = view["tables"]
        require(table["table"] == "sakila.tickets", n)
        actions = table["actions"]
        keys = {tuple(a["columns"]) for a in actions}
        expected = {114: {"ab", "c"}, 146: {"ba"}, 148: {"ab", "ca"},
                    149: {"ba"}, 152: {"abc"}, 153: {"abc"}}.get(n, {"ab"})
        require(keys == {tuple(k) for k in expected} and len(actions) == len(expected), n)
        for a in actions:
            require(a["comparisonOnly"] is True and a["executed"] is False, n)
            sources = {(s["queryBlock"], s["alias"]) for s in a["sources"]}
            if n in (114, 145, 146, 148):
                require(sources == ({(0, "x")} if a["columns"] == ["c"] else {(0, "x"), (0, "y")}), n)
            else:
                require(sources == {(i, "tickets") for i in range(3 if n == 152 else 2)}, n)
    return Counter(row.get("fixedComparison", row["comparison"])["status"] for row in rows)


def alias_joins(rows):
    """The fixed view groups columns per join edge, never per physical lookup alias."""
    expected = {
        201: ("y:b", "ab"), 202: ("x:a", "ab"), 203: ("y:b", "ba"), 204: ("x:a", "ba"),
        205: ("y:a", "a"), 206: ("y:a", "a"), 207: ("x:c y:b", "ab c"),
        208: ("x:c y:a y:b", "ab ca"), 209: ("y:ba", "abc"), 210: ("x:ac y:ba", "abc"),
        211: ("y:b", ""), 212: ("p:c x:c y:b", "ab c"),
    }
    require([r["ordinal"] for r in rows] == list(expected), "alias edge inventory")
    counts = Counter()
    for r in rows:
        n = r["ordinal"]
        physical, grouped = expected[n]
        require(hashlib.sha256(r["sql"].encode()).hexdigest() == r["sqlSha256"]
                and not r["upstreamErrors"] and "additionalFixedReferences" not in r, n)
        keys = []
        for table in r["catalogTables"]:
            for action in table["actions"]:
                source, = action["sources"]
                alias = source["alias"]
                target = "covered" if n == 211 else "peers" if alias == "p" else "tickets"
                require(table["table"] == "sakila." + target and source["queryBlock"] == 0
                        and action["executed"] is False and "comparisonOnly" not in action
                        and action["reasonCode"] == "CATALOG_CHECKED", n)
                keys.append(alias + ":" + "".join(action["columns"]))
        require(sorted(keys) == physical.split(), n)
        status = r["comparison"]["status"]
        require(status == ("MATCH" if n in (205, 206) else "MISMATCH"), n)
        counts[status] += 1
        view = r["fixedReferenceView"]
        require(view["comparisonOnly"] is True and view["basis"] == "FIXED_TABLE_GROUPING"
                and view["explanation"] and r["fixedComparison"] ==
                dict(status="MATCH", missing=[], extra=[], reason=""), n)
        require(view["reasonCode"] == ("NO_CATALOG_CANDIDATE" if n == 211 else "CATALOG_CHECKED"), n)
        observed = []
        for t in view["tables"]:
            for a in t["actions"]:
                require(a["executed"] is False and a["comparisonOnly"] is True and not a["prefixLengths"], n)
                observed.append((t["table"], "".join(a["columns"])))
        needed = [("sakila.tickets", k) for k in grouped.split()]
        if n == 212:
            needed.append(("sakila.peers", "c"))
        require(sorted(observed) == sorted(needed), n)
        require(bool(r["upstreamIndexCases"]) == bool(needed), n)
    return dict(physical=counts, comparisonOnly=len(rows))


def index_effects(data, *, correlated=False):
    """Compare measured reads, never classify an index mismatch as an exact match."""
    expected = {r["ordinal"]: r for r in data["cases"] if r["comparison"]["status"] == "MISMATCH" or r["ordinal"] == 148}
    effects = data["indexEffects"]
    require(len(expected) == (26 if correlated else 25) and [e["ordinal"] for e in effects] == list(expected), "effect inventory")
    counts = Counter()
    for e in effects:
        n = e["ordinal"]
        row = expected[n]
        physical = set()
        for table in row["catalogTables"]:
            for action in table["actions"]:
                table_id = ".".join(f"`{part}`" for part in table["table"].split("."))
                columns = ",".join(f"`{col}`" for col in action["columns"])
                physical.add(f"{table_id} `idx_{'_'.join(action['columns'])}` ({columns})")
        fixed = set()
        for ddl in row["upstreamIndexCases"]:
            table, clauses = ddl.strip().removesuffix(";").strip().removeprefix("ALTER TABLE ").split(" ", 1)
            for clause in clauses.split(", add index "):
                fixed.add(table + " " + clause.removeprefix("add index "))
        matched = row["comparison"]["status"] == "MATCH"
        require((physical == fixed) == matched == (n == 148 and "matchingRows" in e), n)
        if matched:
            for side in ("baseline", "physical", "fixed"):
                run = e["matchingRows"][side]
                require(run["indexes"] == e[side]["indexes"] and run["plan"] and run["rowsExamined"] >= 2
                        and run["serverMs"] > 0 and run["resultRows"] == 2 and
                        run["multisetSha256"] == hashlib.sha256(b"[1001, 1002]").hexdigest(), (n, side))
        baseline = e["baseline"]
        for side, keys in (("baseline", set()), ("physical", physical), ("fixed", fixed)):
            run = e[side]
            require(run["indexes"] == sorted(keys) and run["plan"], (n, side))
            require(run["resultRows"] == baseline["resultRows"] >= 0
                    and run["multisetSha256"] == baseline["multisetSha256"]
                    and re.fullmatch("[0-9a-f]{64}", run["multisetSha256"]), n)
            require(type(run["rowsExamined"]) is int and run["rowsExamined"] >= 0 and run["serverMs"] > 0, n)
            for step in run["plan"]:
                require(step["access"] and step["table"] and "block" in step and "key" in step, n)
        a, b = e["physical"]["rowsExamined"], e["fixed"]["rowsExamined"]
        counts["physicalFewer" if a < b else "fixedFewer" if a > b else "equal"] += 1
    return counts


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--union", action="store_true", help="require 64 cases and isolated index controls")
    parser.add_argument("--grouped", action="store_true", help="require all 55 physical and display cases")
    args = parser.parse_args()
    folder, jar = args.folder, args.jar
    build = hashlib.sha256(jar.read_bytes()).hexdigest()
    print(json.dumps({v: audit(folder, v, build, grouped=args.grouped, union=args.union) for v in VERSIONS}, indent=2))
