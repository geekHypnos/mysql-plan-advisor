"""Packaged, offline slowlog -> digest -> workload and window -> alert regression."""
import json
from pathlib import Path
import subprocess
import tempfile


def main():
    jar = Path("target/mysql-plan-advisor-0.1-SNAPSHOT.jar").resolve()
    with tempfile.TemporaryDirectory() as tmp:
        def cli(*args):
            result = subprocess.run(["java", "-jar", str(jar), *args], cwd=tmp,
                                    capture_output=True, timeout=30, check=True)
            for marker in (b"private_marker", b"private_user", b"private_schema"):
                assert marker not in result.stdout + result.stderr
            return json.loads(result.stdout)

        home = Path(tmp)
        for day, n, seconds in [(1, 10, 1), (2, 20, 2)]:
            start = f"2026-12-0{day}T00:00:00Z"
            stop = f"2026-12-0{day+1}T00:00:00Z"
            log = "".join(f"# Time: {start}\n# User@Host: private_user[private_user] @ local []\n"
                          f"# Query_time: {seconds} Lock_time: 0 Rows_sent: 1 Rows_examined: 2\n"
                          f"use private_schema;\nSELECT * FROM private_marker WHERE id={i};\n"
                          for i in range(n))
            (home / "in.slow").write_text(log)
            options = [] if day == 1 else ["--baseline", "base.json", "--private-digest", "input.json"]
            report = cli("slowlog", "--file", "in.slow", "--from", start, "--until", stop, *options)
            assert report["complete"] and report["accepted"] == n
            (home / ("base.json" if day == 1 else "current.json")).write_text(json.dumps(report))
        change, = report["trend"]
        assert change["status"] == "REGRESSION"
        assert (change["volumeSeconds"], change["latencySeconds"]) == (10, 20)
        item, = cli("workload", "--digest", "input.json", "--format", "json")["items"]
        assert item["calls"] == 20 and item["totalSeconds"] == 40
        assert item["checksum"] == change["checksum"]
        assert any(f["code"] == "COL.001" for f in item["findings"])
        args = ["watch", "--baseline", "base.json", "--current", "current.json",
                "--state", "state.json", "--once"]
        assert cli(*args)["alerts"] == [change]
        assert cli(*args)["alerts"] == []
        assert cli(*args, "--ack", change["checksum"])["acknowledged"] == 1
        print("PASS: slowlog, private digest, workload, trend, restart deduplication and ACK")


if __name__ == "__main__":
    main()
