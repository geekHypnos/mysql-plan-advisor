import json
from pathlib import Path
import tempfile
import unittest

from check_live_rewrites import audit
from check_metadata_rewrites import check_routes

ROOT=Path(__file__).resolve().parent.parent/"acceptance/2026-12-12-partition-review"


class LiveRewriteTest(unittest.TestCase):
    def setUp(self):
        self.build=json.loads((ROOT/"integration.json").read_text())["jarSha256"]

    def test_same_build_inventory(self):
        self.assertEqual(len(audit(ROOT,self.build)),23)

    def test_invalid_write_controls(self):
        path=ROOT/"8.0.44-metadata-rewrites.json"
        for change in (
            lambda r:r[909].update(invisibleDefaultChecked=False),
            lambda r:r[910].update(affected=2),
            lambda r:r[911].update(rollbackChecked=False),
            lambda r:r[912].update(candidate="unexpected"),
            lambda r:r[913].update(outcome="SAME_AFFECTED_AND_STORED_ROWS"),
        ):
            doc=json.loads(path.read_text())
            check_routes(doc,self.build,require_write_effects=True)
            change({r["line"]:r for r in doc["localMetadataRoutes"]})
            with self.assertRaises(ValueError):check_routes(doc,self.build,require_write_effects=True)

    def test_changed_union_is_not_a_successful_equivalence(self):
        with tempfile.TemporaryDirectory() as tmp:
            for path in ROOT.glob("*.json"):
                (Path(tmp)/path.name).write_bytes(path.read_bytes())
            p=Path(tmp)/"8.0.44-select-effects.json"
            doc=json.loads(p.read_text())
            row=next(r for r in doc["cases"] if r["rule"]=="unionall" and "candidate" in r)
            row["outcome"]="SAME_LABELS_TYPES_AND_ROWS"
            p.write_text(json.dumps(doc))
            with self.assertRaisesRegex(ValueError,"UNION"):audit(Path(tmp),self.build)
