"""Call the pinned heuristic registry itself, independently from the two isolated CLIs."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile

from audit_release_rows import final_pairs
from oracle import observe, run_workload
from oracle_rewrites import ARCHIVE, BINARY, COMMIT, sha

PROBE = Path(__file__).resolve().parent / "direct/diagnostic_pairs.go"


INACTIVE = ("JOI.003", "JOI.004")
JOINS = (
    "SELECT * FROM t LEFT JOIN u ON t.id=u.id WHERE u.id IS NULL",
    "SELECT * FROM t LEFT JOIN u ON t.id=u.id WHERE t.id IS NULL",
    "SELECT * FROM t RIGHT JOIN u ON t.id=u.id WHERE t.id=1",
    "SELECT * FROM t INNER JOIN u ON t.id=u.id WHERE u.id=1",
)


def inactive(binary, jar, java, tmp):
    def fixed(mode, sql):
        return subprocess.check_output([binary.resolve(), "-online-dsn=", "-test-dsn=",
                                       "-report-type="+mode, "-query", sql], cwd=tmp, text=True, timeout=30).strip()
    fingerprints = [fixed("fingerprint", sql) for sql in JOINS]
    cases = [("join", sql) for sql in JOINS]
    result = run_workload(cases, fingerprints, tmp, java, jar.resolve(), "--soar-rule-policy")
    rows = []
    for sql, item in zip(JOINS, result, strict=True):
        report, = observe(fixed("json", sql))
        expected = {r["id"]: r["level"] for r in report["rules"] if r["id"] != "OK"}
        actual = {f["code"]: f["severity"] for f in item["findings"]}
        rows.append(dict(sql=sql, upstream=expected, workload=actual))
    return rows


def check_inactive(rows, hits):
    for sql, row in zip(JOINS, rows, strict=True):
        codes = row["workload"]
        if (row["sql"] != sql or row["upstream"] != codes or "COL.001" not in codes or set(INACTIVE) & codes.keys()):
            raise ValueError(("inactive join dispatch", row))
    for rule, hit in zip((r for r in INACTIVE for _ in JOINS), hits, strict=True):
        if hit["requested"] != rule or hit["code"] != "OK" or hit["parseError"]:
            raise ValueError(("inactive callback", hit))


def validate(pairs, hits):
    if pairs["commit"] != COMMIT or pairs["soarSha256"] != BINARY or len(final_pairs(pairs, isolated=True)) != 116:
        raise ValueError("wrong isolated CLI reference")
    for case, row in zip(pairs["cases"], hits, strict=True):
        rule = case["rule"]
        expected = rule if case["positive"] else "OK"
        if row["requested"] != rule or row["code"] != expected:
            raise ValueError(("callback code", rule))
        if case["positive"] and row["severity"] != case["upstream"][rule]:
            raise ValueError(("callback level", rule))
        # Position zero is also the default for a global finding, not an exact anchor.
        pos = row["position"]
        if pos and (not case["sql"].isascii() or not any(
                loc["source"] == "example.query" and loc["span"]["start"] == pos for loc in case["locations"])):
            raise ValueError(("callback anchor", rule))
    return dict(nonzeroPositions=sum(bool(r["position"]) for r in hits),
                parseErrors=[r["requested"] for r in hits if r["parseError"]])


def verify(folder, build):
    path = folder / "isolated.json"
    pairs = json.loads(path.read_text())
    record = json.loads((folder / "callbacks.json").read_text())
    if (record["commit"] != COMMIT or record["archiveSha256"] != ARCHIVE
            or record["probeSha256"] != sha(PROBE) or record["isolatedSha256"] != sha(path)
            or pairs["jarSha256"] != build or record["jarSha256"] != build):
        raise ValueError("wrong callback evidence")
    check_inactive(record["inactiveJoins"], record["inactiveCallbacks"])
    rows = record["callbacks"] + record["inactiveCallbacks"]
    raw = "".join(json.dumps(row, sort_keys=True, separators=(",", ":")) + "\n" for row in rows)
    if record["repeatSha256"] != [hashlib.sha256(raw.encode()).hexdigest()] * 2:
        raise ValueError("callback repeat mismatch")
    for field, value in validate(pairs, record["callbacks"]).items():
        if record[field] != value:
            raise ValueError("callback summary mismatch")
    return {r["requested"]: [i, i+1] for i, r in enumerate(record["callbacks"]) if i % 2 == 0}


def replay(archive, isolated, binary, jar, java):
    if sha(archive) != ARCHIVE:
        raise ValueError("wrong fixed source")
    pairs = json.loads(isolated.read_text())
    if sha(binary) != BINARY or sha(jar) != pairs["jarSha256"]:
        raise ValueError("wrong executable")
    with tempfile.TemporaryDirectory() as name:
        root = Path(name)
        src = root/"src/github.com/XiaoMi/soar"
        with tarfile.open(archive) as tar:
            for member in tar:
                if member.isfile():
                    target = src / Path(member.name).relative_to("soar-" + COMMIT)
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(tar.extractfile(member).read())
        # The release makefile generates version.go. No user paths in this build.
        (src/"common/version.go").write_text('package common\nconst ( Version="'+COMMIT+
                '"; Compile=""; Branch=""; GitDirty=0; DevPath="" )\n')
        env = dict(os.environ, GO111MODULE="off", GOPATH=name, GOPROXY="off", CGO_ENABLED="0", GOARCH="amd64")
        exe = root/"callbacks"
        subprocess.run(["go", "build", "-o", exe, PROBE], env=env, cwd=root, check=True, timeout=180)
        cases = pairs["cases"] + [dict(rule=r, sql=q) for r in INACTIVE for q in JOINS]
        joins = inactive(binary, jar, java, root)
        runs = []
        for i in range(2):
            cwd = root/str(i)
            cwd.mkdir()
            subprocess.run([exe], cwd=cwd, input=json.dumps(cases).encode(), check=True,
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=60)
            runs.append(cwd/"callbacks.jsonl")
        if runs[0].read_bytes() != runs[1].read_bytes():
            raise ValueError("callback replay changed")
        hits = list(map(json.loads, runs[0].read_text().splitlines()))
        n = len(pairs["cases"])
        check_inactive(joins, hits[n:])
        return dict(commit=COMMIT, archiveSha256=ARCHIVE, probeSha256=sha(PROBE), isolatedSha256=sha(isolated),
                    jarSha256=pairs["jarSha256"], repeatSha256=list(map(sha, runs)),
                    **validate(pairs, hits[:n]), callbacks=hits[:n],
                    inactiveJoins=joins, inactiveCallbacks=hits[n:])


if __name__ == "__main__":
    print(json.dumps(replay(*map(Path, sys.argv[1:])), indent=1))
