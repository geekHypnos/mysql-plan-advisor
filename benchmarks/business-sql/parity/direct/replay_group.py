"""Compare an actual fixed Go callback binary with the packaged offline workload CLI."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile

CASES = [
    "select count(*) from t group by 'abc'", "select k from t group by 1",
    "select k from t group by k,1", "select * from (select k from t group by 1) as v",
    "select count(*) from t group by null", "select k from t group by -1",
    "select k from t group by -1.50", "select k from t group by ?",
    *("select k from t group by " + key for key in (
        '"abc"', ":param", "b'01'", "x'01'", "0xFF", "'tag#1'", "'a/*b'", "'a--b'",
        "(1)", "-0x20", "true", "'tag#1', :param")),
    "select count(*) from probe_rows where 0 = 1 group by 'constant'",
]


REFERENCE = Path(__file__).with_name('group-results.json')


def evaluate(java, jar, upstream):
    rows = [dict(attribute='fingerprint', checksum=f'{i+1:02X}', fingerprint=q, query_count=1,
                 metrics={'Query_time': {'sum': '1'}}, example={'query': q}) for i,q in enumerate(CASES)]
    with tempfile.TemporaryDirectory() as d:
        src, private = (Path(d)/n for n in ('digest.json','private.json'))
        src.write_text(json.dumps({'classes': rows}))
        base=[java, '-jar', jar, 'workload', '--digest', src, '--top', str(len(rows)), '--format', 'json']
        def read(opts):
            data=json.loads(subprocess.check_output([*base,*opts],text=True,timeout=30))
            items={item['checksum']:item for item in data['items']}
            if set(items)!={row['checksum'] for row in rows} or len(data['items'])!=len(rows):
                raise ValueError('incomplete workload batch')
            return items
        if any('directGroupByConst' in item for item in read([]).values()):
            raise ValueError('unregistered callback active by default')
        public=read(['--direct-groupbyconst','--include-sql','--private-report',private])
        items = {i['checksum']:i for i in json.loads(private.read_text())['items']}
    out = []
    for row, expected in zip(rows, upstream, strict=True):
        q=row['example']['query']
        item=items[row['checksum']]
        actual=item.get('_private',{}).get('directGroupByConstSql',q)
        status=item['directGroupByConst']['reasonCode']
        preview=item['directGroupByConst']
        pub=public[row['checksum']]
        if preview.get('executable') is not False or preview!=pub['directGroupByConst'] or '_private' in pub:
            raise ValueError('invalid public preview boundary')
        if status=='SEMANTICS_CHANGE_PREVIEW':
            edited=q
            for span in reversed(preview['locations']):
                start,end=span['start'],span['end']
                if not 0<=start<end<=len(q) or not q[start:end].lower().startswith('group by '):
                    raise ValueError((q,span))
                edited=edited[:start]+edited[end:]
            if not preview['locations'] or actual!=edited.strip() or actual==q:
                raise ValueError('candidate and source edits disagree')
        elif status!='NO_LITERAL_ONLY_GROUP' or 'directGroupByConstSql' in item.get('_private',{}):
            raise ValueError('unexpected no-candidate contract')
        # Only two frozen cases need layout allowances. Do not normalize inside data.
        equivalent=actual==expected or (q==CASES[2] and actual==q and expected==q.replace('k,1','k, 1')) or (
            q==CASES[3] and actual.replace('t )','t)')==expected)
        if not equivalent:raise ValueError((q,actual,expected))
        out.append(dict(input=q, upstream=expected, candidateOrOriginal=actual, reason=status))
    return out


def replay(jar,java):
    expected=json.loads(REFERENCE.read_text())
    if [r['input'] for r in expected]!=CASES:raise ValueError('changed fixed callback corpus')
    rows=evaluate(java,jar,[r['upstream'] for r in expected])
    if rows!=expected:raise ValueError('changed preview or reason relative to reference')
    return dict(cases=len(rows), previews=sum(r['reason']=='SEMANTICS_CHANGE_PREVIEW' for r in rows),
                defaultEnabled=False, executable=False)


def run(oracle,java,jar):
    upstream=subprocess.check_output([oracle,*CASES],text=True,timeout=30).splitlines()
    print(json.dumps(evaluate(java,jar,upstream),indent=2))


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    for name in ('oracle','java','jar'):p.add_argument(name)
    run(**vars(p.parse_args()))
