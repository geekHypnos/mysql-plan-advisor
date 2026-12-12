"""Compare complete rule sets on the statement-type/grammar inventory, not just its target rule."""
import argparse
import hashlib
import json
import subprocess
import tempfile
from pathlib import Path

from oracle import observe, run_workload
from oracle_rewrites import ARCHIVE, BINARY, sha
from replay_workload_types import inputs


SIZES = {"membership":103, "aliases":52, "registry":125, "grammar":113, "statements":103, "rewrite-inputs":107, "index-inputs":85}


def source_spans(sql, findings, code):
    # Offsets in the workload JSON are relative to the original Java UTF-16 string.
    raw = sql.encode("utf-16-le")
    spans = []
    for finding in findings:
        if finding["code"] != code:
            continue
        if code == "ERR.000" and finding.get("observedServerError") is not False:
            raise ValueError("cannot report a server error on an offline example")
        for loc in finding["locations"]:
            span = loc.get("span")
            if loc.get("source") != "example.query" or not span:
                raise ValueError("missing source span")
            a, b = span["start"], span["end"]
            if not 0 <= a < b <= len(raw)//2 or not raw[a*2:b*2].decode("utf-16-le").strip():
                raise ValueError("invalid source span")
            spans.append([a, b])
        if not finding["locations"]:
            raise ValueError(f"unlocated {code} finding")
    return spans


def grammar_evidence(sql, findings):
    return source_spans(sql, findings, "ERR.000")


def audit(archive, binary, jar, java, corpus="statements"):
    if sha(archive) != ARCHIVE or sha(binary) != BINARY:
        raise ValueError('wrong reference build')
    build = sha(jar)
    if corpus == "statements":
        cases = list(inputs(archive))
    elif corpus == "registry":
        from audit_soar_static import registry_examples
        cases = registry_examples(archive)
        if len(cases) != 125 or len({name for name, _ in cases}) != 125:
            raise ValueError("fixed registry drift")
    elif corpus in ("grammar","aliases","membership"):
        name = "alias" if corpus == "aliases" else corpus
        lines = (Path(__file__).parent / f"direct/{name}-cases.txt").read_text().splitlines()
        cases = [(f"{name}:{i}", sql) for i, sql in enumerate(lines, 1)]
        if len(set(lines)) != len(lines) or any(not sql.strip() for sql in lines):
            raise ValueError("empty or duplicate fixture")
    elif corpus == "index-inputs":
        from replay_noenv import read_cases
        cases = [(f"common/cases.go:{line}", sql) for line, sql in read_cases(archive)]
    else:
        from replay_workload_rewrites import read_cases
        cases = [(f"{c.function}:{c.line}[{i}]", sql)
                 for c in read_cases(archive)[0] for i, sql in enumerate(c.sql)]
    rows = []
    with tempfile.TemporaryDirectory() as tmp:
        def fixed(mode, sql):
            return subprocess.check_output([str(binary.resolve()), '-online-dsn=', '-test-dsn=',
                '-report-type='+mode, '-query', sql], cwd=tmp, text=True, timeout=30).strip()
        fps = [fixed('fingerprint', c[1]) for c in cases]
        local = run_workload(cases, fps, tmp, java, jar.resolve(), '--soar-rule-policy')
        for (kind, sql, *_), item in zip(cases, local, strict=True):
            raw = fixed('json', sql)
            report = observe(raw) if raw else []
            row = dict(kind=kind, inputSha256=hashlib.sha256(sql.encode()).hexdigest(), statements=len(report))
            if len(report) == 1:
                expected = {(r['id'], r['level']) for r in report[0]['rules'] if r['id'] != 'OK'}
                actual = {(r['code'], r.get('severity', '')) for r in item['findings']}
                if corpus in ("registry", "grammar", "aliases", "membership"):
                    row.update(fixedRules=sorted(expected), localRules=sorted(actual),
                               grammarSpans=grammar_evidence(sql, item["findings"]))
                if corpus == "aliases":
                    row["aliasSpans"] = {code:source_spans(sql, item["findings"], code)
                                         for code, _ in sorted(actual) if code.startswith("ALI.")}
                if corpus == "membership":
                    tracked = {"ARG.001","ARG.002","ARG.004","ARG.005","ARG.011","CLA.009","SUB.001","SUB.006"}
                    row["predicateSpans"] = {code:source_spans(sql, item["findings"], code)
                                             for code, _ in sorted(actual) if code in tracked}
                row.update(missing=sorted(expected-actual), extra=sorted(actual-expected))
            rows.append(row)
    comparable = [r for r in rows if r['statements'] == 1]
    matched = sum(not r['missing'] and not r['extra'] for r in comparable)
    if build != sha(jar):
        raise ValueError("mixed builds")
    return dict(soarSha256=BINARY, archiveSha256=ARCHIVE, jarSha256=build, rows=rows, liveMysql=False,
                corpus=corpus, samples=len(rows), incomparable=len(rows)-len(comparable), matched=matched, mismatched=len(comparable)-matched)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('archive', 'binary', 'jar'):
        parser.add_argument(key, type=Path)
    parser.add_argument('--java', default='java')
    parser.add_argument('--corpus', choices=tuple(SIZES), default='statements')
    parser.add_argument('--require-match', action='store_true', help='fail on incomplete inventory, extra or missing rules/levels')
    args = vars(parser.parse_args())
    strict = args.pop('require_match')
    report = audit(**args)
    print(json.dumps(report, indent=2))
    if strict and (report['samples'] != SIZES[report['corpus']] or report['mismatched'] or report['incomparable']):
        raise SystemExit("fixed statement diagnostic inventory regression")
