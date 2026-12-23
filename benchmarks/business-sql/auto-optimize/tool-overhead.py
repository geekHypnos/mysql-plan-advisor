"""Local v0.4/v0.5 replay-cost gate. No database or network needed.

Run on an otherwise idle macOS/Linux host with the same JAVA_HOME for both JARs:
python3 tool-overhead.py --baseline old.jar --candidate new.jar --output report.json

Each fresh JVM warms both offline paths before recording nearest-rank latency.
batchNs is elapsed time per 63-query diagnosis pass, excluding AST-only samples.
JDBC counts include all execute/executeQuery calls in AutomaticComparison.single
using a fixed synthetic schema and stub counters in separate, untimed JVMs.
They measure changes in code paths, NOT live MySQL coverage or SQL performance.
Missing old findings/rules, extra JDBC calls or two failed timing groups exit 1.
"""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import platform
from statistics import median
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
FLAGS = ['-Xms128m', '-Xmx128m', '-XX:+UseSerialGC', '-XX:ActiveProcessorCount=2',
         '-XX:TieredStopAtLevel=1']
WARMUP, PASSES = 5, 16
GATES = ('astP95Ns', 'reviewP95Ns', 'batchNs', 'peakRssBytes')


def corpus():
    cases = []
    for suite in ('controls', 'extended', 'business-v04'):
        with (HERE / (suite + '.tsv')).open() as stream:
            for row in csv.DictReader(stream, delimiter='\t'):
                if suite == 'controls' and row['id'] == 'year':
                    continue  # same query as extended/year
                cases.append(dict(id=suite + '/' + row['id'], shape=row.get('shape', 'rows'),
                                  sql=row['sql'], setup=row.get('setup', 'base')))
    if len(cases) != 63 or len({c['id'] for c in cases}) != 63:
        raise ValueError('unexpected old corpus')
    return cases


def timed(command):
    # wait4 gives this exact JVM's lifetime high-water mark, not max(children so far).
    with tempfile.TemporaryFile() as stream, subprocess.Popen(command, stdout=stream) as proc:
        _, status, usage = os.wait4(proc.pid, 0)
        proc.returncode = os.waitstatus_to_exitcode(status)
        if proc.returncode:
            raise subprocess.CalledProcessError(proc.returncode, command)
        stream.seek(0)
        data = json.load(stream)
    data['peakRssBytes'] = usage.ru_maxrss * (1 if sys.platform == 'darwin' else 1024)
    if min(data.values()) <= 0:
        raise ValueError('invalid measurement')
    return data


def group(commands, measure=timed):
    rounds = []
    for i in range(5):
        order = list(commands)[::1 if i % 2 == 0 else -1]
        rounds.append({name: measure(commands[name] + [str(WARMUP), str(PASSES)]) for name in order})
    medians = {name: {k: median(r[name][k] for r in rounds) for k in rounds[0][name]} for name in commands}
    a, b = medians['baseline'], medians['candidate']
    return dict(rounds=rounds, medians=medians, changePct={k: round(100*(b[k]/a[k]-1), 3) for k in a},
                exceeded=[k for k in GATES if 100*b[k] > 115*a[k]])


def regressions(baseline, candidate):
    from collections import Counter
    problems = {}
    if baseline.keys() != candidate.keys():
        raise ValueError('case set changed')
    for key, old in baseline.items():
        new = candidate[key]
        lost = [k for k in ('diagnosed', 'measured') if old.get(k) and not new.get(k)]
        for k in ('rules', 'codes'):
            if Counter(old.get(k, [])) - Counter(new.get(k, [])):
                lost.append(k)
        if new['jdbcRequests'] > old['jdbcRequests']:
            lost.append('jdbcRequests')
        if lost:
            problems[key] = lost
    return problems


def compare(commands, coverage, measure=timed):
    counts = {name: {field: sum(bool(item.get(field)) for item in items.values())
                     for field in ('diagnosed', 'codes', 'rules', 'measured')}
              for name, items in coverage.items()}
    if counts['baseline']['measured'] != 22 or counts['baseline']['diagnosed'] != 63:
        raise ValueError('unexpected v0.4 controls; verify JAR and test connection')
    issues = regressions(**coverage)
    groups = [group(commands, measure)]
    if groups[0]['exceeded']:
        groups.append(group(commands, measure))
    return dict(coverage=coverage, templateCounts=counts, regressions=issues, groups=groups,
                passed=not (groups[-1]['exceeded'] or issues))


def baseline_version(path):
    sha = hashlib.sha256(path.read_bytes()).hexdigest()
    if sha == '399fbc09d1db640027de19f1c9e2a566cecf0fa3038b2f349cccefa7d1855609':
        return 'v0.5.0'
    if sha == 'ab834a6e82a3ce83bf52e52073f10055e635b70897fd7bce0e821d897c684914':
        return 'v0.6.0'
    if sha == '151b36b8ccfa187fcc3aeb353192275688211038c834b3b9637977beb890a2fe':
        return 'v0.6.2'
    if sha == 'da908a8c3de2ca7e4914f1d70da70a39137a27376585f02b2852563ebee6cbc8':
        return 'v0.6.1'
    if sha == '89737985befe1367d5af072c5fb8c63894478e65bcd953e06304b24a27c6f7e9':
        return 'v0.6.3'
    return 'legacy'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--baseline-version', choices=['legacy', 'v0.5.0', 'v0.6.0', 'v0.6.1', 'v0.6.2', 'v0.6.3'])
    for name in ('baseline', 'candidate', 'output'):
        parser.add_argument('--' + name, required=True, type=Path)
    args = parser.parse_args()
    jars = dict(baseline=args.baseline, candidate=args.candidate)
    version = baseline_version(args.baseline)
    if args.baseline_version and args.baseline_version != version:
        parser.error('baseline SHA-256 does not match requested version')
    java = Path(os.environ['JAVA_HOME']) / 'bin' if 'JAVA_HOME' in os.environ else Path()
    cases = corpus()
    encoded = json.dumps(cases).encode()
    report = dict(java=subprocess.check_output([java/'java', '-version'], stderr=subprocess.STDOUT, text=True).strip(),
                  os=platform.system(), arch=platform.machine(), flags=FLAGS, concurrency=1,
                  corpusSha256=hashlib.sha256(encoded).hexdigest(), templates=len(cases),
                  jarSha256={k: hashlib.sha256(v.read_bytes()).hexdigest() for k, v in jars.items()},
                  warmupPasses=WARMUP, measuredPasses=PASSES,
                  scope='batchNs: mean full reviewSql pass; peak RSS: entire timing JVM; coverage: synthetic JDBC only')
    with tempfile.TemporaryDirectory() as tmp:
        inputs = Path(tmp) / 'cases.json'
        inputs.write_bytes(encoded)
        subprocess.run([java/'javac', '-proc:none', '-cp', jars['baseline'], '-d', tmp,
                        HERE/'ToolOverhead.java', HERE/'CountingJdbc.java'], check=True)
        commands = {k: [java/'java', *FLAGS, '-cp', tmp + os.pathsep + str(jar),
                        'advisor.core.ToolOverhead', inputs] for k, jar in jars.items()}
        coverage = {k: json.loads(subprocess.check_output(cmd + ['coverage'])) for k, cmd in commands.items()}
        for items in coverage.values():
            if set(items) != {c['id'] for c in cases}:
                raise ValueError('missing coverage')
        if version != 'legacy':
            frozen = HERE.parent/'acceptance/2026-12-15-group-page-v05/tool-overhead-v05.json'
            if version == 'v0.6.0':
                frozen = HERE.parent/'acceptance/2026-12-15-index-v06/tool-overhead-v06.json'
            if version == 'v0.6.1':
                frozen = HERE.parent/'acceptance/2026-12-22-readonly-index-compare/tool-overhead-v061.json'
            if version == 'v0.6.2':
                frozen = HERE.parent/'acceptance/2026-12-23-automatic-shapes-v062/tool-overhead-v062.json'
            if version == 'v0.6.3':
                frozen = HERE.parent/'acceptance/2026-12-23-automatic-v063/tool-overhead-v063.json'
            prior = json.loads(frozen.read_text())
            if coverage['baseline'] != prior['coverage']['candidate'] or prior['corpusSha256'] != report['corpusSha256']:
                raise ValueError(f'{version} coverage or corpus differs from the archived controls')
        report.update(compare(commands, coverage))
        if version != 'legacy':
            report['baselineVersion'] = version
            subprocess.run([java/'javac','-proc:none','-cp',args.candidate,'-d',tmp,HERE/'IndexSummaryOverhead.java'],check=True)
            report['indexSummary'] = json.loads(subprocess.check_output(
                [java/'java', *FLAGS, '-cp', tmp + os.pathsep + str(args.candidate), 'advisor.cli.IndexSummaryOverhead']))
    args.output.write_text(json.dumps(report, indent=2) + '\n')
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    sys.exit(main())
