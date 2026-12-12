import unittest
from pathlib import Path
from unittest.mock import patch

import audit_build as audit

ROOT = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-release-audit"


class RepeatTest(unittest.TestCase):
    def setUp(self):
        self.report = audit.read(ROOT / "offline-repeat.json")
        self.build = self.report["jarSha256"]

    def test_missing_or_divergent_second_run(self):
        with patch.object(audit, "sha", lambda p: self.report["files"][str(p.relative_to(audit.HERE))][0]):
            audit.check_repeat(self.report, self.build)
            for pair in [[], ["a"*64], ["a"*64, "b"*64]]:
                self.report["files"]["diagnostics.json"] = pair
                with self.assertRaisesRegex(ValueError, "diagnostics.json"):
                    audit.check_repeat(self.report, self.build)

    def test_different_ledger_or_build(self):
        with self.assertRaisesRegex(ValueError, "wrong repeat build"):
            audit.check_repeat(self.report, "different")
        with patch.object(audit, "sha", return_value="different"):
            with self.assertRaises(ValueError):
                audit.check_repeat(self.report, self.build)
        del self.report["files"]["rewrites.json"]
        with self.assertRaisesRegex(ValueError, "partial repeat"):
            audit.check_repeat(self.report, self.build)


class RewriteOutcomeTest(unittest.TestCase):
    def test_reject_mislinked_input_and_missing_live_evidence(self):
        fixtures = audit.read(ROOT / "rewrite-inputs.json")["fixtures"]
        effects = audit.read(ROOT / "rewrite-index.json")
        controls = audit.read(audit.HERE / "balance-controls/rewrite-residuals.json")["cases"]
        expected = audit.read(ROOT / "evidence-index.json")["rewriteOutcomes"]
        self.assertEqual(expected, audit.classify_rewrites(fixtures, controls, effects))
        self.assertEqual(90, sum(map(len, expected.values())))
        for row in controls:
            original = row["inputSha256"]
            row["inputSha256"] = "different"
            with self.assertRaisesRegex(ValueError, "wrong input"):
                audit.classify_rewrites(fixtures, controls, effects)
            row["inputSha256"] = original
        effects["having"]["ids"].remove(218)
        with self.assertRaisesRegex(ValueError, "wrong input 218"):
            audit.classify_rewrites(fixtures, controls, effects)
