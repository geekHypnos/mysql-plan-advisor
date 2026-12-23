"""Compare two packaged CLIs with both DSNs disabled. Only pinned, public fixture SQL."""
import argparse
import hashlib
import json
import subprocess
import tempfile
from collections import Counter
from pathlib import Path
from replay_workload_rewrites import run
from replay_rewrites import COMMIT, digest, signature

ARCHIVE = "6ceedf9131802e8c9ead51996caf7876217a2db3a83e069321ca8b7d724898c6"
BINARY = "a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c"

REBUILT = "2efbeb651897daae038f73f126c28c5a128c5eb1905b6799b3ea3ecc35891d5d"
REBUILD_NAME = "archive-c12ae96-go1266"
BUILDS = {"historical": BINARY, REBUILD_NAME: REBUILT}


def require_binary(binary, build):
    actual = sha(binary)
    if actual != BUILDS.get(build):
        raise ValueError("fixed SOAR build mismatch")
    return actual


def compare(left, right):
    if left == right: return "EXACT"
    a, b = signature(left), signature(right)
    if a is None or b is None: return "UNCLASSIFIED_TOKENS"
    return "LEXICAL" if a == b else "DIFFERENT"

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def main():
    p = argparse.ArgumentParser(description=__doc__)
    for arg in ("archive", "soar", "jar"):
        p.add_argument(arg, type=Path)
    p.add_argument("--java", default="java")
    p.add_argument("--output", required=True, type=Path)
    args = p.parse_args()
    report = audit(args.archive, args.soar, args.jar, args.java)
    args.output.write_text(json.dumps(report,ensure_ascii=False,indent=1)+"\n")
    print(report["counts"])


def audit(archive, soar, jar, java, *, build="historical"):
    binary_hash = require_binary(soar, build)
    if sha(archive) != ARCHIVE:
        raise ValueError("fixed upstream provenance mismatch")
    jar_hash = sha(jar)
    records = {}
    def observe(i, c, names, status, steps, candidates):
        query = c.sql[0] if len(c.sql)==1 else ";\n".join(s.rstrip().removesuffix(";") for s in c.sql)+";"
        with tempfile.TemporaryDirectory() as work:
            proc = subprocess.run([str(soar.resolve()), "-online-dsn=", "-test-dsn=",
                "-report-type=rewrite", "-rewrite-rules="+",".join(names), "-query", query],
                cwd=work, capture_output=True, timeout=30, check=False)
        out = proc.stdout.decode().strip()
        if proc.returncode: upstream = "CLI_ERROR"
        elif not out: upstream = "NO_OUTPUT"
        elif len(c.sql)!=1: upstream = "BATCH_OUTPUT"
        else: upstream = compare(out,c.sql[0])
        if upstream in ("CLI_ERROR","NO_OUTPUT","BATCH_OUTPUT"): result = upstream
        elif not candidates: result = "NO_LOCAL_CANDIDATE"
        elif len(candidates)!=1: result = "OUTPUT_ARITY_DIFFERS"
        else: result = compare(out,candidates[0])
        records[i] = dict(line=c.line, callback=c.function, rules=list(names), inputSha256=digest(c.sql),
            upstreamVsInput=upstream, exitCode=proc.returncode, fixedStdout=out,
            localReason=status, localSteps=steps, candidateSql=candidates, comparison=result)
    run(archive,jar,java,observe)
    rows=[records[i] for i in range(90)]
    if len(records)!=90 or len(set(r["line"] for r in rows))!=90 or sha(jar)!=jar_hash:
        raise ValueError("incomplete replay or build changed")
    counts=dict(sorted(Counter(r["comparison"] for r in rows).items()))
    return dict(commit=COMMIT, archiveSha256=ARCHIVE, soarBinarySha256=binary_hash,
        jarSha256=jar_hash, mode="offline; isolated cwd; explicit per-fixture rules; no fixture metadata",
        counts=counts, fixtures=rows)


if __name__=="__main__":
    main()
