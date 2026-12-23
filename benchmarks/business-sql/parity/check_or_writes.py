"""Replay fixed or2in on synthetic writes, UNION arms and JOIN predicates, no JDBC."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path
from oracle_rewrites import COMMIT, compare, require_binary, sha
from replay_workload_rewrites import run_cases
from replay_rewrites import Case

def audit(binary, jar, java, joins=False, *, soar_build="historical"):
    binary_hash = require_binary(binary, soar_build)
    build = sha(jar)
    name, count = ("or-join", 20) if joins else ("or-write", 26)
    lines = (Path(__file__).parent / f"direct/{name}-cases.txt").read_text().splitlines()
    if len(set(lines)) != count or len(lines) != count:
        raise ValueError("incomplete cases")
    def standard(text):
        with tempfile.TemporaryDirectory() as work:
            out = subprocess.check_output([str(binary.resolve()), '-online-dsn=', '-test-dsn=',
                '-report-type=rewrite', '-rewrite-rules=standard', '-query', text],
                cwd=work, text=True, timeout=30).strip()
            if not out or out.startswith('At SQL'):
                raise ValueError("invalid SQL for standard comparison")
            return out
    cases = []
    with tempfile.TemporaryDirectory() as work:
        for i, sql in enumerate(lines, 1):
            fixed = subprocess.check_output([str(binary.resolve()), '-online-dsn=', '-test-dsn=',
                '-report-type=rewrite', '-rewrite-rules=or2in', '-query', sql],
                cwd=work, text=True, timeout=30).strip()
            if not fixed or fixed.startswith('At SQL'):
                raise ValueError(i)
            cases.append(Case("writeOr", i, [sql], [fixed], ["OR_TO_IN"], {}))
    rows = []
    def observe(i, case, names, status, steps, candidates):
        sql, = case.sql
        fixed, = case.want
        changed = standard(sql) != fixed
        expected = 'or2in:' + ('CANDIDATE_GENERATED' if changed else 'RULE_PRECONDITION_NOT_MET')
        local = candidates[0] if candidates else sql
        rendered = standard(local)
        match = steps == [expected] and len(candidates) == int(changed) and rendered == fixed
        rows.append(dict(line=case.line, sql=sql, fixed=fixed, expectedChange=changed,
                         local=candidates, comparison=compare(local,fixed), standard=rendered, steps=steps, matched=match))
    run_cases(cases, jar, java, observe, extra_consent={'or2in'})
    if sha(jar) != build or len(rows) != len(cases):
        raise ValueError("mixed or incomplete replay")
    return dict(commit=COMMIT, soarSha256=binary_hash, jarSha256=build, executed=False,
                matched=sum(r["matched"] for r in rows), rows=rows)

def check_join_effects(report):
    """Preserve duplicate rows and NULL extension, not just distinct row counts."""
    fixture = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-or-joins/after.json"
    if report.get("fixtureSha256") != sha(fixture):
        raise ValueError("wrong JOIN fixture")
    counts = [3, 3, 12, 12, 6, 6, 3, 4, 3, 3, 4, 3, 3, 2, 3, 6, 2, 12, 3, 3]
    matches = [[2, 2], [2, 3], [3, 2], [3, 3]]
    expected = {5: matches + [[1, None], [4, None]], 6: matches + [[None, 1], [None, 4]],
                7: [[1, None], [2, 2], [2, 3]], 8: matches, 15: [[1], [2], [2]],
                16: [[1], [2], [2], [3], [3], [4]]}
    changed = []
    for i, (n, row) in enumerate(zip(counts, report["cases"], strict=True), 1):
        candidate = i not in (2, 3, 9, 17)
        width = 2 if 5 <= i <= 9 else 1
        if (row["line"] != i or row["compared"] != 2 + int(candidate) or len(row["rows"]) != n
                or row["labels"] != ["id"] * width or row["jdbcTypes"] != [4] * width
                or any(len(r) != width for r in row["rows"])):
            raise ValueError(("incorrect JOIN comparison", i))
        if i in expected and sorted(map(str, row["rows"])) != sorted(map(str, expected[i])):
            raise ValueError(("unexpected JOIN multiset", i))
        if candidate:
            changed.append(i)
    return changed


def check_effects(report):
    fixture = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-or-writes/after.json"
    if report.get("fixtureSha256") != sha(fixture):
        raise ValueError("wrong OR fixture")
    original = [[1,None,1], [2,1,0], [3,1,1], [4,4,None]]
    expected = {}
    for line,n in {1:2,2:2,3:3,4:1,5:3,6:1,7:2,9:3}.items():
        expected[line] = dict(affected=n, targetRows=[[i,5 if i<=n else k,a] for i,k,a in original])
    for line,ids in {10:{1,2},11:{2},12:{1,2,3},13:{2}}.items():
        expected[line] = dict(affected=len(ids), targetRows=[r for r in original if r[0] not in ids])
    for line in (16,17,18,19,23,24):
        n = 4 if line in (23,24) else 2
        expected[line] = dict(affected=n+int(line in (18,19,24)),targetRows=[[i+1] for i in range(n)])
    for line,n in {20:4,21:3,22:6,25:4}.items():
        expected[line] = dict(resultRows=n)
    for row in report["cases"]:
        line = row["line"]
        if line not in expected or row != dict(expected.pop(line), line=line, compared=3, rollbackChecked=True):
            raise ValueError(("unexpected or repeated OR effect",line))
    if expected:
        raise ValueError("missing OR effects")
    return [r["line"] for r in report["cases"]]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("binary", type=Path)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--java", default="java")
    parser.add_argument("--joins", action="store_true")
    args = parser.parse_args()
    report = audit(args.binary, args.jar, args.java, args.joins)
    print(json.dumps(report, indent=2))
    if report["matched"] != len(report["rows"]):
        raise SystemExit("or2in comparison failed")
