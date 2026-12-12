import json
import unittest
from audit_release_rows import HERE, final_pairs, special_pairs


class ReleaseRowsTest(unittest.TestCase):
    def setUp(self):
        self.controls=json.loads((HERE/"balance-controls/diagnostic-pairs.json").read_text())
        self.balance=json.loads((HERE/"acceptance-balance.json").read_text())

    def test_all_active_diagnostics_have_disjoint_routes(self):
        active={r["key"] for r in self.balance["items"] if r["category"]=="diagnostics" and r["entry"]=="workload"}
        direct=set(final_pairs(self.controls))
        special=set(special_pairs(self.balance))
        self.assertFalse(direct & special)
        self.assertEqual(direct | special,active)

    def test_dropped_control(self):
        self.controls["cases"].pop()
        with self.assertRaises(ValueError):final_pairs(self.controls)

    def test_unrecorded_ignore_override(self):
        next(r for r in self.controls["cases"] if r["flags"])["flags"]=[]
        with self.assertRaises(ValueError):final_pairs(self.controls)

    def test_polarity(self):
        self.controls["cases"][0]["positive"]=False
        with self.assertRaises(ValueError):final_pairs(self.controls)

    def test_invalid_span(self):
        self.controls["cases"][0]["locations"][0]["span"]["start"]=-1
        with self.assertRaises(ValueError):final_pairs(self.controls)

    def test_mixed_build(self):
        self.balance["metadataCallbackReplay"]["jarSha256"]="other"
        with self.assertRaises(ValueError):special_pairs(self.balance)

    def test_replaced_callback(self):
        self.balance["textRouteReplay"]["callbackReferenceHashes"]["table-collate.jsonl"]="other"
        with self.assertRaises(ValueError):special_pairs(self.balance)

    def test_lifecycle_cannot_drop_rule_or_repeat_candidate(self):
        from audit_release_rows import rewrite_checks
        data=json.loads((HERE/"balance-controls/rewrite-lifecycle.json").read_text())
        build=self.balance["jarSha256"]
        self.assertEqual(len(rewrite_checks(data,build)),23)
        row=data["cases"].pop()
        with self.assertRaises(ValueError):rewrite_checks(data,build)
        data["cases"].append(row)
        row["repeat"]["outputs"]=["unexpected"]
        with self.assertRaises(ValueError):rewrite_checks(data,build)

    def test_semantic_confirmation_cannot_be_silently_skipped(self):
        from audit_release_rows import rewrite_checks
        data=json.loads((HERE/"balance-controls/rewrite-lifecycle.json").read_text())
        rule=next(r for r in data["cases"] if r["rule"]=="dmlorderby")
        rule["withoutConsent"]=rule["first"]
        with self.assertRaisesRegex(ValueError,"consent"):
            rewrite_checks(data,self.balance["jarSha256"])
