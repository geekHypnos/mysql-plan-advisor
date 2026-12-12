"""Compare semantic-consent workload previews with the pinned dmlorderby callback."""
import argparse
import subprocess
import tempfile
from pathlib import Path
from types import SimpleNamespace
from oracle_rewrites import BINARY, sha
from replay_workload_rewrites import run_cases

CASES = [
    ("UPDATE t SET flag=? WHERE (a IN (SELECT k FROM u ORDER BY u.k) OR NOT EXISTS (SELECT 1 FROM v ORDER BY v.z)) AND NOT EXISTS (SELECT k FROM w ORDER BY k LIMIT 1) ORDER BY id", True),
    ("DELETE FROM t WHERE a NOT IN (SELECT k FROM w ORDER BY k)", True),
    ("DELETE FROM t WHERE NOT EXISTS (SELECT 1 FROM w ORDER BY k LIMIT 1)", False),
]

def check(binary, jar, java, fixtures=CASES, sdk_rule="DML_ORDER_ACCEPT_ORDER_INDEPENDENT", fixed_rule="dmlorderby"):
    if sha(binary) != BINARY:
        raise ValueError("wrong fixed SOAR binary")
    cases = [SimpleNamespace(function="membership", line=i, sql=[sql], want=[sql],
                             rules=[sdk_rule], schema=None)
             for i, (sql, _) in enumerate(fixtures)]
    with tempfile.TemporaryDirectory() as tmp:
        def fixed(rule, sql):
            return subprocess.check_output([str(binary.resolve()), "-online-dsn=", "-test-dsn=",
                "-report-type=rewrite", "-rewrite-rules="+rule, "-query", sql], cwd=tmp, text=True, timeout=30).strip()
        def compare(i, case, rules, status, steps, outputs):
            sql, changed = fixtures[i]
            if len(outputs) != int(changed) or fixed("standard", outputs[0] if changed else sql) != fixed(fixed_rule, sql):
                raise ValueError((sql, status, outputs))
        run_cases(cases, jar, java, compare)
    print(f"{len(fixtures)} {fixed_rule} controls matched; no SQL executed")

if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("binary", type=Path)
    p.add_argument("jar", type=Path)
    p.add_argument("--java", default="java")
    check(**vars(p.parse_args()))
