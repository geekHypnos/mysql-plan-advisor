import unittest
from oracle_rewrites import compare

class CompareTest(unittest.TestCase):
    def test_lexical_not_semantic(self):
        self.assertEqual("EXACT",compare("SELECT 1","SELECT 1"))
        self.assertEqual("LEXICAL",compare("SELECT 1;","select 1"))
        for a,b in [("SELECT 'A'","SELECT 'a'"),("SELECT a","SELECT A"),
                    ("SELECT a,b","SELECT b,a"),("SELECT 1;SELECT 2","SELECT 2;SELECT 1")]:
            self.assertEqual("DIFFERENT",compare(a,b))
        self.assertEqual("UNCLASSIFIED_TOKENS",compare("SELECT /* keep */ 1","SELECT 1"))

    def test_or_write_previews_require_a_complete_candidate_or_an_explicit_miss(self):
        import json
        from pathlib import Path
        from oracle_rewrites import BINARY, COMMIT
        here = Path(__file__).resolve().parent
        root = here.parent / "acceptance/2026-12-12-or-writes"
        before = json.loads((root / "before.json").read_text())
        after = json.loads((root / "after.json").read_text())
        inputs = (here / "direct/or-write-cases.txt").read_text().splitlines()
        self.assertEqual((26, 4, 26), (len(inputs), before["matched"], after["matched"]))
        for report in (before, after):
            self.assertFalse(report["executed"])
            self.assertEqual((COMMIT,BINARY), (report["commit"],report["soarSha256"]))
        for i,(sql,old,row) in enumerate(zip(inputs,before["rows"],after["rows"],strict=True),1):
            self.assertEqual((i,sql,sql,old["fixed"]), (row["line"],old["sql"],row["sql"],row["fixed"]))
            self.assertTrue(row["matched"])
            self.assertEqual(row["fixed"],row["standard"])
            change = i not in (8,14,15,26)
            self.assertEqual(change,row["expectedChange"])
            self.assertEqual(int(change),len(row["local"]))
            self.assertEqual(["or2in:CANDIDATE_GENERATED" if change else "or2in:RULE_PRECONDITION_NOT_MET"],row["steps"])
            if change:
                # This corpus contains only unquoted, lowercase names and integer literals.
                local = row["local"][0].lower()
                if i in (17,19):
                    local = local.replace("dest (id)", "dest(id)")
                self.assertEqual(row["fixed"],local)
            else:
                self.assertEqual(sql,row["fixed"])

    def test_three_way_or_effects_and_rollback(self):
        import json
        from pathlib import Path
        from check_or_writes import check_effects
        root = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-or-writes"
        build = json.loads((root / "after.json").read_text())["jarSha256"]
        for v in ("8.0.20","8.0.44"):
            raw = (root / f"{v}-preview-dml.json").read_text()
            doc = json.loads(raw)
            self.assertEqual((v,build), (doc["mysql"],doc["jarSha256"]))
            self.assertEqual(22,len(check_effects(doc["orWriteEffects"])))
            for change in (
                lambda d,r: d.update(fixtureSha256="other"),
                lambda d,r: d["cases"].pop(),
                lambda d,r: r[1].update(rollbackChecked=False),
                lambda d,r: r[11].update(targetRows=r[13]["targetRows"][:-1]),
                lambda d,r: r[20].update(compared=2),
                lambda d,r: r[24].update(affected=4),
                lambda d,r: r[25].update(resultRows=2),
            ):
                d=json.loads(raw)["orWriteEffects"]
                change(d,{r["line"]:r for r in d["cases"]})
                with self.assertRaises(ValueError):
                    check_effects(d)

    def test_subquery_reference_is_not_a_verified_candidate(self):
        import json
        from pathlib import Path
        from check_subquery_previews import references, PINS
        root=Path(__file__).resolve().parent.parent/"acceptance/2026-12-12-subquery-reference"
        preview=json.loads((root/"references.json").read_text())
        self.assertEqual(PINS,preview["references"])
        self.assertFalse(preview["executed"])
        for i,(ref,row) in enumerate(zip(references(),preview["cases"],strict=True),1):
            self.assertEqual((i,ref["fixed"],i not in (3,19)),(row["line"],row["fixed"],row["changed"]))
            self.assertEqual(int(row["changed"]),len(row["local"]))
            if row["changed"]:
                loc,=row["step"]["locations"]
                predicate=ref["input"][loc["start"]:loc["end"]]
                self.assertIn(" IN (SELECT",predicate)
                self.assertTrue(predicate.endswith(")"))
        for version in ("8.0.20","8.0.44"):
            live=json.loads((root/f"{version}.json").read_text())
            self.assertEqual((version,preview["jarSha256"]),(live["mysql"],live["jarSha256"]))
            self.assertEqual(28,len(live["cases"]))
            for i,row in enumerate(live["cases"],1):
                self.assertEqual(i,row["line"])
                self.assertTrue(row["checkedSameLabelsTypesRows"])
                self.assertEqual("ANALYZE_ONLY" if i==19 else "REWRITE_METADATA_ONLY",row["verification"])
                errno=1052 if i in (10,11,13,14,23,27) else 1054 if i in (2,18,20,21) else 0
                self.assertEqual(errno,row["fixedErrno"])
                if errno:
                    self.assertNotIn("fixed",row)
                elif i==28:
                    self.assertEqual([[1]],row["original"])
                    self.assertCountEqual([[1],[1],[2],[2],[None],[None]],row["fixed"])
                elif i in (1,4,5,6,7,12,15,16,17,25,26):
                    self.assertEqual(1,len(row["original"]))
                    self.assertEqual(row["original"]*2,row["fixed"])
                else:
                    self.assertCountEqual(row["original"],row["fixed"])

    def test_subquery_cross_build_and_duplicate_controls(self):
        import json
        from pathlib import Path
        from check_subquery_previews import verify_recorded
        root = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-index-effects"
        preview = json.loads((root / "subquery-references.json").read_text())
        build = preview["jarSha256"]
        for version in ("8.0.20", "8.0.44"):
            live = json.loads((root / (version + "-subqueries.json")).read_text())
            result = verify_recorded(preview, live, build, version)
            self.assertEqual({"equal": 6, "different": 12, "1052": 6, "1054": 4},
                             {key: len(value) for key, value in result.items()})
            with self.assertRaises(ValueError):
                verify_recorded(preview, live, "wrong", version)
            live["cases"][0]["fixed"].pop()
            with self.assertRaises(ValueError):
                verify_recorded(preview, live, build, version)

    def test_join_or_previews_preserve_null_extension_and_multiplicity(self):
        import json
        from pathlib import Path
        from check_or_writes import check_join_effects
        from oracle_rewrites import BINARY, COMMIT
        here = Path(__file__).resolve().parent
        root = here.parent / "acceptance/2026-12-12-or-joins"
        before = json.loads((root / "before.json").read_text())
        after = json.loads((root / "after.json").read_text())
        inputs = (here / "direct/or-join-cases.txt").read_text().splitlines()
        self.assertEqual((20, 4, 20), (len(inputs), before["matched"], after["matched"]))
        for report in (before, after):
            self.assertFalse(report["executed"])
            self.assertEqual((COMMIT, BINARY), (report["commit"], report["soarSha256"]))
        changed = []
        for i, (sql, old, row) in enumerate(zip(inputs, before["rows"], after["rows"], strict=True), 1):
            self.assertEqual((i, sql, sql, old["fixed"]), (row["line"], old["sql"], row["sql"], row["fixed"]))
            self.assertEqual(row["fixed"], row["standard"])
            self.assertTrue(row["matched"])
            self.assertEqual(i not in (2, 3, 9, 17), row["expectedChange"])
            self.assertEqual(int(row["expectedChange"]), len(row["local"]))
            if row["expectedChange"]:
                changed.append(i)
        for v in ("8.0.20", "8.0.44"):
            doc = json.loads((root / (v + "-preview-dml.json")).read_text())
            self.assertEqual((v, after["jarSha256"]), (doc["mysql"], doc["jarSha256"]))
            evidence = doc["orJoinEffects"]
            self.assertEqual(changed, check_join_effects(evidence))
            evidence["cases"][14]["rows"] = [[1], [2], [3]]
            with self.assertRaises(ValueError):
                check_join_effects(evidence)
