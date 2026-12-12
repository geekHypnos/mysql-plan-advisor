"""Compare two pinned diagnostic runs, retaining spans and hashes, never raw SQL."""
from collections import Counter
import json
from pathlib import Path
import sys
import tarfile

from check_levels import audit as levels
from oracle import SHA256, extract
from oracle_rewrites import ARCHIVE, BINARY, COMMIT, sha


def require(condition, message):
    if not condition:
        raise ValueError(message)


def location(sql, finding):
    first = finding["locations"][0]
    require((first["source"], first["metric"]) == ("example.query", "fragment"), "not a source fragment")
    start, end = first["span"]["start"], first["span"]["end"]
    data = sql.encode("utf-16-le")
    require(0 <= start < end <= len(data) // 2, "span outside SQL")
    fragment = data[start*2:end*2].decode("utf-16-le")
    require(fragment and fragment == fragment.strip(), "empty or untrimmed fragment")
    return [start, end]


def changes(sql, before, after):
    rows = []
    for pos, (old, new) in enumerate(zip(before, after, strict=True)):
        if old == new:
            continue
        left, right = location(sql, old), location(sql, new)
        first, *others = old["locations"]
        # Replacing the first span must explain the entire difference, even
        # when an independent fixed_callback_text_anchor follows it.
        expected = dict(old, locations=[dict(first, span=new["locations"][0]["span"]), *others])
        require(expected == new and left != right, "diagnostic changed beyond span")
        rows.append(dict(ordinal=pos, code=new["code"], before=left, after=right))
    return rows


def collisions(findings):
    counts = Counter(json.dumps(f, sort_keys=True) for f in findings)
    return sum(n-1 for n in counts.values())


def compare(archive, old, new):
    import hashlib
    require(sha(archive) == ARCHIVE, "wrong archive")
    with tarfile.open(archive) as t:
        source = t.extractfile(f"soar-{COMMIT}/advisor/heuristic_test.go").read()
    require(hashlib.sha256(source).hexdigest() == SHA256, "wrong fixture source")
    a, b = (json.loads(path.read_text()) for path in (old, new))
    for report in (a, b):
        require((report["commit"], report["soarBinarySha256"], report["workloadPolicy"])
                == (COMMIT, BINARY, "SOAR-c12ae96"), "wrong reference")
    totals = levels(b["fixtures"])
    require(levels(a["fixtures"]) == totals and totals["fixtures"] == 349, "inventory changed")
    rows = {}
    before = after = 0
    for case, left, right in zip(extract(source.decode())[0], a["fixtures"], b["fixtures"], strict=True):
        key = f"heuristic_test.go:{case.line}"
        for row in (left, right):
            require(row["fixtureId"] == key and row["inputSha256"] == hashlib.sha256(case.sql.encode()).hexdigest(), key)
        require(left["upstream"] == right["upstream"], "fixed report changed")
        before += collisions(left["workload"])
        after += collisions(right["workload"])
        edits = changes(case.sql, left["workload"], right["workload"])
        if edits:
            rows[key] = edits
    require(before > 0 and after == 0, "unresolved duplicate public findings")
    return dict(commit=COMMIT, jarSha256=b["jarSha256"], previousJarSha256=a["jarSha256"],
                previousDiagnostics=sha(old), diagnostics=sha(new), totals=totals,
                duplicatesBefore=before, duplicatesAfter=after, changedFixtures=len(rows),
                changedFindings=sum(map(len, rows.values())), rows=rows)


if __name__ == "__main__":
    print(json.dumps(compare(*map(Path, sys.argv[1:])), separators=(",", ":")))
