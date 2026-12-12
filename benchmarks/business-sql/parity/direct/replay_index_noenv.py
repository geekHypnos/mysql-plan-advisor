"""Compare pinned no-DB advisor output with the packaged workload (no database)."""
import argparse
import json
import re
import sys
import tempfile
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent.parent))
from replay_workload_types import run_workload

# Explicit extensions only: do not allow arbitrary extra/missing suggestions.
LOCAL_ONLY = {
    'select * from t where a=1': 'a',
    'update t set b=1 where a=1': 'a',
    'select * from t x where a=1': 'a',
    'select a from t group by a': 'a',
}

# Native mode uses predicate semantics, not the fixed callback's syntactic range budget.
NATIVE_RANGE_COLUMNS = {
    'a between 4 and 1': (), 'a not between 4 and 1': (),
    'a between 4 and 1 and b>0': ('b',), 'a not between 4 and 1 and b>0': ('b',),
    'a in (1,null) and b>2': ('a','b'), 'a in (null) and b>2': ('b',),
    'a in (null,null)': (),
}

def normalized(ddl):
    # Case fold SQL keywords, never identifiers.
    return re.sub(r'`[^`]*`|[a-zA-Z]+',
                  lambda m: m[0] if m[0].startswith('`') else m[0].upper(), ddl)

def replay(jar, java):
    oracle = [json.loads(line) for line in (HERE/'index-noenv.jsonl').read_text().splitlines()]
    results = Counter()
    queries = [r['sql'] for r in oracle if r['prefix'] == 'idx_']
    assert len(queries) == len(set(queries)) == 74 and len(oracle) == 148
    with tempfile.TemporaryDirectory() as tmp:
        for prefix in ('idx_', 'qa_'):
            records = [r for r in oracle if r['prefix'] == prefix]
            assert [r['sql'] for r in records] == queries
            config = Path(tmp)/'config.json'
            config.write_text(json.dumps({'index-prefix': prefix}))
            for mode in ((), ('--soar-rule-policy',)):
                items = run_workload(list(enumerate(queries)), ['fixture']*len(queries), tmp, java,
                                     jar.resolve(), '--soar-index-advice', '--soar-config', str(config), *mode)
                for r, item in zip(records, items, strict=True):
                    stage = item['indexAdvice']
                    expected = sorted(map(normalized, r['ddl']))
                    col = LOCAL_ONLY.get(r['sql'])
                    if col and not mode:
                        assert not expected
                        expected = [f'ALTER TABLE `t` ADD INDEX `{prefix}{col}` (`{col}`)']
                    # Never turn a query alias into a physical ALTER TABLE target.
                    alias = any(re.match(r'ALTER TABLE `(?:x|y|T)` ', d) for d in expected)
                    if alias:
                        expected = sorted({re.sub(r'^ALTER TABLE `(?:x|y|T)` ', 'ALTER TABLE `t` ', d) for d in expected})
                    predicate = r['sql'].removeprefix('select * from biz.t where ')
                    native_range = predicate in NATIVE_RANGE_COLUMNS and not mode
                    if native_range:
                        expected = [f'ALTER TABLE `biz`.`t` ADD INDEX `{prefix}{c}` (`{c}`)' for c in NATIVE_RANGE_COLUMNS[predicate]]
                    hints = stage['suggestions']
                    if mode and predicate in NATIVE_RANGE_COLUMNS:
                        assert any(h['columns']==['a'] and '启发式' in h['validation'] for h in hints), predicate
                    if mode:
                        assert stage['compatibilityBasis'] == 'FIXED_EMPTY_DEFAULT_DATABASE'
                        references = [ref for h in hints for ref in h['fixedReferenceTargets']] + stage.get('unattachedFixedReferences', [])
                        assert all(ref['comparisonOnly'] and ref['executed'] is False for ref in references)
                        assert sorted(normalized(ref['ddlPreview']) for ref in references) == sorted(map(normalized,r['ddl'])), r['sql']
                        results['strict reference DDL match'] += 1
                        if alias:
                            assert all('不把别名当作 DDL 目标' in h['validation'] for h in hints)
                    actual = sorted(normalized(h['ddlPreview']) for h in hints)
                    if actual != expected:
                        raise ValueError((r['sql'], prefix, expected, actual))
                    assert stage['reasonCode'] == ('UNVERIFIED_HINTS' if expected else 'NO_INDEX_HINT')
                    assert all(h['executed'] is False and h['status']=='SCHEMA_UNVERIFIED' for h in hints)
                    for h in hints:
                        assert h['locations'] and len(h['columns']) == 1
                        for loc in h['locations']:
                            a,b=loc['span']['start'],loc['span']['end']
                            assert loc['source']=='example.query' and 0<=a<b<=len(r['sql'])
                            assert r['sql'][a:b].split('.')[-1].lower()==h['columns'][0].lower(), (r['sql'],loc)
                    results[('strict: ' if mode else 'native: ') + ('physical alias target' if alias else 'native predicate semantics' if native_range else 'local extension' if col and not mode else 'fixed match')] += 1
    return dict(results)

if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('jar', type=Path)
    p.add_argument('--java', default='java')
    args = p.parse_args()
    print(replay(args.jar, args.java))
