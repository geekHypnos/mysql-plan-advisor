"""Verify real FILE record boundaries and sums on an isolated, externally backed engine."""
import argparse
from decimal import Decimal
import hashlib
import json
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "public-cases/percona/live-year"))
from dual_workload import external_engine, run

JAR = Path("target/mysql-plan-advisor-0.1-SNAPSHOT.jar").resolve()
VERSIONS = ("8.0.20", "8.0.44", "8.4.4")


def require(ok, why):
    if not ok:
        raise ValueError(why)


def trial(version):
    external_engine()
    secret = secrets.token_hex(24)
    platform = ["--platform", "linux/amd64"] if version == "8.0.20" else []
    cid = run("docker", "run", "--pull=never", "--detach", "--network=none", *platform,
              "--tmpfs", "/var/lib/mysql:rw,size=768m", "-e", "MYSQL_ROOT_PASSWORD=" + secret, "mysql:" + version)
    require(re.fullmatch("[0-9a-f]{64}", cid), "unexpected container ID")
    try:
        def sql(query, user="root"):
            return run("docker", "exec", "-i", "-e", "MYSQL_PWD=" + secret, cid, "mysql",
                       "--protocol=TCP", "-h127.0.0.1", "-u" + user, "-BN", data=query)

        for _ in range(150):
            try:
                actual = sql("SELECT VERSION();")
            except RuntimeError:
                time.sleep(1)
                continue
            require(actual == version, "unexpected version")
            break
        else:
            raise RuntimeError("startup failed")
        sql("CREATE DATABASE fixture; CREATE TABLE fixture.tab (id INT PRIMARY KEY);"
            "INSERT INTO fixture.tab VALUES(1),(2); CREATE USER 'qa_reader'@'%' IDENTIFIED BY '" + secret + "';"
            "GRANT SELECT ON fixture.* TO 'qa_reader'@'%';"
            "SET GLOBAL slow_query_log_file='/var/lib/mysql/probe.slow'; SET GLOBAL slow_query_log=1;")
        seen = sql("USE fixture; SET SESSION long_query_time=0;"
                   "SELECT * FROM tab WHERE id=1; SELECT * FROM tab WHERE id=2; SELECT * FROM tab WHERE id=3;",
                   "qa_reader")
        require(seen.splitlines() == ["1", "2"], "fixture mismatch")
        sql("SET GLOBAL slow_query_log=0;")
        raw = run("docker", "exec", cid, "cat", "/var/lib/mysql/probe.slow") + "\n"
    finally:
        run("docker", "rm", "-f", "-v", cid)
    require(secret not in raw, "unexpected sensitive setup record")
    events = raw.split("# Time: ")[1:]
    selects = [e for e in events if "SELECT * FROM tab WHERE id=" in e]
    require(len(selects) == 3, "missing SELECT")
    total = sum(Decimal(re.search(r"# Query_time: +([0-9.]+)", e)[1]) for e in selects)
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "input.slow"
        path.write_text(raw)
        proc = subprocess.run(["java", "-jar", str(JAR), "slowlog", "--file", str(path),
                               "--schema", "fixture", "--user", "qa_reader"],
                              capture_output=True, text=True, timeout=20)
        require(proc.returncode == 0, "ingestion failed")
        require(not any(v in (proc.stdout + proc.stderr) for v in (secret, "qa_reader", "fixture", "SELECT *")),
                "unexpected raw content")
        report = json.loads(proc.stdout)
    require(report["complete"] and not report["rejected"], "valid event rejected")
    require(report["accepted"] + report["administrative"] == len(events), "missing event")
    require(report["administrative"] == raw.count("# administrator command: Quit;"), "quit mismatch")
    group, = [g for g in report["classes"] if g["query_count"] == 3]
    require(Decimal(group["metrics"]["Query_time"]["sum"]) == total, "absolute duration drift")
    return dict(version=version, events=len(events), accepted=report["accepted"],
                inferredSchema=report["inferredSchema"], administrative=report["administrative"],
                selectCalls=3, selectSeconds=str(total), durationMatched=True, complete=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("versions", choices=VERSIONS, nargs="+")
    args = parser.parse_args()
    build = hashlib.sha256(JAR.read_bytes()).hexdigest()
    results = [trial(version) for version in args.versions]
    require(hashlib.sha256(JAR.read_bytes()).hexdigest() == build, "build changed")
    print(json.dumps(dict(jarSha256=build, servers=results), indent=2))
