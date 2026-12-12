import json
from pathlib import Path
import unittest

from audit_release_rows import final_pairs
from audit_statement_diagnostics import grammar_evidence
from check_registry import examples, metadata

ROOT = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-registry"


class RegisteredExamplesTest(unittest.TestCase):
    def test_registration_is_not_a_positive_assertion(self):
        data = json.loads((ROOT / "registry.json").read_text())
        rows = examples(data, data["jarSha256"], "registry")
        self.assertEqual(125, len(rows))
        self.assertEqual(96, sum(row["registryExampleTriggeredOwnRule"] for row in rows.values()))
        self.assertFalse(rows["JOI.003"]["registryExampleTriggeredOwnRule"])
        data["rows"][0]["localRules"] = [["unverified", "L0"]]
        with self.assertRaises(ValueError):
            examples(data, data["jarSha256"], "registry")

    def test_reject_bad_grammar_span_and_mixed_build(self):
        data = json.loads((ROOT / "grammar.json").read_text())
        self.assertEqual(113, len(examples(data, data["jarSha256"], "grammar")))
        with self.assertRaises(ValueError):
            examples(data, "wrong", "grammar")
        row = next(r for r in data["rows"] if r["grammarSpans"])
        row["grammarSpans"] = [[0,99999]]
        with self.assertRaises(ValueError):
            examples(data, data["jarSha256"], "grammar")

    def test_utf16_span_and_not_server_error(self):
        loc = {"source":"example.query","span":{"start":2,"end":3}}
        hit = {"code":"ERR.000","locations":[loc],"observedServerError":False}
        self.assertEqual([[2,3]], grammar_evidence("😀)", [hit]))
        hit["observedServerError"] = True
        with self.assertRaises(ValueError):
            grammar_evidence("😀)", [hit])
        hit["observedServerError"] = False
        loc["span"]["start"] = 1
        with self.assertRaises(ValueError):
            grammar_evidence("😀)", [hit])

    def test_isolation_requires_the_actual_other_codes_and_both_polarities(self):
        data = json.loads((ROOT / "isolated.json").read_text())
        self.assertEqual(116, len(final_pairs(data, isolated=True)))
        data["cases"][0]["flags"] = []
        with self.assertRaises(ValueError):
            final_pairs(data, isolated=True)
        del data["cases"][0]
        with self.assertRaises(ValueError):
            final_pairs(data, isolated=True)

    def test_dictionary_controls_reject_missing_negative_or_sample_execution(self):
        for v in ("8.0.20", "8.0.44"):
            data = json.loads((ROOT / (v + "-plan-dispatch.json")).read_text())["metadataPairs"]
            metadata(data)
            with self.assertRaises(ValueError):
                metadata(dict(data, sampleExecutions=1))
            with self.assertRaises(ValueError):
                metadata(dict(data, showCreateReads=0))
            data["cases"].pop()
            with self.assertRaises(ValueError):
                metadata(data)

    def test_alias_locations_are_in_the_original_query(self):
        from audit_statement_diagnostics import source_spans
        loc = {"source":"example.query","span":{"start":2,"end":10}}
        hit = {"code":"ALI.003","locations":[loc]}
        self.assertEqual([[2,10]], source_spans("😀a AS `a`", [hit], "ALI.003"))
        loc["source"] = "fingerprint"
        with self.assertRaises(ValueError):
            source_spans("😀a AS `a`", [hit], "ALI.003")

    def test_pinned_alias_comparisons_and_evidence(self):
        import hashlib
        root = ROOT.parent / "2026-12-12-aliases"
        report = json.loads((root / "aliases.json").read_text())
        previous = json.loads((root / "before.json").read_text())
        cases = (Path(__file__).parent / "direct/alias-cases.txt").read_text().splitlines()
        self.assertEqual((52, 32, 52), (len(cases), previous["matched"], report["matched"]))
        for i,(sql, old, row) in enumerate(zip(cases,previous["rows"],report["rows"],strict=True),1):
            self.assertEqual(hashlib.sha256(sql.encode()).hexdigest(), row["inputSha256"])
            self.assertEqual(old["inputSha256"], row["inputSha256"])
            self.assertEqual(old["fixedRules"], row["fixedRules"])
            self.assertEqual(row["fixedRules"], row["localRules"])
            self.assertEqual({k for k,_ in row["fixedRules"] if k.startswith("ALI.")},set(row["aliasSpans"]))
            for code, spans in row["aliasSpans"].items():
                self.assertTrue(spans)
                for a,b in spans:
                    self.assertTrue(0 <= a < b <= len(sql))
                    if code == "ALI.003":
                        self.assertIn(" ",sql[a:b])
                        if i in (26,44):
                            self.assertEqual("`a``b` AS `a``b`",sql[a:b])

    def test_membership_evidence_and_union_order_boundaries(self):
        import hashlib
        root = ROOT.parent / "2026-12-12-membership"
        report = json.loads((root / "membership.json").read_text())
        previous = json.loads((root / "before.json").read_text())
        cases = (Path(__file__).parent / "direct/membership-cases.txt").read_text().splitlines()
        self.assertEqual((103, 68, 103), (len(cases), previous["matched"], report["matched"]))
        fragments = {}
        tracked = {"ARG.001","ARG.002","ARG.004","ARG.005","ARG.011","CLA.009","SUB.001","SUB.006"}
        for i,(sql, old, row) in enumerate(zip(cases,previous["rows"],report["rows"],strict=True),1):
            self.assertEqual(hashlib.sha256(sql.encode()).hexdigest(), row["inputSha256"])
            self.assertEqual(old["inputSha256"], row["inputSha256"])
            self.assertEqual(old["fixedRules"], row["fixedRules"])
            self.assertEqual(row["fixedRules"], row["localRules"])
            self.assertEqual({k for k,_ in row["fixedRules"]} & tracked, set(row["predicateSpans"]))
            raw = sql.encode("utf-16-le")
            fragments[i] = {}
            for code, spans in row["predicateSpans"].items():
                self.assertTrue(spans)
                for a,b in spans:
                    self.assertTrue(0 <= a < b <= len(raw)//2)
                fragments[i][code] = [raw[a*2:b*2].decode("utf-16-le") for a,b in spans]
        large = "IN (1,2,3,4,5,6,7,8,9,10,11)"
        self.assertEqual({}, fragments[2])
        self.assertEqual({"ARG.005":["id "+large]}, fragments[3])
        self.assertEqual({"ARG.011":["id NOT "+large]}, fragments[4])
        self.assertEqual({"ARG.005":["k "+large]}, fragments[14])
        self.assertEqual({"ARG.004":["k IN (NULL)"]}, fragments[15])
        self.assertEqual({"ARG.004":["id IN (NULL)"]}, fragments[63])
        self.assertEqual({"ARG.005":["id "+large]}, fragments[64])
        for i in (52,53,61,62,68,71,73,77,81):
            self.assertEqual({}, fragments[i], i)
        for i in (66,67):
            self.assertEqual({"ARG.004":["id IN (NULL)"]}, fragments[i])
        for i in (93,95):
            self.assertEqual(["k","id+1 AS k"], fragments[i]["CLA.009"])
