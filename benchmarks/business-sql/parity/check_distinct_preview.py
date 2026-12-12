"""Compare both workload modes and the packaged fixed CLI on all six original distinctstar fixtures."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path
from oracle_rewrites import ARCHIVE, BINARY, COMMIT, compare, sha
from replay_workload_rewrites import read_cases, run_cases


def audit(archive, binary, jar, java):
    if sha(archive) != ARCHIVE or sha(binary) != BINARY:
        raise ValueError("upstream provenance mismatch")
    cases = [c for c in read_cases(archive)[0] if c.function == "TestRewriteDistinctStar"]
    if [c.line for c in cases] != [594, 598, 602, 606, 610, 615]:
        raise ValueError("fixture inventory changed")
    rows = {}
    def record(i, case, _, status, steps, candidates):
        preview = case.line in (594, 602)
        reason = "METADATA_REQUIRED" if preview else "RULE_PRECONDITION_NOT_MET"
        if status != "NO_APPLICABLE_REWRITE" or candidates or steps != ["distinctstar:" + reason]:
            raise ValueError((case.line, status, steps))
        rows[i] = dict(line=case.line, defaultReason=reason)
    run_cases(cases, jar, java, record)

    def explicit(i, case, _, status, steps, candidates):
        sql, = case.sql
        with tempfile.TemporaryDirectory() as cwd:
            fixed = subprocess.run([str(binary.resolve()), "-online-dsn=", "-test-dsn=", "-report-type=rewrite",
                "-rewrite-rules=distinctstar", "-query", sql], capture_output=True, text=True, cwd=cwd, timeout=30)
        preview = case.line in (594, 602)
        if bool(candidates) != preview or (status == "CANDIDATE_GENERATED") != preview:
            raise ValueError((case.line, status, candidates))
        if preview:
            local, = candidates
            agreement = compare(local, fixed.stdout.strip())
        else:
            agreement = "FIXED_CLI_ERROR" if fixed.returncode else compare(sql, fixed.stdout.strip())
        if case.line == 598:
            if fixed.returncode != 1: raise ValueError(fixed.returncode)
        elif fixed.returncode or agreement not in {"EXACT","LEXICAL"}:
            raise ValueError((case.line, agreement))
        rows[i].update(explicitResult=status, comparison=agreement, fixedExit=fixed.returncode)
    run_cases(cases, jar, java, explicit, extra_consent={"distinctstar"})
    return dict(commit=COMMIT, jarSha256=sha(jar), soarSha256=BINARY, cases=list(rows.values()))


if __name__ == "__main__":
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("archive", "binary", "jar"): p.add_argument(name, type=Path)
    p.add_argument("--java",default="java")
    print(json.dumps(audit(**vars(p.parse_args())),indent=2))
