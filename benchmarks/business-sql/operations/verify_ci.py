"""Check the CI wrapper against the packaged application. No credentials or database."""
import json
import os
from pathlib import Path
import subprocess
import tempfile


def main():
    env = {k: v for k, v in os.environ.items() if not k.startswith("MPA_")}
    with tempfile.TemporaryDirectory() as tmp:
        query, baseline = (Path(tmp) / name for name in ("case.sql", "accepted.json"))

        def check(sql, exit_code, *options):
            query.write_text(sql)
            completed = subprocess.run(["sh", str(Path(__file__).with_name("ci-audit.sh")), str(query), *options],
                                       env=env, capture_output=True, timeout=20)
            assert completed.returncode == exit_code, completed
            if exit_code != 2:
                result = json.loads(completed.stdout)
                assert not result["executed"] and result["blocked"] == (exit_code == 3)
                assert b"private_marker" not in completed.stdout + completed.stderr
            return completed.stdout

        sql = "SELECT * FROM private_marker"
        baseline.write_bytes(check(sql, 3))
        check(sql, 0, str(baseline))
        check(sql + " WHERE id=1", 3, str(baseline))
        check(sql + "; SELECT 1", 2)
        print("PASS: fresh, accepted, changed and multi-statement SQL")


if __name__ == "__main__":
    main()
