import unittest
from check_metadata_rewrites import LOCAL_ROUTES, check_routes


class MetadataRouteTest(unittest.TestCase):
    def fixture(self):
        rows = []
        for line, (rule, pieces, n) in LOCAL_ROUTES.items():
            row = dict(line=line, rule=rule, fragments=pieces.copy(), verification="REWRITE_METADATA_ONLY")
            if n is None:
                row["outcome"] = "EXACT_WRITE_PREVIEW_ONLY"
            else:
                row.update(outcome="SAME_LABELS_TYPES_AND_ROWS", resultRows=n)
            rows.append(row)
        return dict(jarSha256="build", localMetadataRoutes=rows)

    def test_accepts_all(self):
        check_routes(self.fixture(), "build")

    def test_incomplete_or_misleading_reports_fail(self):
        for change in (
            lambda d, r: d.update(jarSha256="stale"),
            lambda d, r: d.pop("localMetadataRoutes"),
            lambda d, r: r.__setitem__(1, r[0]),
            lambda d, r: r[2]["fragments"].pop(),
            lambda d, r: r[3].update(resultRows=0),
            lambda d, r: r[1].update(resultRows=99),
            lambda d, r: r[0].update(verification="NOT_ATTEMPTED"),
        ):
            with self.subTest(change=change):
                d = self.fixture()
                change(d, d["localMetadataRoutes"])
                with self.assertRaises(ValueError):
                    check_routes(d, "build")

    def test_write_chains_require_both_steps_and_exact_effects(self):
        import json
        from pathlib import Path
        root = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-write-projection"
        for version in ("8.0.20", "8.0.44"):
            raw = (root / f"{version}-metadata-rewrites.json").read_text()
            def verify(doc):
                check_routes(doc, doc["jarSha256"], require_write_projections=True)
            verify(json.loads(raw))
            for change in (
                lambda d,r: d.pop("writeProjectionRoutes"),
                lambda d,r: d["writeProjectionReads"].update(zeroRowProbes=8),
                lambda d,r: d["writeProjectionReads"].update(sampleExecutions=1),
                lambda d,r: d["localMetadataRoutes"][-1].update(candidate="unsafe"),
                lambda d,r: r[914]["steps"].pop(),
                lambda d,r: r[914]["steps"][1].update(inputSource="example.query"),
                lambda d,r: r[914]["steps"][0]["locations"][0].update(end=33),
                lambda d,r: r[915].update(affected=3),
                lambda d,r: r[915].update(rollbackChecked=False),
                lambda d,r: r[915].update(candidate=r[915]["expanded"]),
                lambda d,r: r[916].update(expanded="partial"),
                lambda d,r: r[917]["steps"][1].update(outputVersion=2),
                lambda d,r: r[917].update(line=914),
            ):
                with self.subTest(version=version, change=change):
                    doc = json.loads(raw)
                    change(doc, {row["line"]:row for row in doc["writeProjectionRoutes"]})
                    with self.assertRaises(ValueError):
                        verify(doc)

    def test_count_blocks_preserve_binding_null_extension_and_labels(self):
        import json
        from pathlib import Path
        from check_metadata_rewrites import check_count_blocks
        root = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-count-blocks"
        for version in ("8.0.20","8.0.44"):
            raw = (root / (version+"-metadata-rewrites.json")).read_text()
            check_count_blocks(json.loads(raw))
            for change in (
                lambda d,r: d.pop("countBlockRoutes"),
                lambda d,r: d["countBlockReads"].update(sampleExecutions=1),
                lambda d,r: r[918].update(rows=[[3,3]]),
                lambda d,r: r[918].update(candidate=r[918]["candidate"].replace("COUNT(r.id)","COUNT(*)")),
                lambda d,r: r[919]["step"]["locations"].pop(),
                lambda d,r: r[920]["step"]["locations"][0].update(start=r[920]["original"].rindex("x.k")),
                lambda d,r: r[920].update(candidate=r[920]["candidate"].replace("COUNT(x.k)","COUNT(*)")),
                lambda d,r: r[921].update(labels=["COUNT(*)"]),
                lambda d,r: r[922].update(unsafeCount=2),
                lambda d,r: r[922].update(candidate="unsafe"),
            ):
                with self.subTest(version=version,change=change):
                    doc = json.loads(raw)
                    change(doc, {r["line"]:r for r in doc["countBlockRoutes"]})
                    with self.assertRaises(ValueError):
                        check_count_blocks(doc)

    def test_select_chains_bind_to_latest_successful_version(self):
        import json
        from pathlib import Path
        root = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-select-projections"
        for version in ("8.0.20", "8.0.44"):
            raw = (root / f"{version}-metadata-rewrites.json").read_text()
            def verify(doc):
                check_routes(doc, doc["jarSha256"], require_select_projections=True)
            verify(json.loads(raw))
            for change in (
                lambda d,r: (d.pop("selectProjectionRoutes"), d.pop("selectProjectionReads")),
                lambda d,r: d["selectProjectionReads"]["countstar,star2columns"].update(definitions=6),
                lambda d,r: d["selectProjectionReads"]["distinctstar,star2columns"].update(explains=1),
                lambda d,r: r[923]["steps"].reverse(),
                lambda d,r: r[923]["versions"].pop(0),
                lambda d,r: r[924]["steps"][1].update(outputVersion=2),
                lambda d,r: r[924]["unsafeRows"].pop(),
                lambda d,r: r[925]["steps"][1]["locations"][0].update(start=r[925]["original"].index("y.id")),
                lambda d,r: r[926]["steps"][1].update(reasonCode="CANDIDATE_GENERATED"),
                lambda d,r: r[926].pop("unsafeRows"),
                lambda d,r: r[927].update(labels=["COUNT(*)"]),
                lambda d,r: r[928]["steps"][1].update(inputVersion=1),
                lambda d,r: r[929]["steps"][2].update(inputSource="example.query"),
                lambda d,r: r[929]["steps"][2]["locations"].pop(),
            ):
                with self.subTest(version=version, change=change):
                    doc = json.loads(raw)
                    change(doc, {r["line"]:r for r in doc["selectProjectionRoutes"]})
                    with self.assertRaises(ValueError):
                        verify(doc)

    def test_metadata_lifecycle_separates_admission_from_rule_preconditions(self):
        from pathlib import Path
        import json
        from check_metadata_rewrites import check_lifecycle
        root = Path(__file__).parent.parent / "acceptance/2026-12-12-self-join"
        for version in ("8.0.20", "8.0.44"):
            rows = json.loads((root / f"{version}-metadata-rewrites.json").read_text())["metadataLifecycle"]
            check_lifecycle(rows)
            sub = next(r for r in rows if r["rule"] == "sub2join")
            sub.pop("secondPreparation")
            with self.assertRaises(ValueError):
                check_lifecycle(rows)
