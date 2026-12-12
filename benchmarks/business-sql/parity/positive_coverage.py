"""Count distinct registered diagnostic IDs, not dispatches, fixtures or implementation parity."""
import argparse
import csv
import json
from pathlib import Path
from check_levels import audit
from check_scope_controls import LIMITS, threshold_cases, unmasked_cases
from oracle import COMMIT


def coverage(registry, corpus, thresholds, unmasked):
    audit(corpus["fixtures"])
    if len(corpus["fixtures"]) != 349 or corpus["commit"] != COMMIT:
        raise ValueError("not the full pinned default corpus")
    seen = {r["id"] for row in corpus["fixtures"] for report in row["upstream"] for r in report["rules"]} & registry
    default = len(seen)
    if thresholds.get("sharedConfig") != LIMITS or unmasked.get("ignoreRules") != ["SUB.001"]:
        raise ValueError("control policy mismatch")
    for report, cases in [(thresholds, threshold_cases()), (unmasked, unmasked_cases())]:
        if report["commit"] != COMMIT or report["jarSha256"] != corpus["jarSha256"]:
            raise ValueError("mixed release artifacts")
        for row, (sql, scope, expected) in zip(report["controls"], cases, strict=True):
            if (row["input"] != sql or set(row["checked"]) != scope or
                row["fixed"] != expected.split() or row["local"] != row["fixed"] or
                set(row["verifiedLevels"]) != set(row["fixed"])):
                raise ValueError("invalid control: "+sql)
            seen.update(registry.intersection(row["fixed"]))
    return dict(registered=len(registry), defaultPositive=default, unionPositive=len(seen),
                notPositiveInTheseReports=sorted(registry-seen))


if __name__ == "__main__":
    here = Path(__file__).resolve().parent
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("corpus", type=Path)
    args = p.parse_args()
    load = lambda path: json.loads(path.read_text())
    with (here/"diagnostics.csv").open() as f:
        registry = {r["规则"] for r in csv.DictReader(f)}
    print(json.dumps(coverage(registry,load(args.corpus),load(here/"threshold-controls.json"),
                              load(here/"unmasked-controls.json")),indent=2))
