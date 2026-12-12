"""Verify numbered static registry callbacks and inventory source anchors at the pinned SOAR revision."""
import argparse
import hashlib
import json
import re
import tarfile
from collections import defaultdict
from pathlib import Path

COMMIT = "c12ae96ca63adac5eda38ca07b6d0fdf33a8552b"
RULES_DIGEST = "81056a4111c5f61f4b380a231c42f68461a281a2fb2a320217c579c2ed350d64"


def _registry_entries(archive):
    with tarfile.open(archive, "r:gz") as tar:
        source = tar.extractfile(f"soar-{COMMIT}/advisor/rules.go").read()
    if hashlib.sha256(source).hexdigest() != RULES_DIGEST:
        raise ValueError("unexpected rules.go")
    # Byte-pinned Go source: retain strings and line numbers, blank real comments.
    mask = r'("(?:\\.|[^"\\])*"|`[^`]*`)|/\*[\s\S]*?\*/|//[^\n]*'
    code = re.sub(mask, lambda m: m[1] if m[1] else re.sub(r"[^\n]", " ", m[0]), source.decode())
    result = {}
    for m in re.finditer(r'^[ \t]*"([A-Z]+\.\d+)":\s*\{(.*?)^[ \t]*\},', code, re.M | re.S):
        name, entry = m.groups()
        callback = re.search(r'Func:\s*\(\*Query4Audit\)\.(\w+)', entry)
        if name in result or not callback:
            raise ValueError(f"unexpected registration: {name}")
        example = re.search(r'^\s*Case:\s+(".*"),$', entry, re.M)
        if not example:
            raise ValueError(f"missing fixed example: {name}")
        result[name] = (code.count("\n", 0, m.start()) + 1, callback[1], json.loads(example[1]))
    return result


def registrations(archive):
    return {name: (line, callback) for name, (line, callback, _) in _registry_entries(archive).items()}


def registry_examples(archive):
    # Keep repeated examples as distinct entries, including placeholders and invalid SQL.
    return [(name, sql) for name, (_, _, sql) in _registry_entries(archive).items()]


def audit(archive, inventory):
    entries = registrations(archive)
    prefix = f"https://github.com/XiaoMi/soar/blob/{COMMIT}/advisor/rules.go#L"
    rows = re.findall(r'^\| ([A-Z]+\.\d+) \| \[源码\]\(' + re.escape(prefix) + r'(\d+)\)', inventory.read_text(), re.M)
    if [(key, int(line)) for key, line in rows] != [(key, line) for key, (line, _) in entries.items()]:
        raise ValueError("numbered registry or source anchors differ from inventory")
    callbacks = defaultdict(list)
    for key, (_, callback) in entries.items():
        callbacks[callback].append(key)
    print(f"{len(entries)} numbered registrations, {len(callbacks)} different registered callbacks")
    for callback, keys in sorted(callbacks.items()):
        if len(keys) > 1:
            print(callback, ", ".join(keys), sep=": ")


def audit_explain_terms(archive, local):
    """Compare active Go dictionary keys, not translations, warning policies or server outputs."""
    with tarfile.open(archive, "r:gz") as tar:
        source = tar.extractfile(f"soar-{COMMIT}/database/explain.go").read()
    if hashlib.sha256(source).hexdigest() != "7bcf78b621b088e43de99ff0296e916629a5c730e2823a6eb47acc4dd3e0a7d0":
        raise ValueError("unexpected explain.go")
    known = set()
    for field, name in [("select_type", "ExplainSelectType"), ("type", "ExplainAccessType"), ("extra", "ExplainExtra")]:
        block = source.decode().split(f"var {name} = map[string]string{{", 1)[1].split("\n}", 1)[0]
        known.update((field, key) for key in re.findall(r'^\s*"([^"]+)":', block, re.M))
    actual = set()
    for line in local.read_text(encoding="utf8").splitlines():
        if line and not line.startswith("#"):
            field, term, meaning = line.split("\t")
            if not meaning.strip() or (field, term) in actual:
                raise ValueError(f"invalid EXPLAIN entry: {term}")
            actual.add((field, term))
    if known - actual:
        raise ValueError(f"missing upstream explain terms: {sorted(known - actual)}")
    print(f"{len(known)} upstream EXPLAIN term keys mapped; {len(actual - known)} additional local keys")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("inventory", type=Path)
    args = parser.parse_args()
    audit(args.archive, args.inventory)
    audit_explain_terms(args.archive, Path(__file__).resolve().parents[2] / "src/main/resources/advisor/core/traditional-terms.tsv")
