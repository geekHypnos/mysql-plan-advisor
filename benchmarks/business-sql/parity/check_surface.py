"""Compare fixed standard/delimiter and Java workload on public synthetic single statements."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile

from oracle_rewrites import BUILDS, COMMIT, sha, require_binary

INPUT = Path(__file__).parent / "direct/surface-cases.tsv"


def samples():
    return [line.split("\t", 2) for line in INPUT.read_text().splitlines()]


def workload(java, jar, rules, delimiter, queries):
    with tempfile.TemporaryDirectory() as tmp:
        directory = Path(tmp)
        entries = [dict(checksum=format(i, "X"), attribute="fingerprint", fingerprint="fixture", query_count=1,
                        metrics={"Query_time": {"sum": "1"}}, example={"query": q}) for i, q in enumerate(queries, 1)]
        (directory / "digest").write_text(json.dumps(dict(classes=entries)))
        public = subprocess.check_output([java, "-jar", str(jar.resolve()), "workload", "--digest", "digest",
                    "--top", "100", "--format", "json", "--soar-rewrite", rules, "--client-delimiter", delimiter,
                    "--include-sql", "--private-report", "private"], cwd=tmp, text=True, timeout=60)
        if "_private" in public:
            raise ValueError("unmasked output")
        rows = {}
        for item in json.loads((directory / "private").read_text())["items"]:
            texts = item.get("_private", {}).get("candidateSql", [])
            if (len(texts) > 1 or len(texts) != len(item.get("candidates", [])) or item["verification"]["reasonCode"] != "OFFLINE_MODE" or "measurement" in item
                    or any(c["kind"] != "FORMAT_ONLY" or c["executableDisplay"] for c in item.get("candidates", []))):
                raise ValueError("not format only")
            rows[int(item["checksum"], 16)] = (texts, [s["reasonCode"] for s in item.get("rewriteSteps", [])])
        return [rows[i] for i in range(1, len(queries) + 1)]


def audit(binary, jar, java, *, soar_build="historical"):
    fixed_hash=require_binary(binary,soar_build)
    build = sha(jar)
    inputs = samples()
    results = {}
    for rules, delimiter in sorted({(r, d) for r, d, _ in inputs}):
        batch = {i: sql for i, (r, d, sql) in enumerate(inputs, 1) if (r, d) == (rules, delimiter)}
        first = workload(java, jar, rules, delimiter, batch.values())
        rendered = [out[0] if out else sql for (out, _), sql in zip(first, batch.values(), strict=True)]
        second = workload(java, jar, rules, delimiter, rendered)
        with tempfile.TemporaryDirectory() as tmp:
            def fixed(sql, names, end):
                text = subprocess.check_output([str(binary.resolve()), "-online-dsn=", "-test-dsn=",
                    "-report-type=rewrite", "-rewrite-rules="+names, "-delimiter="+end, "-query", sql],
                    cwd=tmp, timeout=20, text=True).strip()
                if not text or text.startswith("At SQL"):
                    raise ValueError((sql, text))
                return text
            for i, (output, steps), local, (again, reasons) in zip(batch, first, rendered, second, strict=True):
                original = batch[i]
                target = fixed(original, rules, delimiter)
                if rules == "delimiter":
                    aligned = local == target
                else:
                    end = delimiter if "delimiter" in rules else ""
                    aligned = local.endswith(end) and fixed(local.removesuffix(end), "standard", ";") + end == target
                # Running standard on the unchanged input also yields the reference.
                # A missing local format step must never count as success.
                required = ["CANDIDATE_GENERATED"] * len(rules.split(","))
                if rules == "delimiter" and original == target:
                    required = ["RULE_PRECONDITION_NOT_MET"]
                matched = aligned and steps == required and bool(output) == ("CANDIDATE_GENERATED" in required) and not again
                results[i] = dict(line=i, fixed=target, local=output, steps=steps, matched=matched,
                                  repeated=again, secondSteps=reasons)
    if build != sha(jar):
        raise ValueError("mixed build")
    return dict(commit=COMMIT, soarSha256=fixed_hash, jarSha256=build, inputSha256=sha(INPUT),
                rows=[results[i] for i in range(1, len(inputs)+1)])


def check_report(report, build, *, soar_build="historical"):
    if (report["commit"], report["soarSha256"], report["jarSha256"], report["inputSha256"]) != (
            COMMIT, BUILDS[soar_build], build, sha(INPUT)):
        raise ValueError("wrong surface inputs or build")
    groups = {"standard": [], "delimiter": []}
    for i, ((rules, end, sql), row) in enumerate(zip(samples(), report["rows"], strict=True), 1):
        names = rules.split(",")
        unchanged = rules == "delimiter" and sql == row["fixed"]
        expected = "RULE_PRECONDITION_NOT_MET" if unchanged else "CANDIDATE_GENERATED"
        if (row["line"] != i or row["matched"] is not True or len(row["local"]) != int(not unchanged)
                or row["steps"] != [expected] * len(names) or row["repeated"]
                or row["secondSteps"] != ["RULE_PRECONDITION_NOT_MET"] * len(names)):
            raise ValueError(("invalid surface steps", i))
        actual = sql if unchanged else row["local"][0]
        if ("delimiter" in names and not actual.endswith(end)) or (rules == "delimiter" and actual != row["fixed"]):
            raise ValueError(("wrong delimiter", i))
        for name in names:
            groups[name].append(i)
    return groups


def check_labels(rows):
    expected = {
        21: (2, "(a+b)*id", "(a + b) * id"),
        22: (7, "a+b", None),
        23: (2, "total", "total"),
        24: (1, "count(*)", "count(*)"),
        25: (2, "a+b", "a + b"),
    }
    if [r["id"] for r in rows] != list(expected):
        raise ValueError("incomplete projection label controls")
    for r in rows:
        n, label, fixed = expected[r["id"]]
        if (r["sourceLabels"] != [label] or r["localLabels"] != [label] or r["rows"] != n or
                r["localErrno"] != 0 or r["sameLabelsTypesAndRows"] is not True or
                r["fixedErrno"] != (1054 if fixed is None else 0) or
                r["fixedLabels"] != ([] if fixed is None else [fixed])):
            raise ValueError(("changed expression label", r["id"]))
    return list(expected)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("binary", type=Path)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--java", default="java")
    parser.add_argument("--require-match", action="store_true")
    args = parser.parse_args()
    result = audit(args.binary, args.jar, args.java)
    print(json.dumps(result, indent=2))
    if args.require_match:
        check_report(result, sha(args.jar))
