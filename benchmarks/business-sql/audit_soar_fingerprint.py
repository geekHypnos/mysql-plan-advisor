"""Recheck synthetic CLA.012 vectors against SOAR's exact vendored Percona implementation.

No Go dependency in the SDK. Only the pinned file is compiled, in a disposable
directory with local toolchain, no module downloads, and a temporary build cache.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile

MEMBER = ("soar-c12ae96ca63adac5eda38ca07b6d0fdf33a8552b/"
          "vendor/github.com/percona/go-mysql/query/query.go")
DIGEST = "d9a4abe694a2768f912a9f5ec3f2569331a50669a9a0ce4ed0788662c537fbe2"
FIXTURE = Path(__file__).resolve().parents[2] / "src/test/resources/fixtures/fingerprint-length.json"
DRIVER = """package main
import ("encoding/json"; "os"; "oracle/query")
func main() {
    var inputs []string
    if err := json.NewDecoder(os.Stdin).Decode(&inputs); err != nil {panic(err)}
    type measurement struct { Fingerprint string `json:"fingerprint"`; Bytes int `json:"bytes"` }
    var lengths []measurement
    for _, sql := range inputs {fp := query.Fingerprint(sql); lengths = append(lengths, measurement{fp, len(fp)})}
    if err := json.NewEncoder(os.Stdout).Encode(lengths); err != nil {panic(err)}
}
"""


def audit(archive, refresh=False):
    rows = json.loads(FIXTURE.read_text(encoding="utf8"))
    with tarfile.open(archive, "r:gz") as tar:
        body = tar.extractfile(MEMBER).read()
    if hashlib.sha256(body).hexdigest() != DIGEST:
        raise ValueError("vendored query.go differs from the reference")
    with tempfile.TemporaryDirectory(prefix="mysql-fingerprint-oracle-") as tmp:
        root = Path(tmp)
        (root / "query").mkdir()
        (root / "query/query.go").write_bytes(body)
        (root / "go.mod").write_text("module oracle\n\ngo 1.20\n")
        (root / "main.go").write_text(DRIVER)
        env = dict(os.environ, GOENV="off", GOFLAGS="", GO111MODULE="on", GOPROXY="off",
                   GOWORK="off", GOTOOLCHAIN="local", GOTELEMETRY="off", CGO_ENABLED="0",
                   GOCACHE=str(root / "cache"), GOPATH=str(root / "go"), GOMAXPROCS="2")
        run = subprocess.run(["go", "run", "."], cwd=root, env=env, text=True,
                             input=json.dumps([row["sql"] for row in rows]),
                             stdout=subprocess.PIPE, check=True, timeout=120)
        lengths = json.loads(run.stdout)
    for row, measurement in zip(rows, lengths, strict=True):
        size = measurement["bytes"]
        if not refresh and (size != row.get("bytes") or measurement["fingerprint"] != row.get("fingerprint")):
            raise ValueError(f'{row["case"]}: oracle={size}, fixture={row.get("bytes")}')
        row.update(measurement)
    if refresh:
        FIXTURE.write_text(json.dumps(rows, indent=2, ensure_ascii=False) + "\n", encoding="utf8")
    print(f"{len(rows)} pinned upstream fingerprint byte lengths verified")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("archive", type=Path)
    cli.add_argument("--refresh", action="store_true", help="update the synthetic expected lengths")
    args = cli.parse_args()
    audit(args.archive, args.refresh)
