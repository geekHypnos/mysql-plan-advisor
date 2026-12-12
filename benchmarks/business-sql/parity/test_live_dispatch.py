from pathlib import Path
import json
import unittest
from check_live_dispatch import check_screen, check_server, VERSIONS

ROOT = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-plan-screen"


class DispatchTest(unittest.TestCase):
    def test_dual_version(self):
        build = json.loads((ROOT / "integration.json").read_text())["jarSha256"]
        for version in VERSIONS:
            check_server(ROOT, version, build)
            with self.assertRaises(ValueError):
                check_server(ROOT, version, "other")

    def test_reject_duplicate_fetch_missing_warning_wrong_paths_and_cost_boundary(self):
        for name, corrupt in [
            ("default", lambda c: c["observed"].append("JSON")),
            ("boundary", lambda c: c["traditionalPlan"]["session"]["warnings"].clear()),
            ("join", lambda c: c["jsonPlanScreen"]["findings"][0]["locations"][0].update(path="rows[0]")),
            ("above", lambda c: c["settings"].update({"max-query-cost": 0})),
            ("disabled", lambda c: c["traditionalPlan"].update(session={})),
        ]:
            with self.subTest(name=name):
                doc = json.loads((ROOT / "8.0.20-plan-dispatch.json").read_text())
                case = next(r for r in doc["cases"] if r["id"] == name)
                check_screen(case)
                corrupt(case)
                with self.assertRaises(ValueError):
                    check_screen(case)
