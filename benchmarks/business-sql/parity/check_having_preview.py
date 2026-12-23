"""Validate original fixed HAVING or OR-to-IN fixtures against explicit offline workload candidates."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path
from oracle_rewrites import ARCHIVE, COMMIT, require_binary, sha
from replay_workload_rewrites import read_cases, run_cases


def audit(archive, binary, jar, java, rule="having", *, soar_build="historical", replay=None):
    binary_hash = require_binary(binary, soar_build)
    if sha(archive) != ARCHIVE:
        raise ValueError("wrong upstream build")
    function, lines = {
        "having": ("TestRewriteHaving", [218, 222, 226]),
        "or2in": ("TestRewriteOr2In", [720, 725, 730, 734, 738, 742, 746]),
    }[rule]
    cases = [c for c in read_cases(archive)[0] if c.function == function]
    if [c.line for c in cases] != lines:
        raise ValueError("fixture inventory changed")
    rows = []
    def check(_, case, rules, status, steps, outputs):
        changed=case.line not in (725,730)
        if status != ("CANDIDATE_GENERATED" if changed else "NO_APPLICABLE_REWRITE") or steps != [
                rule + (":CANDIDATE_GENERATED" if changed else ":RULE_PRECONDITION_NOT_MET")]:
            raise ValueError((case.line, status, steps))
        original, = case.sql
        if len(outputs) != int(changed): raise ValueError((case.line,outputs))
        local=outputs[0] if changed else original
        golden, = case.want
        with tempfile.TemporaryDirectory() as cwd:
            def fixed(rule, sql):
                return subprocess.check_output([str(binary.resolve()), "-online-dsn=", "-test-dsn=",
                    "-report-type=rewrite", "-rewrite-rules="+rule, "-query", sql], cwd=cwd, text=True, timeout=30).strip()
            if replay is None:
                reference = fixed(rule, original)
            else:
                reference = replay[case.line]["fixedStdout"]
            if reference != golden or fixed("standard", local) != reference:
                raise ValueError((case.line, reference, local))
        rows.append(dict(line=case.line, original=original, localPreview=local if changed else None,
                         fixedOutput=reference, sameAfterFixedStandard=True))
    run_cases(cases, jar, java, check, extra_consent={rule})
    return dict(commit=COMMIT, jarSha256=sha(jar), soarSha256=binary_hash, executed=False, cases=rows)


if __name__ == "__main__":
    p=argparse.ArgumentParser(description=__doc__)
    for name in ("archive", "binary", "jar"): p.add_argument(name, type=Path)
    p.add_argument("--rule",choices=["having","or2in"],default="having")
    p.add_argument("--java",default="java")
    print(json.dumps(audit(**vars(p.parse_args())),indent=2))
