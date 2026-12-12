"""Compare raw upstream blobs with an independent reference and the pinned five-row CSV."""
import argparse
from collections import defaultdict
import csv
from decimal import Decimal
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile

JAR = Path("target/mysql-plan-advisor-0.1-SNAPSHOT.jar").resolve()
CSV = Path(__file__).resolve().parents[1] / "public-cases/oss-samples/percona.csv"


def require(ok, why):
    if not ok:
        raise ValueError(why)


def shape(sql):
    # Deliberately limited to the five audited shapes, not a second SQL parser.
    require(re.fullmatch(r"select (?:\d+|\*|\w+) from \w+;", sql, re.I), "unexpected fixture SQL")
    return re.sub(r"^select \d+ from", "select ? from", sql.lower())


def cli(*args):
    p = subprocess.run(["java", "-jar", str(JAR), *args], capture_output=True, timeout=45)
    require(p.returncode == 0, "CLI failed")
    return json.loads(p.stdout, parse_float=Decimal)


def verify(directory):
    with CSV.open() as stream:
        reference = list(csv.DictReader(stream))
    report = []
    for blob in sorted({r["source_blob"] for r in reference}):
        require(re.fullmatch("[0-9a-f]{40}", blob), "bad source ID")
        raw = (directory / (blob + ".slow")).read_bytes()
        require(hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest() == blob, "wrong input")
        timings = defaultdict(list)
        for event in re.split(r"(?m)^# Query_time: ", raw.decode())[1:]:
            sql, = re.findall(r"(?im)^select [^\r\n]+;", event)
            timings[shape(sql)].append(Decimal(event.split()[0]) * 1000)
        with tempfile.TemporaryDirectory() as home:
            src, digest = Path(home) / "input.slow", Path(home) / "private.json"
            src.write_bytes(raw)
            public = cli("slowlog", "--file", src, "--private-digest", digest)
            require(public["complete"] and public["accepted"] == sum(map(len, timings.values())), "ingestion")
            private = json.loads(digest.read_bytes(), parse_float=Decimal)
            ranking = cli("workload", "--digest", digest, "--format", "json")
        expected = sorted((r for r in reference if r["source_blob"] == blob), key=lambda r: -Decimal(r["total_ms"]))
        require(len(timings) == len(expected), "extra shapes")
        for ref, group, safe, item in zip(expected, private["classes"], public["classes"], ranking["items"], strict=True):
            key = ref["shape"]
            values = sorted(timings[key])
            require(shape(group["example"]["query"]) == key, "wrong example")
            require(group["checksum"] == safe["checksum"] == item["checksum"], "ranking changed")
            require(len(values) == group["query_count"] == int(ref["events"]) == item["calls"], "count drift")
            total = sum(values)
            require(total == Decimal(ref["total_ms"]) == Decimal(safe["metrics"]["Query_time"]["sum"]) * 1000
                    == item["totalSeconds"] * 1000, "time drift")
            for pct in (95, 99):
                require(safe[f"p{pct}Ms"] == values[(pct * len(values) + 99) // 100 - 1], "quantile drift")
            report.append(dict(id=ref["id"], sourceBlob=blob, calls=len(values), totalMs=str(total),
                               p95Ms=str(safe["p95Ms"]), p99Ms=str(safe["p99Ms"])))
    require(len(report) == 5 and sum(r["calls"] for r in report) == 2382, "incomplete corpus")
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="local directory containing <source_blob>.slow")
    build = hashlib.sha256(JAR.read_bytes()).hexdigest()
    rows = verify(parser.parse_args().directory)
    require(hashlib.sha256(JAR.read_bytes()).hexdigest() == build, "build changed")
    print(json.dumps(dict(jarSha256=build, scope="independent fixtures", rows=rows), indent=2))
