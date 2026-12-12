"""Replay the nine fixed countstar/or2in assertions without a schema; check why no candidate is emitted."""
import argparse
import json
from pathlib import Path
from oracle_rewrites import ARCHIVE, COMMIT, sha
from replay_workload_rewrites import digest, read_cases, run_cases

EXPECTED = {
    329: "AGGREGATE_GROUP_ORDINAL", 333: "UNRESOLVED_COUNT_QUALIFIER",
    720: "METADATA_REQUIRED", 725: "RULE_PRECONDITION_NOT_MET", 730: "RULE_PRECONDITION_NOT_MET",
    734: "METADATA_REQUIRED", 738: "METADATA_REQUIRED", 742: "METADATA_REQUIRED", 746: "METADATA_REQUIRED"
}


def audit(archive, jar, java):
    if sha(archive) != ARCHIVE:
        raise ValueError("wrong archive")
    cases = [c for c in read_cases(archive)[0] if c.function in {"TestRewriteCountStar", "TestRewriteOr2In"}]
    if sorted(c.line for c in cases) != sorted(EXPECTED):
        raise ValueError("fixture inventory changed")
    rows = []

    def observe(_, case, rules, status, steps, candidates):
        rule, = rules
        reason = EXPECTED[case.line]
        if candidates or status != "NO_APPLICABLE_REWRITE" or steps != [rule + ":" + reason]:
            raise ValueError((case.line, status, steps))
        rows.append(dict(line=case.line, inputSha256=digest(case.sql), rule=rule, offlineReason=reason))

    run_cases(cases, jar, java, observe)
    return dict(commit=COMMIT, archiveSha256=ARCHIVE, jarSha256=sha(jar), cases=rows)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("archive", type=Path)
    p.add_argument("jar", type=Path)
    p.add_argument("--java", default="java")
    print(json.dumps(audit(**vars(p.parse_args())), indent=2))
