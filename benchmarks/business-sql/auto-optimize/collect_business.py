"""Independent v0.4 controls. Never infer workload weights from synthetic examples."""
import argparse
import csv
import hashlib
import json
import math
import re
from decimal import Decimal
from pathlib import Path

from collect import HERE, ROOT, collect_trials, read, require, save, sha, verify

VERSIONS = ('8.0.20', '8.0.44', '8.4.4')
OLD = '6a2f527898559b6c24dc5478637774902dd1db3916bbdaeea5486666cb73e1a3'
REJECT = 'SOURCE_OUTSIDE_COMPARE_SHAPE'
GOOD = {'three', 'manager', 'left', 'right', 'correlated', 'duplicates'}
JAR = ROOT / 'target/mysql-plan-advisor-0.1-SNAPSHOT.jar'
CASES = HERE / 'business-v04.tsv'
SCHEMA = HERE / 'business-v04.sql'


def summarize(items):
    stages = ('diagnosed', 'located', 'candidate', 'admitted', 'consistent', 'measured', 'recommended')
    counts = {k: [0, Decimal(0)] for k in ('imported', *stages)}
    seen = set()
    reasons = {}
    for item in items:
        key, seconds = item['id'], Decimal(item['seconds'])
        if key in seen or not key or not seconds.is_finite() or seconds < 0:
            raise ValueError('invalid template or duration')
        seen.add(key)
        reached = max((stages.index(stage)+1 for stage in item['outcomes']), default=0)
        for stage in ('imported', *stages[:reached]):
            counts[stage][0] += 1
            counts[stage][1] += seconds
        if reached < len(stages):
            reasons[key] = item.get('reason', 'UNKNOWN')
    result = {'notRecommended': reasons}
    for stage, values in counts.items():
        for unit, value, total in zip(('Templates', 'Seconds'), values, counts['imported']):
            result[stage+unit] = value
            if stage != 'imported':
                result[stage+unit+'Share'] = Decimal(value)/total if total else None
    return result


def public(data):
    raw = json.dumps(data, ensure_ascii=False)
    require(not re.search(r'(?i)"(?:_private|sql|sql_?text|sourceSql|candidateSql|password|url|user|originalSql|query)"\s*:'
                          r'|jdbc:|fixture-pass|2024-02-29|2024-03-01|/Users/|/Volumes/|/private/|\bselect\s+[^"]*\bfrom\s+|\bdate\([ae]\.created_at\)', raw),
            'private data in public report')
    return data


def side(metrics):
    plan = metrics['accessPlan']
    require(plan and all(p['path'].startswith('root/') and p['access'] for p in plan), 'missing plan')
    for sample in metrics['rounds']:
        require(type(sample['rowsExamined']) is int and math.isfinite(sample['serverMs']), 'invalid metric')
    return dict(plan=[dict(path=p['path'], access=p['access']) for p in plan],
                rowsExamined=metrics['rowsExaminedMedian'], serverMs=metrics['serverMsMedian'])


def measure(item, case):
    opt = item['optimization']
    status = verify(opt)
    candidate, = opt['candidates']
    edit, = candidate['edits']
    span = edit['span']
    predicate = case['sql'].split(' WHERE ', 1)[1]
    require(edit['blockId'] == 0 and case['sql'][span['start']:span['end']] == predicate, 'predicate span')
    rule = 'POSITIVE_EXISTS_SEMIJOIN' if case['shape'] == 'exists' else 'DATE_EQ_TO_RANGE'
    require(edit['rule'] == rule and candidate['id'] == 'C1' and candidate['status'] == 'COMPARED', 'wrong candidate')
    require(item['verification']['reasonCode'] == 'MEASURED' and
            opt['resultRows'] == len(case['expected'].split(';')), 'result count')
    before = side(opt['baseline'])
    after = side(candidate)
    wins = sum(a['serverMs'] < b['serverMs'] for a, b in
               zip(candidate['rounds'], opt['baseline']['rounds'], strict=True))
    require(opt['decision']['scores'][0]['wins'] == wins, 'wrong wins')
    return dict(before=before, after=after, pairedRounds=8, wins=wins, decision=status,
                reason=opt['decision']['scores'][0]['reasonCode'])


def server(run, version, build, cases):
    meta = read(run/'meta.json')
    require(meta['version'] == version and meta['jar'] == build and meta['baseline'] == OLD, 'build identity')
    require(meta['schema'] == sha(SCHEMA) and meta['cases'] == sha(CASES), 'fixture identity')
    require(meta['shadowRejected'] and meta['invalidDateRejected'] and meta['keyMismatchRejected']
            and meta['emptyAndNull'] and meta['mismatchRejected'], 'missing controls')
    require(set(meta['bags']) == GOOD, 'bag ids')
    for name, code in [('invalid', 'DATE_INTEGRITY_UNKNOWN'), ('key-domain', 'SHAPE_PROOF_MISSING')]:
        negative = public(read(run/(name+'.json')))
        require(negative['verification']['reasonCode'] == code and 'order' not in negative['optimization']
                and not negative['optimization']['decision'].get('winner'), name)
        if name == 'key-domain':
            require(negative['verification']['detailCode'] == 'KEY_DOMAIN_MISMATCH' and
                    'originalPlan' not in negative, 'unproven key was explained')
    controls = {}
    weights = []
    for kind in ('join3', 'self', 'outer', 'exists'):
        group = [c for c in cases if c['shape'] == kind]
        report = public(read(run/(kind+'.json')))
        old = public(read(run/(kind+'-old.json')))
        digest = read(run/(kind+'-digest.json'))['classes']
        private = read(run/(kind+'-private.json'))['items']
        require(len(group) == report['optimizationCoverage']['importedTemplates'] ==
                old['optimizationCoverage']['importedTemplates'], 'dropped denominator')
        window = []
        for i, (case, item, prior, source, detail) in enumerate(zip(
                group, report['items'], old['items'], digest, private, strict=True)):
            key = case['id']
            require(item['checksum'] == prior['checksum'] == source['checksum'] == detail['checksum']
                    == format(160+i, 'X') and source['example']['query'] == case['sql'], 'lost identity')
            require(prior['verification']['reasonCode'] == 'UNSUPPORTED_ONLINE_SHAPE'
                    and 'order' not in prior['optimization'], 'baseline drift')
            row = dict(shape=kind, oldShape=case['baseline'], oldReason=prior['verification']['reasonCode'])
            controls[key] = row
            require(item['totalSeconds'] == prior['totalSeconds'] == 100-i, 'ranking weight drift')
            located = any(h.get('locations') for h in item['findings'])
            outcome = dict(id=key, seconds=str(item['totalSeconds']), outcomes=[],
                           reason=item['optimization']['decision']['reasonCode'])
            if item['diagnosis']['status'] == 'COMPLETED':
                outcome['outcomes'].append('located' if located else 'diagnosed')
            window.append(outcome)
            if case['expected'] == REJECT:
                opt = item['optimization']
                require(item['verification']['reasonCode'] == REJECT and opt['decision']['reasonCode'] == REJECT
                        and not opt['decision'].get('winner') and not opt['candidates'] and 'order' not in opt,
                        'unexpected admission ' + key)
                row.update(rejection=REJECT, detail=item['verification'].get('detailCode'))
                continue
            one = public(read(run/(key+'-single.json')))
            saved = read(run/(key+'-single-private.json'))
            require(saved['sql'] == detail['_private']['sourceSql'] == case['sql'] and
                    saved['_private']['candidateSql'] == detail['_private']['candidateSql'], 'different inputs')
            bag = ';'.join(sorted(case['expected'].split(';')))
            require(hashlib.sha256(bag.encode()).hexdigest() == meta['bags'][key], 'bag mismatch')
            row.update(resultRows=item['optimization']['resultRows'], equalResults=True,
                       workload=measure(item,case), single=measure(one,case))
            outcome['outcomes'].append('recommended' if row['workload']['decision']=='RECOMMENDED' else 'measured')
        weights.extend(window)
        observed = summarize(window)
        coverage = report['optimizationCoverage']
        require(observed['importedSeconds'] == coverage['importedSeconds'], 'lost seconds')
        for key, stage in coverage['stages'].items():
            prefix = {'equalResults':'consistent', 'generated':'candidate'}.get(key, key)
            require(observed[prefix+'Templates'] == stage['templates'] and
                    observed[prefix+'Seconds'] == stage['seconds'], 'coverage drift: '+key)
    require(set(controls) == {c['id'] for c in cases}, 'missing cases')
    _, _, _, _, old_matrix = collect_trials(version, build)
    summary = summarize(weights)
    # Preserve decimal shares without silently rounding synthetic time weights.
    coverage = {k: str(v) if isinstance(v, Decimal) else v for k,v in summary.items()}
    return dict(controls=controls, syntheticCoverage=coverage, newlyMeasured=sorted(GOOD), lost=[], mismatches=[],
                legacyWins=list(sorted(k for k,v in old_matrix.items() if v == 'RECOMMENDED')))


def collect(runs):
    with CASES.open() as f:
        cases = list(csv.DictReader(f, delimiter='\t'))
    require(len(cases) == len({c['id'] for c in cases}) == 40 and
            {c['id'] for c in cases if c['expected'] != REJECT} == GOOD, 'invalid cases')
    require(all(c['source'] == 'synthetic' and c['parameters'] == 'literal' and
                c['baseline'] == ('semi' if c['shape'] == 'exists' else 'join') for c in cases), 'fixture provenance')
    require(all(any((runs/v).glob('run-*')) for v in VERSIONS), 'missing version')
    build = sha(JAR)
    servers = {}
    for version in VERSIONS:
        run = max((runs/version).glob('run-*'), key=lambda p:p.stat().st_mtime_ns, default=None)
        require(run is not None and run.stat().st_mtime_ns >= JAR.stat().st_mtime_ns, 'missing or stale '+version)
        servers[version] = server(run, version, build, cases)
    require(any(s['legacyWins'] for s in servers.values()), 'missing gain control')
    return public(dict(jarSha256=build, baselineSha256=OLD, schemaSha256=sha(SCHEMA), casesSha256=sha(CASES),
                       syntheticOnly=True, weeklySavings=None, servers=servers))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runs', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    save(args.output, collect(args.runs))
