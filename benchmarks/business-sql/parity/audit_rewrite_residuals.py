"""Reconcile default rewrite differences with the same JAR's explicit previews/refusals."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

from oracle_rewrites import ARCHIVE, BINARY, COMMIT, compare, sha
from replay_rewrites import digest
from replay_workload_rewrites import read_cases, run_cases

GROUPS = {
    "having": (218, 222, 226),
    "countstar": (329, 333),
    "alwaystrue": (453, 457, 465, 485),
    "distinctstar": (594, 602),
    "or2in": (720, 734, 738, 742, 746),
}


def audit(archive, soar, jar, replay, java):
    baseline = json.loads(replay.read_text())
    build = sha(jar)
    if (sha(archive), sha(soar), baseline['commit'], baseline['archiveSha256'],
            baseline['soarBinarySha256'], baseline['jarSha256']) != (ARCHIVE, BINARY, COMMIT, ARCHIVE, BINARY, build):
        raise ValueError('mixed builds or wrong oracle')
    expected = {line: rule for rule, lines in GROUPS.items() for line in lines}
    rows = [r for r in baseline['fixtures'] if r['comparison'] == 'DIFFERENT' or
            (r['comparison'], r['upstreamVsInput']) == ('NO_LOCAL_CANDIDATE', 'DIFFERENT')]
    by_line = {r['line']: r for r in rows}
    if len(rows) != len(expected) or set(by_line) != set(expected):
        raise ValueError('residual inventory changed: review added AND removed cases')
    cases = [c for c in read_cases(archive)[0] if c.line in expected]
    results = []

    def record(_, case, rules, status, steps, outputs):
        r = by_line[case.line]
        rule = expected[case.line]
        if list(rules) != [rule] or r['rules'] != [rule] or r['inputSha256'] != digest(case.sql) or r['exitCode'] != 0:
            raise ValueError(('input/rule mismatch', case.line))
        default_reason = ('CANDIDATE_GENERATED' if rule == 'alwaystrue' else
                          ('AGGREGATE_GROUP_ORDINAL' if case.line == 329 else 'UNRESOLVED_COUNT_QUALIFIER')
                          if rule == 'countstar' else 'METADATA_REQUIRED')
        if r['localSteps'] != [rule + ':' + default_reason] or bool(r['candidateSql']) != (rule == 'alwaystrue'):
            raise ValueError(('default policy changed', case.line))
        if rule == 'countstar':
            if outputs or steps != r['localSteps'] or status != r['localReason']:
                raise ValueError(('invalid COUNT must stay refused', case.line))
            outcome = 'INVALID_GROUPING_REFUSED'
        else:
            if status != 'CANDIDATE_GENERATED' or steps != [rule + ':' + status] or len(outputs) != 1:
                raise ValueError(('missing explicit preview', case.line))
            candidate, = outputs
            agreement = compare(candidate, r['fixedStdout'])
            if agreement == 'DIFFERENT' and rule in ('having', 'or2in'):
                with tempfile.TemporaryDirectory() as cwd:
                    normalized = subprocess.check_output([str(soar.resolve()), '-online-dsn=', '-test-dsn=',
                        '-report-type=rewrite', '-rewrite-rules=standard', '-query', candidate],
                        text=True, cwd=cwd, timeout=30).strip()
                agreement = compare(normalized, r['fixedStdout'])
            if agreement not in ('LEXICAL', 'EXACT'):
                raise ValueError(('explicit preview differs from fixed output', case.line))
            outcome = 'NON_EQUIVALENT_FIXED_PREVIEW' if rule == 'alwaystrue' else 'EXPLICIT_FIXED_PREVIEW'
        results.append(dict(line=case.line, rule=rule, inputSha256=r['inputSha256'], defaultReason=default_reason,
                            explicitReason=steps[0].split(':')[1], outcome=outcome))

    run_cases(cases, jar, java, record, extra_consent=set(GROUPS)-{'countstar'})
    if sorted(r['line'] for r in results) != sorted(expected) or sha(jar) != build:
        raise ValueError('incomplete or changed build')
    return dict(commit=COMMIT, jarSha256=build, mysqlExecuted=False, cases=sorted(results, key=lambda r:r['line']))


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('archive','soar','jar','replay'):
        p.add_argument(name, type=Path)
    p.add_argument('--java',default='java')
    print(json.dumps(audit(**vars(p.parse_args())), indent=2))
