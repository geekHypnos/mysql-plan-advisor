import json
import unittest
from pathlib import Path

from check_live_indexes import VERSIONS, audit, matrix, join_references, grouping_references

ROOT = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-index-policy"


class LiveIndexesTest(unittest.TestCase):
    def test_both_versions_same_build(self):
        build = json.loads((ROOT / "integration.json").read_text())["jarSha256"]
        for version in VERSIONS:
            result = audit(ROOT, version, build)
            self.assertEqual({"MATCH": 33, "MISMATCH": 4, "UNCOMPARABLE": 2}, result["catalog-boundaries"])
            self.assertEqual({"MATCH": 7}, result["recursive-index"])
            with self.assertRaises(ValueError):
                audit(ROOT, version, "different")

    def test_reject_missing_rows_or_misleading_status(self):
        for ordinal, change in [
            (111, lambda row: row["comparison"].update(missing=[])),
            (133, lambda row: row["comparison"].update(status="MATCH")),
            (135, lambda row: row.update(verificationReason="EXECUTED")),
            (130, lambda row: row["catalogTables"][0]["actions"][0].update(executed=True)),
            (138, None),
        ]:
            with self.subTest(ordinal=ordinal):
                data = json.loads((ROOT / "8.0.20-catalog-boundaries.json").read_text())
                item = next(r for r in data["cases"] if r["ordinal"] == ordinal)
                if change:
                    change(item)
                else:
                    data["cases"].remove(item)
                with self.assertRaises(ValueError):
                    matrix(data, True)

    def test_comparison_only_outer_keys(self):
        folder = ROOT.with_name("2026-12-12-outer-reference")
        build = "0c0bf22f586b7efa13a2b80b91c90dc4ec54239f5c00572c8436ae743ad85f29"
        for version in VERSIONS:
            data = json.loads((folder / (version + ".json")).read_text())
            self.assertEqual({"MATCH": 41, "MISMATCH": 2, "UNCOMPARABLE": 2},
                             join_references(data, version, build))
            row = next(r for r in data["cases"] if r["ordinal"] == 142)
            row["catalogTables"].extend(row["additionalFixedReferences"]["tables"])
            with self.assertRaises(ValueError):
                join_references(data, version, build)

    def test_alias_and_set_reference_is_not_physical(self):
        folder = ROOT.with_name("2026-12-12-binding-reference")
        build = "e1b392fee4d3110431e44f6c543ec0ff6a0370ffbccb17077db3fda4c4891c64"
        for version in VERSIONS:
            data = json.loads((folder / (version + ".json")).read_text())
            self.assertEqual({"MATCH": 52, "MISMATCH": 1, "UNCOMPARABLE": 2},
                             grouping_references(data, version, build))
            cases = {r["ordinal"]: r for r in data["cases"]}
            cases[151]["fixedReferenceView"] = cases[115]["fixedReferenceView"]
            with self.assertRaises(ValueError):
                grouping_references(data, version, build)
            del cases[151]["fixedReferenceView"]
            cases[146]["fixedReferenceView"]["tables"][0]["actions"][0]["columns"].reverse()
            with self.assertRaises(ValueError):
                grouping_references(data, version, build)

    def test_cross_table_reference_preserves_bindings_and_original_errors(self):
        folder = ROOT.with_name("2026-12-12-release-audit")
        build = json.loads((folder / "integration.json").read_text())["jarSha256"]
        for version in VERSIONS:
            data = json.loads((folder / (version + "-catalog-boundaries.json")).read_text())
            self.assertEqual({"MATCH": 62, "UNCOMPARABLE": 2},
                             grouping_references(data, version, build, union=True))
            cases = {r["ordinal"]: r for r in data["cases"]}
            for n in (156, 157):
                self.assertNotIn("fixedReferenceView", cases[n])
            for target, field, bad in [
                (cases[151]["fixedReferenceView"], "orderGuaranteed", True),
                (cases[151]["fixedReferenceView"]["displayBindings"][1], "physicalTable", "tickets"),
                (cases[151]["catalogTables"][0]["actions"][0], "columns", ["a", "b"]),
                (cases[133]["comparison"], "status", "MATCH"),
                (cases[134]["indexOnlyControl"], "soarExplain", True),
            ]:
                old = target[field]
                target[field] = bad
                with self.assertRaises(ValueError):
                    grouping_references(data, version, build, union=True)
                target[field] = old

    def test_index_effects_require_both_index_sets_and_measured_reads(self):
        from check_live_indexes import index_effects
        folder = ROOT.parent / "2026-12-12-index-effects"
        for version in VERSIONS:
            data = json.loads((folder / f"{version}-catalog-boundaries.json").read_text())
            self.assertEqual(25, sum(index_effects(data).values()))
            entry = data["indexEffects"][0]
            for side, field, bad in [
                ("physical", "indexes", entry["fixed"]["indexes"]),
                ("fixed", "multisetSha256", "0" * 64),
                ("baseline", "rowsExamined", None),
                ("physical", "plan", []),
            ]:
                old = entry[side][field]
                entry[side][field] = bad
                with self.assertRaises(ValueError):
                    index_effects(data)
                entry[side][field] = old
            data["indexEffects"].pop()
            with self.assertRaises(ValueError):
                index_effects(data)

    def test_nonempty_self_join_uses_same_index_sets(self):
        import hashlib
        folder = ROOT.parent / "2026-12-12-index-effects"
        for version in VERSIONS:
            data = json.loads((folder / f"{version}-catalog-boundaries.json").read_text())
            control = json.loads((folder / f"{version}-matching.json").read_text())
            self.assertEqual((version, data["jarSha256"], 148),
                             (control["mysql"], control["jarSha256"], control["ordinal"]))
            ref = next(r for r in data["indexEffects"] if r["ordinal"] == 148)
            for side in ("baseline", "fixed", "physical"):
                run = control["matchingRows"][side]
                self.assertEqual(ref[side]["indexes"], run["indexes"])
                self.assertEqual(2, run["resultRows"])
                self.assertEqual(hashlib.sha256(b"[1001, 1002]").hexdigest(), run["multisetSha256"])
                self.assertTrue(run["plan"] and run["rowsExamined"] >= 2)

    def test_self_join_replaces_three_separate_keys_without_mixing_aliases(self):
        from check_live_indexes import index_effects
        folder = ROOT.parent / "2026-12-12-self-join"
        for version in VERSIONS:
            doc = json.loads((folder / f"{version}-catalog-boundaries.json").read_text())
            grouping_references(doc, version, doc["jarSha256"], union=True)
            self.assertEqual({"physicalFewer": 14, "equal": 11}, index_effects(doc))
            row = next(r for r in doc["cases"] if r["ordinal"] == 148)
            row["catalogTables"][0]["actions"][0]["sources"][0]["alias"] = "x"
            with self.assertRaises(ValueError):
                grouping_references(doc, version, doc["jarSha256"], union=True)

    def test_outer_self_join_references_preserve_binding_order_and_coverage(self):
        from check_live_indexes import alias_joins
        folder = ROOT.parent / "2026-12-12-join-edges"
        for version in VERSIONS:
            old = json.loads((folder / f"{version}-alias-before.json").read_text())
            new = json.loads((folder / f"{version}-catalog-boundaries.json").read_text())
            self.assertNotEqual(old["jarSha256"], new["jarSha256"])
            for field in ("mysql", "soarSha256", "sourceSnapshotSha256", "sourceUnchanged"):
                self.assertEqual(old[field], new[field])
            self.assertEqual({"physical": {"MATCH": 2, "MISMATCH": 10}, "comparisonOnly": 12},
                             alias_joins(new["aliasJoins"]))
            for a, b in zip(old["aliasJoins"], new["aliasJoins"], strict=True):
                self.assertEqual(a["sqlSha256"], b["sqlSha256"])
                self.assertCountEqual(a["upstreamIndexCases"], b["upstreamIndexCases"])
                self.assertEqual(a["catalogTables"], b["catalogTables"])
                self.assertEqual(a["comparison"], b["comparison"])
                self.assertEqual("MATCH" if a["ordinal"] in (205, 206) else "MISMATCH",
                                 a.get("fixedComparison", a["comparison"])["status"])
            row = new["aliasJoins"][8]
            action = row["fixedReferenceView"]["tables"][0]["actions"][0]
            self.assertEqual(["a", "b", "c"], action["columns"])
            action["columns"] = ["a", "c", "b"]
            with self.assertRaises(ValueError):
                alias_joins(new["aliasJoins"])

    def test_correlated_case_requires_the_local_source_not_a_display_match(self):
        data=json.loads((ROOT/'8.0.20-catalog-boundaries.json').read_text())
        row=next(r for r in data['cases'] if r['ordinal']==116)
        with self.assertRaises(ValueError):
            matrix(data,True,correlated=True)
        row['comparison'].update(status='MISMATCH',extra=['`sakila`.`peers` `idx_a` (`a`)'])
        source=dict(queryBlock=1,alias='peers')
        action=dict(columns=['a'],sources=[source],executed=False,type='ADD_INDEX')
        row['catalogTables']=[dict(table='sakila.peers',actions=[action])]
        self.assertEqual(5,matrix(data,True,correlated=True)['MISMATCH'])
        with self.assertRaises(ValueError):
            matrix(data,True)
        source['queryBlock']=0
        with self.assertRaises(ValueError):
            matrix(data,True,correlated=True)
