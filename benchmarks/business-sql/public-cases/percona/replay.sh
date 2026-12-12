#!/bin/sh
set -eu
cd "$(dirname "$0")"
jar=../../../../target/mysql-plan-advisor-0.1-SNAPSHOT.jar
out=${1:?provide output directory}
mkdir -p "$out"
if [ -n "$(ls -A "$out")" ]; then
  echo "Expected an empty output directory; refusing to overwrite evidence: $out" >&2
  exit 2
fi
for n in grouped-year grouped-range year range-control monitor; do
  code=0
  "${JAVA:-java}" -jar "$jar" inspect --sql-file "$n.sql" --explain-file placeholder-plan.json --format json > "$out/$n.stdout" 2>"$out/$n.stderr" || code=$?
  printf '%s\n' "$code" > "$out/$n.exit"
done
# Compare parsed JSON rather than formatting. Keep per-case evidence even on failure.
python3 - "$out" <<'CHECK'
import json, sys
from pathlib import Path

out = Path(sys.argv[1])
for case in ("grouped-year", "grouped-range", "year", "range-control", "monitor"):
    code = (out / (case + ".exit")).read_text().strip()
    if code != "0":
        sys.exit(f"{case}: inspect exited {code}; see {out}")
    try:
        actual = json.loads((out / (case + ".stdout")).read_text())
        expected = json.loads((Path("observed-after") / (case + ".stdout")).read_text())
    except ValueError as exc:
        sys.exit(f"{case}: invalid JSON: {exc}")
    if actual != expected:
        sys.exit(f"{case}: report differs from observed-after; see {out}")
print("PASS: 5 offline CLI reports match observed-after")
CHECK
