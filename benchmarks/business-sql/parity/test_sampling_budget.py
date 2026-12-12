import json
from pathlib import Path
import unittest

from check_sampling_budget import audit


class BudgetTest(unittest.TestCase):
    def test_reconcile_and_reject_changed_counters_and_assumptions(self):
        folder = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-sampling-budget"
        for version in ("8.0.20", "8.0.44"):
            def read(kind):
                return json.loads((folder / f"{version}-{kind}.json").read_text())
            build = read("index-budget")["jarSha256"]
            audit(read("index-budget"), read("unique-sampling"), version, build)
            for change in (
                lambda b, r, f: b["configuredSampling"].pop(),
                lambda b, r, f: r.update(jarSha256="other"),
                lambda b, r, f: r["fixedRowBudget"][0].update(displayPercent=60),
                lambda b, r, f: f.update(serverFiveRowAggregates=1),
                lambda b, r, f: f["fiveRows"].update(counts=[dict(percent=50)]),
                lambda b, r, f: f["fiveRows"]["fixedPolicyAssumptions"][0].update(measured=True),
                lambda b, r, f: f["fiveRows"]["rankedAdvice"]["tables"].clear(),
                lambda b, r, f: f["fourRows"].update(maxRowsPerTable=8),
            ):
                with self.subTest(version=version, change=change):
                    budget, ref = read("index-budget"), read("unique-sampling")
                    fixed = next(c for c in budget["configuredSampling"] if c["config"] ==
                                 {"min-cardinality":50, "max-total-rows":4})
                    change(budget, ref, fixed)
                    with self.assertRaises(ValueError):
                        audit(budget, ref, version, build)
