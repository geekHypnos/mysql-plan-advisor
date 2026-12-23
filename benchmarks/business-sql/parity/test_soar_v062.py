import copy
import json
import unittest
from pathlib import Path

import soar_v062 as gate
from check_subquery_previews import verify_recorded


class SoarV062Test(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.docs = gate.history()
        cls.jar = Path(__file__)  # file identity only, never executed
        cls.report = gate.summary(cls.docs, gate.sha(cls.jar))

    def test_ledger_does_not_merge_categories_or_count_duplicates(self):
        rows = self.report["historicalLedger"]
        entries = [(r["category"], r["key"]) for r in rows]
        gate.identities(entries, rows)
        for changed in (entries[1:], entries + entries[:1], entries[1:] + entries[1:2],
                        entries[1:] + [("dispatch", entries[0][1])]):
            with self.assertRaises(ValueError):
                gate.identities(changed, rows)

    def test_raw_output_not_just_release_classification(self):
        raw = self.docs["rewrite-cli-offline.json"]
        report = copy.deepcopy(self.docs["rewrite-inputs.json"])
        report["soarBinarySha256"] = gate.REBUILT
        for row, original in zip(report["fixtures"], raw["fixtures"], strict=True):
            row["fixedStdout"] = original["fixedStdout"]
        gate.verify_replay(report, self.docs)
        for key in ("inputSha256", "fixedStdout", "exitCode", "upstreamVsInput", "rules", "localSteps"):
            bad = copy.deepcopy(report)
            bad["fixtures"][0][key] = None
            with self.assertRaises(ValueError):
                gate.verify_replay(bad, self.docs)

    def test_explicit_formatter_identity_on_read(self):
        preview = copy.deepcopy(self.docs["subquery-references.json"])
        live = json.loads((gate.RELEASE / "8.0.20-subqueries.json").read_text())
        args = preview, live, preview["jarSha256"], "8.0.20"
        verify_recorded(*args)
        preview["formatterSha256"] = gate.REBUILT
        with self.assertRaises(ValueError):
            verify_recorded(*args)
        verify_recorded(*args, soar_build=gate.REBUILD_NAME)
        preview["formatterSha256"] = gate.REBUILT[:8]
        with self.assertRaises(ValueError):
            verify_recorded(*args, soar_build=gate.REBUILD_NAME)

    def test_separate_denominators_and_no_private_payload(self):
        doc = self.report
        gate.verify(doc, self.jar)
        self.assertEqual([188, 90, 23, 58], [len(doc[k]) for k in ("historicalLedger", "replay", "lifecycle", "focus")])
        self.assertEqual(50, sum(r["preview"] == "STANDARD_EQUAL" for r in doc["focus"]))
        replay = {r["inputSha256"] for r in doc["replay"]}
        self.assertEqual(13, sum(r["inputSha256"] in replay for r in doc["focus"]))
        for marker in ("candidateSql", "fixedStdout", "private_fixture", "SELECT ", "jdbc:mysql"):
            self.assertNotIn(marker, json.dumps(doc))
        for change in (
                lambda d: d.update(soarBinarySha256=gate.BINARY),
                lambda d: d.update(jarSha256="other"),
                lambda d: d["focus"][-1].update(mode="fixed-cli"),
                lambda d: d["focus"][0].update(line=594),
                lambda d: d["replay"].pop(),
                lambda d: d["lifecycle"].pop("having"),
                lambda d: d.update(liveMysql=True),
                lambda d: d.update(candidateSql="secret")):
            bad = copy.deepcopy(doc)
            change(bad)
            with self.assertRaises(ValueError):
                gate.verify(bad, self.jar)
