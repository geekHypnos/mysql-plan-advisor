"""Check actual fixed CLI outputs, not the assumption that every Case triggers its own rule."""
import csv
import hashlib
import json
from pathlib import Path

from audit_release_rows import final_pairs
from audit_statement_diagnostics import SIZES
from check_live_indexes import VERSIONS, require
from oracle_rewrites import ARCHIVE, BINARY, COMMIT, sha

HERE = Path(__file__).resolve().parent
METADATA = {"CLA.016": "L2", "COL.007": "L3", "ARG.003": "L4", "GRP.001": "L2"}


def examples(data, build, corpus):
    require(data["corpus"] == corpus and data["liveMysql"] is False and
            data["jarSha256"] == build and data["archiveSha256"] == ARCHIVE and data["soarSha256"] == BINARY, corpus)
    if corpus == "registry":
        with (HERE / "diagnostics.csv").open() as f:
            cases = [(row[0], json.loads(row[-2])) for row in list(csv.reader(f))[1:]]
    else:
        name = "alias" if corpus == "aliases" else corpus
        cases = [(f"{name}:{n}", q) for n, q in enumerate(
            (HERE / f"direct/{name}-cases.txt").read_text().splitlines(), 1)]
    require(data["samples"] == data["matched"] == len(cases) == len(data["rows"]) == SIZES[corpus]
            and data["mismatched"] == data["incomparable"] == 0, corpus)
    result = {}
    for (key, sql), row in zip(cases, data["rows"], strict=True):
        require(key not in result and key == row["kind"] and
                row["inputSha256"] == hashlib.sha256(sql.encode()).hexdigest(), key)
        require(row["statements"] == 1 and row["fixedRules"] == row["localRules"]
                and not row["missing"] and not row["extra"], key)
        codes = dict(row["fixedRules"])
        require(bool(row["grammarSpans"]) == ("ERR.000" in codes), key)
        raw = sql.encode("utf-16-le")
        spans = list(row["grammarSpans"])
        if corpus in ("aliases", "membership"):
            tracked = ({"ALI.001", "ALI.002", "ALI.003"} if corpus == "aliases" else
                       {"ARG.001", "ARG.002", "ARG.004", "ARG.005", "ARG.011", "CLA.009", "SUB.001", "SUB.006"})
            locations = row["aliasSpans" if corpus == "aliases" else "predicateSpans"]
            require(set(locations) == tracked.intersection(codes) and all(locations.values()), key)
            for values in locations.values():
                spans.extend(values)
        for a, b in spans:
            require(0 <= a < b <= len(raw)//2 and raw[2*a:2*b].decode("utf-16-le").strip(), key)
        result[key] = {"registryExampleTriggeredOwnRule": key in codes}
    return result


def metadata(data):
    require(data["showCreateReads"] >= 8 and data["sampleExecutions"] == 0, "unexpected SQL budget")
    pending = {(code, hit) for code in METADATA for hit in (True, False)}
    for row in data["cases"]:
        code, hit = row["rule"], row["positive"]
        require(type(hit) is bool and (code, hit) in pending, code)
        pending.remove((code, hit))
        expected = "METADATA_ONLY" if code in ("CLA.016", "COL.007") else "INDEX_METADATA_ONLY"
        require(row["verification"] == expected, code)
        if hit:
            require(row["level"] == METADATA[code] and row["spans"] and all(0 <= a < b for a,b in row["spans"]), code)
        else:
            require("level" not in row and "spans" not in row, code)
    require(not pending, "missing dictionary control")


def regression(folder, build):
    """Bind the static totals to individual results and both replay hashes."""
    info = json.loads((folder / "regression.json").read_text())
    require((info["commit"], info["jarSha256"], info["soarSha256"]) == (COMMIT, build, BINARY)
            and info["liveMysql"] is False and info["corpora"].keys() == SIZES.keys(), "regression build")
    repeat = json.loads((folder / "offline-repeat.json").read_text())
    require(info["heuristic"]["matched"] == 349 and repeat["files"]["diagnostics.json"] ==
            [info["heuristic"]["reportSha256"]] * 2, "heuristic replay")
    require(info["isolated"] == dict(pairs=116, reportSha256=sha(folder / "isolated.json")), "isolated replay")
    reports = {"statements": "statement", "rewrite-inputs": "rewrite-input", "index-inputs": "index-input"}
    for corpus, size in SIZES.items():
        path = (folder / "ledger/balance-controls" / (reports[corpus] + "-diagnostics.json")
                if corpus in reports else folder / (corpus + ".json"))
        require(info["corpora"][corpus] == dict(matched=size, reportSha256=sha(path)), corpus)
        data = json.loads(path.read_text())
        if corpus in ("membership", "aliases"):
            examples(data, build, corpus)
        elif corpus in reports:
            require(data["corpus"] == corpus and data["jarSha256"] == build and data["soarSha256"] == BINARY
                    and data["archiveSha256"] == ARCHIVE and data["liveMysql"] is False
                    and len(data["rows"]) == data["samples"] == data["matched"] == size
                    and data["incomparable"] == data["mismatched"] == 0 and all(
                        r["statements"] == 1 and not r["missing"] and not r["extra"] for r in data["rows"]), corpus)


def audit(folder, build):
    def load(file):
        return json.loads((folder / file).read_text())
    result = examples(load("registry.json"), build, "registry")
    examples(load("grammar.json"), build, "grammar")
    masked = load("isolated.json")
    pairs = load("ledger/balance-controls/diagnostic-pairs.json")
    for report in (masked, pairs):
        require((report["jarSha256"],report["soarSha256"],report["commit"]) == (build,BINARY,COMMIT), "pair build")
    require(final_pairs(masked, isolated=True) == final_pairs(pairs), "pair input changed")
    # The regular run batches the two unmasked pairs last. Join by identity, not position.
    normal = {(r["rule"], r["positive"]): r for r in pairs["cases"]}
    for single in masked["cases"]:
        code = single["rule"]
        regular = normal[code, single["positive"]]
        require(single["locations"] == regular["locations"], code)
        if single["positive"]:
            require(single["upstream"][code] == regular["upstream"][code], code)
            result[code]["isolatedPair"] = "isolated.json#" + code
    for v in VERSIONS:
        report = load(v+"-plan-dispatch.json")
        require(report["mysql"] == v and report["jarSha256"] == build, v)
        metadata(report["metadataPairs"])
    for code in METADATA:
        result[code]["dualMysql"] = "plan-dispatch:metadataPairs"
    return result
