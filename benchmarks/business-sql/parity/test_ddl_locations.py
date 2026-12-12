import copy
import json
import unittest
from pathlib import Path

from audit_ddl_locations import changes, collisions
from check_direct_pairs import check_inactive, validate, verify

ROOT = Path(__file__).resolve().parent.parent / "acceptance"
CURRENT = ROOT / "2026-12-12-ddl-locations"


class DdlEvidenceTest(unittest.TestCase):
    def test_only_source_span_may_change(self):
        sql = "CREATE TABLE t (a INT, b INT)"
        def hit(col):
            start = sql.index(col)
            return dict(code="COL.005", severity="L1", locations=[dict(
                metric="fragment", source="example.query", span=dict(start=start, end=start+1))])
        before = [hit("t"), hit("t")]
        after = [hit("a"), hit("b")]
        self.assertEqual((1, 0), (collisions(before), collisions(after)))
        self.assertEqual(2, len(changes(sql, before, after)))
        with self.assertRaises(ValueError):
            changes(sql, before, after[:1])
        broken = copy.deepcopy(after)
        broken[0]["locations"][0]["span"]["end"] = len(sql)+1
        with self.assertRaises(ValueError):
            changes(sql, before, broken)
        after[1]["severity"] = "L2"
        with self.assertRaises(ValueError):
            changes(sql, before, after)

    def test_separate_runs_and_no_silent_deduplication(self):
        data = json.loads((CURRENT / "ddl-locations.json").read_text())
        for path, key, jar in [(ROOT / "2026-12-12-workload", "previousDiagnostics", "previousJarSha256"),
                               (CURRENT, "diagnostics", "jarSha256")]:
            run = json.loads((path / "offline-repeat.json").read_text())
            self.assertEqual([data[key]] * 2, run["files"]["diagnostics.json"])
            self.assertEqual(data[jar], run["jarSha256"])
        self.assertEqual((79, 0), (data["duplicatesBefore"], data["duplicatesAfter"]))
        self.assertEqual((140, 411), (len(data["rows"]), sum(map(len, data["rows"].values()))))
        self.assertEqual(953, data["totals"]["workloadFindings"])

    def test_inactive_joins_must_keep_independent_findings(self):
        record = json.loads((CURRENT / "callbacks.json").read_text())
        rows = record["inactiveJoins"]
        hits = record["inactiveCallbacks"]
        check_inactive(rows, hits)
        with self.assertRaises(ValueError):
            check_inactive(rows, hits[:-1])
        rows[0]["upstream"].clear()
        rows[0]["workload"].clear()
        with self.assertRaises(ValueError):
            check_inactive(rows, hits)

    def test_direct_callbacks_have_both_polarities_levels_and_locations(self):
        record = json.loads((CURRENT / "callbacks.json").read_text())
        self.assertEqual(116, len(verify(CURRENT, record["jarSha256"])))
        pairs = json.loads((CURRENT / "isolated.json").read_text())
        self.assertEqual(12, record["nonzeroPositions"])
        self.assertCountEqual(["KEY.010", "RES.008", "ALI.002", "TBL.003", "TBL.007"], record["parseErrors"])
        for index, field, value in [(0, "severity", "L99"), (1, "code", pairs["cases"][1]["rule"]),
                                    (0, "position", 99999)]:
            hits = copy.deepcopy(record["callbacks"])
            hits[index][field] = value
            with self.assertRaises(ValueError):
                validate(pairs, hits)
