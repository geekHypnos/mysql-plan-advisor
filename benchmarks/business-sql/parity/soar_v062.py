"""Offline release gate. Historical raw SOAR output and later Java evidence have distinct identities."""
import argparse
import csv
import json
import subprocess
from collections import Counter
from pathlib import Path

import check_having_preview
import check_or_writes
import check_rewrite_lifecycle
import check_subquery_previews
import oracle_rewrites
from oracle_rewrites import ARCHIVE, BINARY, COMMIT, REBUILD_NAME, REBUILT, digest, sha
from replay_rewrites import PINS

HERE = Path(__file__).resolve().parent
RELEASE = HERE.parent / "acceptance/2026-12-12-ddl-locations"
COUNTS = dict(diagnostics=125, rewrites=23, indexes=21, dispatch=19)
LINES = dict(having=[218, 222, 226], or2in=[720, 725, 730, 734, 738, 742, 746], sub2join=[508, 513, 518])
LOCKS = {
    HERE / "rewrite-cli-offline.json": "63f34ebb420b7227ab0b289649287d7023384920ebc9c6fd8926e86d6f7f39db",
    RELEASE / "rewrite-inputs.json": "ca4d7d653af9724328612ef1f3d6edb56dc85357524f8aed85f54c97bf8aa9b5",
    RELEASE / "ledger/release-rows.json": "b8433e02b69de40e41951fedc494d8810e930a1851ffd4e926b44bfacab18459",
    RELEASE / "ledger/balance-controls/rewrite-lifecycle.json": "8aae5abbb5d06449dcec0cd20b8d0b766ad7c84978ba02351d27cfba2f3caafc",
    RELEASE / "subquery-references.json": "4fbdc0af092ee415edf23948b655ae978bd593621c702733c3243691d2ee58f5",
    RELEASE.parent / "2026-12-12-or-joins/after.json": "1a201cc5b63d9d61c03a1557cdbdd4d0e9e882b7bfe50c142adebab4182f4d07",
}


def history():
    docs = {}
    for path, expected in LOCKS.items():
        if sha(path) != expected:
            raise ValueError("changed historical evidence: " + path.name)
        docs[path.name] = json.loads(path.read_text())
    return docs


def identities(entries, rows):
    ledger = [(row["category"], row["key"]) for row in rows]
    if (Counter(k for k, _ in ledger) != COUNTS or len(set(ledger)) != len(ledger)
            or Counter(entries) != Counter(ledger)):
        raise ValueError("missing, duplicate or reclassified ledger identity")


def verify_replay(report, docs):
    raw = docs["rewrite-cli-offline.json"]
    release = docs["rewrite-inputs.json"]
    if (report["commit"] != COMMIT or report["archiveSha256"] != ARCHIVE
            or report["soarBinarySha256"] != REBUILT or raw["soarBinarySha256"] != BINARY
            or report["mode"] != raw["mode"] or report["mode"] != release["mode"]
            or len(report["fixtures"]) != 90 or report["counts"] != release["counts"]):
        raise ValueError("wrong offline replay, build or mode")
    for actual, fixed, previous in zip(report["fixtures"], raw["fixtures"], release["fixtures"], strict=True):
        # The old release summary omits stdout. The older raw CLI record has a
        # different Java build; compare only its upstream half.
        for key in ("line", "callback", "rules", "inputSha256", "upstreamVsInput", "exitCode", "fixedStdout"):
            if actual[key] != fixed[key]:
                raise ValueError(("SOAR drift", fixed["line"], key))
        for key in previous:
            if actual[key] != previous[key]:
                raise ValueError(("offline replay drift", previous["line"], key))


def focus(docs):
    rows = []
    index = {r["line"]: r for r in docs["rewrite-inputs.json"]["fixtures"]}
    def add(rule, source, line, fingerprint, changed):
        mode = "pinned-catalog-callback" if rule == "sub2join" else "fixed-cli"
        rows.append(dict(rule=rule, source=source, line=line, inputSha256=fingerprint, mode=mode,
                         preview="STANDARD_EQUAL" if changed else "UNCHANGED"))
    for rule, lines in LINES.items():
        for line in lines:
            item = index[line]
            if item["rules"] != [rule]:
                raise ValueError("wrong upstream rule")
            add(rule, "ast/rewrite_test.go", line, item["inputSha256"], line not in (725, 730, 518))
    joins = (HERE / "direct/or-join-cases.txt").read_text().splitlines()
    for i, (sql, old) in enumerate(zip(joins, docs["after.json"]["rows"], strict=True), 1):
        if (i, sql) != (old["line"], old["sql"]):
            raise ValueError("wrong JOIN input")
        add("or2in", "or-join-cases.txt", i, digest([sql]), old["expectedChange"])
    for i, ref in enumerate(check_subquery_previews.references()):
        key = digest([ref["input"]])
        if i < 3:
            if key != index[LINES["sub2join"][i]]["inputSha256"]:
                raise ValueError("wrong callback input")
        else:
            add("sub2join", "subquery-contexts.txt", i - 2, key, i + 1 != 19)
    if len(rows) != 58 or len({r["inputSha256"] for r in rows}) != 58:
        raise ValueError("missing or repeated focus fixture")
    return rows


def summary(docs, jar_hash):
    ledger = docs["release-rows.json"]
    with (HERE / "current-entrypoints.csv").open(newline="") as f:
        entries = csv.reader(f)
        next(entries)
        identities([(r[0], r[1]) for r in entries], ledger["rows"])
    lifecycle = {r["rule"]: r["comparison"] for r in docs["rewrite-lifecycle.json"]["cases"]}
    if set(lifecycle) != {r["key"] for r in ledger["rows"] if r["category"] == "rewrites"}:
        raise ValueError("incomplete rewrite lifecycle")
    matrix = []
    for row in ledger["rows"]:
        item = {k: row[k] for k in ("category", "key", "entry", "observation", "review")}
        if item["category"] == "rewrites":
            item["offlineLifecycle"] = lifecycle[item["key"]]
        matrix.append(item)
    return dict(commit=COMMIT, jarSha256=jar_hash, archiveSha256=ARCHIVE, sourcePins=PINS,
                soarBuild=REBUILD_NAME, soarBinarySha256=REBUILT, historicalBinarySha256=BINARY,
                historicalJarSha256=ledger["jarSha256"], liveMysql=False, categories=COUNTS,
                historicalLedger=matrix, replay=docs["rewrite-inputs.json"]["fixtures"],
                counts=docs["rewrite-inputs.json"]["counts"], lifecycle=lifecycle, focus=focus(docs))


def verify(report, jar):
    expected = summary(history(), sha(jar))
    if json.dumps(report, sort_keys=True) != json.dumps(expected, sort_keys=True):
        raise ValueError("wrong SOAR evidence, build or mode")


def collect(archive, binary, jar, java="java"):
    docs = history()
    jar_hash = sha(jar)
    expected = summary(docs, jar_hash)
    oracle_rewrites.require_binary(binary, REBUILD_NAME)
    info = subprocess.check_output(["go", "version", "-m", binary], text=True, timeout=15).splitlines()
    builds = {s.split()[-1] for s in info if s.strip().startswith("build")}
    if (not info[0].endswith(": go1.26.6")
            or not {"-trimpath=true", "CGO_ENABLED=0", "GOARCH=amd64", "GOOS=darwin"} <= builds):
        raise ValueError("unexpected Go toolchain or flags")
    replay = oracle_rewrites.audit(archive, binary, jar, java, build=REBUILD_NAME)
    verify_replay(replay, docs)
    by_line = {r["line"]: r for r in replay["fixtures"]}
    args = binary, jar, java
    for rule in ("having", "or2in"):
        check_having_preview.audit(archive, *args, rule=rule, soar_build=REBUILD_NAME, replay=by_line)
    joins = check_or_writes.audit(*args, joins=True, soar_build=REBUILD_NAME)
    if joins["matched"] != 20 or joins["rows"] != docs["after.json"]["rows"]:
        raise ValueError("JOIN previews changed")
    sub = check_subquery_previews.audit(*args, soar_build=REBUILD_NAME)
    if sub["cases"] != docs["subquery-references.json"]["cases"]:
        raise ValueError("subquery reference previews changed")
    life = check_rewrite_lifecycle.audit(*args, soar_build=REBUILD_NAME)
    if life["cases"] != docs["rewrite-lifecycle.json"]["cases"]:
        raise ValueError("rewrite lifecycle changed")
    if sha(jar) != jar_hash or sha(binary) != REBUILT or sha(archive) != ARCHIVE:
        raise ValueError("mixed offline builds")
    # Publish only the fields in the pinned release schema; never serialize a
    # subprocess result, SQL text, callback input, or private report.
    expected["replay"] = [{k: actual[k] for k in schema}
                          for actual, schema in zip(replay["fixtures"], expected["replay"], strict=True)]
    expected["counts"] = replay["counts"]
    expected["lifecycle"] = {r["rule"]: r["comparison"] for r in life["cases"]}
    return expected


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("archive", "binary", "jar"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("--java", default="java")
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    result = collect(args.archive, args.binary, args.jar, args.java)
    with args.output.open("x") as out:
        json.dump(result, out, ensure_ascii=False, indent=1)
        out.write("\n")
