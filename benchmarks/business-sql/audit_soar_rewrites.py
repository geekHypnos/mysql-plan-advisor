"""Audit the pinned rewrite registry without cloning, extracting, or running upstream Go."""
import argparse
import hashlib
import re
import tarfile
from pathlib import Path

COMMIT = "c12ae96ca63adac5eda38ca07b6d0fdf33a8552b"
SHA256 = "84c0c66a54e4b682fcd26eb8a7859324a371432d9b3e21ca985fa943fa37ec2b"


def audit(archive, inventory):
    with tarfile.open(archive, "r:gz") as tar:
        source = tar.extractfile(f"soar-{COMMIT}/ast/rewrite.go").read()
        cli = tar.extractfile(f"soar-{COMMIT}/cmd/soar/soar.go").read()
    if hashlib.sha256(source).hexdigest() != SHA256:
        raise ValueError("not the audited rewrite.go")
    # Restricted to this byte-pinned Go source; not a general Go parser.
    code = re.sub(r"/\*.*?\*/", "", source.decode(), flags=re.S)
    entries = re.findall(r'Name:\s*"([a-z0-9]+)"([^}]*)', code)
    registered = [(name, re.search(r"Func:\s*\(\*Rewrite\)\.(\w+)", entry)) for name, entry in entries]
    documented = re.findall(r'^\| ([a-z0-9]+) \| .*?/ast/rewrite\.go#', inventory.read_text(), re.M)
    if [name for name, _ in registered] != documented:
        raise ValueError(f"registry order or inventory membership changed: {registered=} {documented=}")
    for name, match in registered:
        if match is None:
            if name != "mergealter" or not re.search(rb'if ast\.RewriteRuleMatch\("mergealter"\)\s*\{\s*for .*?ast\.MergeAlterTables\(alterSQLs\.\.\.\)', cli):
                raise ValueError(f"no dispatch for {name}")
            print(name, "MergeAlterTables", "multi-statement dispatch", sep="\t")
            continue
        method = match[1]
        body = re.search(rf'^func \(rw \*Rewrite\) {method}\(\)[^\n]*\n(.*?)^}}', code, re.M | re.S)
        if not body:
            raise ValueError(f"missing method {method}")
        print(name, method, "no-op" if body[1].strip() == "return rw" else "implementation", sep="\t")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("inventory", type=Path)
    args = parser.parse_args()
    audit(args.archive, args.inventory)
