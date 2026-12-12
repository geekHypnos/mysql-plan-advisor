import json
import unittest
from pathlib import Path

from check_rewrite_lifecycle import SAMPLES, validate
from check_surface import INPUT, check_labels, check_report, samples
from oracle_rewrites import BINARY, COMMIT, sha

ROOT = Path(__file__).parent.parent / "acceptance/2026-12-12-surface"


def read(name):
    return json.loads((ROOT / name).read_text())


class SurfaceTest(unittest.TestCase):
    def test_actual_format_step_and_second_pass(self):
        before, after = read("before.json"), read("after.json")
        self.assertNotEqual(before["jarSha256"], after["jarSha256"])
        self.assertEqual(14, sum(r["matched"] for r in before["rows"]))
        self.assertEqual([23, 27, 29, 34], [r["line"] for r in before["rows"] if r["repeated"]])
        for data in (before, after):
            self.assertEqual((COMMIT, BINARY, sha(INPUT)),
                             (data["commit"], data["soarSha256"], data["inputSha256"]))
        self.assertEqual(34, len(samples()))
        for i, ((rules, end, sql), old, row) in enumerate(zip(samples(), before["rows"], after["rows"], strict=True), 1):
            self.assertEqual((i, old["fixed"]), (row["line"], row["fixed"]))
            self.assertTrue(row["matched"], i)
            unchanged = i in (22, 29, 30)
            self.assertEqual(int(not unchanged), len(row["local"]))
            count = len(rules.split(","))
            self.assertEqual(["RULE_PRECONDITION_NOT_MET" if unchanged else "CANDIDATE_GENERATED"] * count, row["steps"])
            self.assertEqual([], row["repeated"])
            self.assertEqual(["RULE_PRECONDITION_NOT_MET"] * count, row["secondSteps"])
            if "delimiter" in rules:
                actual = sql if unchanged else row["local"][0]
                self.assertTrue(actual.endswith(end))
                if rules == "delimiter":
                    self.assertEqual(row["fixed"], actual)

    def test_surface_evidence_must_match_build_and_include_second_run(self):
        report = read("after.json")
        build = report["jarSha256"]
        groups = check_report(report, build)
        self.assertEqual([24, 14], [len(groups[k]) for k in ("standard", "delimiter")])
        with self.assertRaises(ValueError):
            check_report(report, "other")
        report["rows"][1]["secondSteps"] = []
        with self.assertRaises(ValueError):
            check_report(report, build)

    def test_projection_labels_and_lifecycle(self):
        build = read("after.json")["jarSha256"]
        lifecycle = read("lifecycle.json")
        self.assertEqual(build, lifecycle["jarSha256"])
        self.assertCountEqual(SAMPLES, [row["rule"] for row in lifecycle["cases"]])
        for row in lifecycle["cases"]:
            validate(row)
        for version in ("8.0.20", "8.0.44"):
            live = read(version + "-select-effects.json")
            self.assertEqual((version, build, BINARY), (live["mysql"], live["jarSha256"], live["soarSha256"]))
            rows = live["formatLabels"]
            self.assertEqual([21, 22, 23, 24, 25], check_labels(rows))
            rows[1]["localLabels"] = ["a + b"]
            with self.assertRaises(ValueError):
                check_labels(rows)
