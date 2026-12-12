"""Group fixed-binary differential evidence by rule; counts are fixture counts, not pass rates."""
import csv
import json
import sys
from collections import defaultdict
from pathlib import Path


def differences(records):
    found = defaultdict(lambda: {"missing": [], "extra": []})
    seen = set()
    for item in records:
        key = item["fixtureId"]
        if key in seen:
            raise ValueError("duplicate fixture: " + key)
        seen.add(key)
        if not item["comparable"]:
            found["(not comparable)"]["missing"].append(key)
            continue
        for side in ("missing", "extra"):
            for rule in item["diff"][side]:
                found[rule][side].append(key)
    return found


if __name__ == "__main__":
    rows = differences(json.loads(Path(sys.argv[1]).read_text())["fixtures"])
    w = csv.writer(sys.stdout)
    w.writerow(["rule", "missingCount", "extraCount", "missingFixtureIds", "extraFixtureIds"])
    for rule, sides in sorted(rows.items()):
        m, e = sides["missing"], sides["extra"]
        w.writerow([rule, len(m), len(e), "|".join(m), "|".join(e)])
