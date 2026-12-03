"""Verify (or regenerate with --write) the tiny offline KWR.002/.003 data snapshot."""
import argparse
import hashlib
import re
import tarfile
from pathlib import Path

COMMIT = "c12ae96ca63adac5eda38ca07b6d0fdf33a8552b"
INF = "vendor/github.com/gedex/inflector/"
DIGESTS = {
    "ast/token.go": "c6213c31e44509558d6843fc9909f44fdc99d4a5e3778b82c0ea3293a692e078",
    INF+"inflector.go": "14a2035e4978d8a5de4c130365c52a4fcd3759c4abaa96f4a295f7e886a12dac",
    "LICENSE": "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30",
    "NOTICE.txt": "e9c859799056bb399dde1efb226d2b92a02b61e98de423f154742930afe28434",
    INF+"LICENSE.md": "1a1d193c7018fddc8fa6034f8052df3a31f87a672b7e16ff32f6c2592fbeba48",
}
ROOT = Path(__file__).resolve().parents[2]
DEST = ROOT / "src/main/resources/advisor/core/soar-names.tsv"
LICENSES = ROOT / "src/main/resources/META-INF/third-party"


def artifacts(archive):
    with tarfile.open(archive, "r:gz") as tar:
        data = {name: tar.extractfile(f"soar-{COMMIT}/{name}").read() for name in DIGESTS}
    for name, buf in data.items():
        if hashlib.sha256(buf).hexdigest() != DIGESTS[name]:
            raise ValueError(f"unexpected upstream contents: {name}")
    table = data["ast/token.go"].decode().split("var mySQLKeywords = map[string]string{", 1)[1].split("\n}", 1)[0]
    words = re.findall(r'^\s*"([^"]+)":', table, re.M)
    source = data[INF+"inflector.go"].decode()
    singular = source.split("rules[Singular] = &InflectorRule{", 1)[1].split("prepare(Singular)", 1)[0]
    rules, irregular = singular.split("Irregular: []*irregularItem{", 1)
    pairs = re.findall(r'\{`([^`]*)`, `([^`]*)`\}', rules)
    irregulars = re.findall(r'\{`([^`]*)`, `[^`]*`\}', irregular)
    invariant = []
    for var in ["uninflected", "uninflectedSingulars"]:
        section = source.split("var "+var+" = []string{", 1)[1].split("\n}", 1)[0]
        invariant.extend(re.findall(r'`([^`]+)`', section))
    lines = ["# Derived from XiaoMi/soar ("+COMMIT+") ast/token.go and vendored gedex/inflector.",
             "# Transformed for Java matching only. Notices and licenses: META-INF/third-party/.",
             "keywords\t"+" ".join(sorted(words)), "irregular\t"+"|".join(irregulars), "invariant\t"+"|".join(invariant)]
    for pattern, repl in pairs:
        # Go expands references to missing captures to empty; Java rejects them.
        n = re.compile(pattern).groups
        replacement = re.sub(r'\$\{(\d+)\}|\$(\d+)', lambda m: "$"+(m[1] or m[2]) if int(m[1] or m[2]) <= n else "", repl)
        lines.append(f"rule\t{pattern}\t{replacement}")
    assert len(words) == len(set(words)) == 193 and len(pairs) == 34 and len(irregulars) == 40 and invariant
    return {DEST: ("\n".join(lines)+"\n").encode(), LICENSES/"soar/LICENSE": data["LICENSE"],
            LICENSES/"soar/NOTICE.txt": data["NOTICE.txt"], LICENSES/"inflector/LICENSE.md": data[INF+"LICENSE.md"]}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("--write", action="store_true")
    args = parser.parse_args()
    for path, buf in artifacts(args.archive).items():
        if args.write:
            path.parent.mkdir(exist_ok=True, parents=True)
            path.write_bytes(buf)
        elif not path.is_file() or path.read_bytes() != buf:
            raise SystemExit(f"snapshot mismatch: {path}")
    print("Verified 193 keyword entries, singularization data and upstream licenses.")
