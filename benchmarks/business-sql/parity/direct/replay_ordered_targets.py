"""Check ALT.002 against frozen target keys, not default per-statement diagnostic output."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

REFERENCE = Path(__file__).with_name('alter-targets.jsonl')


def replay(jar, java):
    cases = [json.loads(row) for row in REFERENCE.read_text().splitlines()]
    groups = check_batch(jar, java, cases)
    # Replace the ADD with an unqualified ALTER targeting a different key.
    pairs = {}
    for label, index in [('positive',1),('negative',10)]:
        batch = [cases[index],cases[6]]
        groups_for_pair = check_batch(jar, java, batch)
        if groups_for_pair != ({'app.t':[0,1]} if label=='positive' else {}):
            raise ValueError('unexpected ordered pair')
        pairs[label] = [r['sql'] for r in batch]
    return dict(statements=len(cases), groups=groups, executed=False, pair=pairs)


def check_batch(jar, java, cases):
    expected = {}
    for i, case in enumerate(cases):
        if target := case['countedKey'].replace('`', ''):
            expected.setdefault(target, []).append(i)
    expected = {key: indexes for key, indexes in expected.items() if len(indexes) >= 2}
    with tempfile.TemporaryDirectory() as td:
        directory = Path(td)
        source, digest = directory/'ddl.json', directory/'digest.json'
        source.write_text(json.dumps([c['sql'] for c in cases]))
        digest.write_text(json.dumps({'classes': []}))
        output = subprocess.check_output([java, '-jar', str(jar.resolve()), 'workload', '--digest', digest,
                  '--format', 'json', '--ordered-ddl', source, '--soar-rule-policy'], text=True, timeout=30)
    batch = json.loads(output)['orderedDdl']
    actual = {}
    for hit in batch['findings']:
        name = hit['target']
        if name in actual or (hit['code'], hit['severity']) != ('ALT.002', 'L2'):
            raise ValueError('unexpected repeated-target diagnostic')
        actual[name] = []
        for loc in hit['locations']:
            index = loc['statementIndex']
            span = loc['span']
            sql = cases[index]['sql']
            if loc['source'] != 'ordered-ddl' or sql[span['start']:span['end']].replace('`', '').lower() != name:
                raise ValueError('incorrect ordered-DDL source span')
            actual[name].append(index)
    if actual != expected or batch['rewrite']['reasonCode'] != 'NOT_REQUESTED' or batch['indexNameHistory']['executed'] is not False:
        raise ValueError('ordered-target replay differs')
    return actual


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('--java', default='java')
    print(json.dumps(replay(**vars(parser.parse_args())), indent=2))
