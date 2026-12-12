"""Check exactly which inputs the pinned merge callback silently omits on its own golden batch."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path
from oracle_rewrites import ARCHIVE, COMMIT, sha
from replay_workload_rewrites import read_cases, digest


def audit(archive, probe):
    if sha(archive) != ARCHIVE:
        raise ValueError("wrong source archive")
    case, = [c for c in read_cases(archive)[0] if c.function == "TestMergeAlterTables"]
    with tempfile.TemporaryDirectory() as d:
        output = subprocess.check_output([str(probe.resolve())], cwd=d, input=json.dumps(case.sql),
                                         text=True, timeout=30)
    # Fixed Go logging writes debug records to stdout before our one JSON record.
    result = json.loads(output.splitlines()[-1])
    groups = result["Batch"]
    if [groups[k].rstrip("\n") for k in sorted(groups)] != case.want:
        raise ValueError("direct batch differs from pinned Go golden")
    sources = {target: [] for target in groups}
    skipped = []
    for n, (sql, single) in enumerate(zip(case.sql, result["Singles"], strict=True), 1):
        if not single:
            skipped.append(dict(statementNumber=n, sql=sql))
        else:
            target, = single
            sources[target].append(n)
    if [s["statementNumber"] for s in skipped] != [9, 12, 13, 14]:
        raise ValueError("unexpected coverage by fixed callback")
    return dict(commit=COMMIT, inputSha256=digest(case.sql), probeSha256=sha(probe),
                sourceCount=len(case.sql), groups=groups, contributingStatementNumbers=sources,
                omitted=skipped, equalsPinnedGolden=True, executed=False)


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ("archive", "probe"):
        parser.add_argument(name, type=Path)
    print(json.dumps(audit(**vars(parser.parse_args())), indent=2))
