import json
from pathlib import Path
import unittest
from check_counter_evidence import audit, VERSIONS

ROOT = Path(__file__).resolve().parent.parent / "acceptance/2026-12-12-counter-evidence"
BUILD = "fe1744aced1e1b67f4f06c83bf46b95cd622625518a71746947c8cd3cebc915a"


class CounterEvidenceTest(unittest.TestCase):
    def test_both_versions(self):
        for version in VERSIONS:
            data = json.loads((ROOT / (version + ".json")).read_text())
            audit(data, version, BUILD)

    def test_no_substitution_or_lost_errors(self):
        for change in (
                lambda d: d["year"]["denied"]["measurement"]["before"].update(rowsExaminedMedian=0),
                lambda d: d["year"]["denied"]["measurement"].update(measuredSpeedup=1),
                lambda d: d["or2in"]["denied"]["measurement"]["after"]["rounds"][1].update(serverMs=0),
                lambda d: d["or2in"]["enabled"]["measurement"].update(counterScope="ITERATOR"),
                lambda d: d["publicYear"]["measurement"]["metrics"]["serverMs"].update(sourceUnit="ns"),
                lambda d: d["catalogChange"]["page"].update(failedTableCount=0),
                lambda d: d["catalogChange"]["page"]["tables"][0].update(upstreamCode="ERR.002")):
            with self.subTest(change=change):
                doc = json.loads((ROOT / "8.0.20.json").read_text())
                change(doc)
                with self.assertRaises(ValueError):
                    audit(doc, "8.0.20", BUILD)
