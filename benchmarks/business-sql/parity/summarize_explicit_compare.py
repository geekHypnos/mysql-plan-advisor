"""Extract only public metrics from one successful packaged WorkloadReleaseIT run."""
import argparse
import json
from pathlib import Path


def summary(run):
    version = run.parent.name
    if version not in ('8.0.20', '8.0.44'):
        raise ValueError('unexpected database version')
    doc = json.loads((run / 'explicit-public.json').read_text())
    item, = doc['items']
    m = item['measurement']
    idx = len(item['candidates']) - 1
    assert item['candidates'][idx]['ruleCode'] == 'or2in'
    assert m['candidatePath'] == f'$.items[0].candidates[{idx}]'
    assert m['equalResults'] and m['resultRows'] == 3 and m['measuredPairs'] == 8
    out = dict(mysql=version, rule='or2in', equalResults=True, resultRows=3, pairs=8,
               reason=item['verification']['reasonCode'], comparison=m['comparison'])
    for side in ('before', 'after'):
        obs = m[side]
        assert len(obs['rounds']) == 8
        out[side] = {k: obs[k] for k in ('rowsExaminedMedian', 'serverMsMedian')}
        out[side]['plan'] = [{k: n[k] for k in ('path', 'access', 'key', 'estimatedRows')} for n in obs['accessPlan']]
    return out


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('run', type=Path)
    print(json.dumps(summary(parser.parse_args().run), ensure_ascii=False, indent=2))
