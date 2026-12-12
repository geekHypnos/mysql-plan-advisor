"""Offline only. Convert an archived QAN aggregation, never fingerprints to SQL."""
import argparse
import csv
import hashlib
import json
from decimal import Decimal
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parent / 'public-cases/qan-week-20130701'


def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()


def replay(java, jar, auto):
    meta = json.loads((SOURCE/'batch.json').read_text())
    classes = []
    with (SOURCE/'top-templates.csv').open() as rows, (SOURCE/'template-shapes.csv').open() as shapes:
        for row, shape in zip(csv.DictReader(rows), csv.DictReader(shapes), strict=True):
            if any(row[k] != shape[k] for k in ('template_id', 'total_ms', 'calls')):
                raise ValueError('source row identity')
            classes.append(dict(attribute='fingerprint', checksum=row['fingerprint_id'],
                                fingerprint=shape['display_only_anon_fingerprint'],
                                query_count=int(row['calls']),
                                metrics={'Query_time':{'sum':str(Decimal(row['total_ms']) / 1000)}}))
    if len(classes)!=29 or len({c['checksum'] for c in classes})!=29:
        raise ValueError('wrong cohort')
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp)/'digest.json'
        path.write_text(json.dumps(dict(classes=classes), sort_keys=True))
        args=[java,'-jar',jar.resolve(),'workload','--digest',path,'--top','20','--format','json']
        report = json.loads(subprocess.check_output(args + (['--auto-optimize'] if auto else []),cwd=tmp,timeout=60))
        digest_hash=sha(path)
    top=sorted(classes,key=lambda c:(-Decimal(c['metrics']['Query_time']['sum']),c['checksum']))[:20]
    if [i['checksum'] for i in report['items']] != [c['checksum'] for c in top]:
        raise ValueError('ranking changed')
    if sum(c['query_count'] for c in top)!=226331714 or sum(Decimal(c['metrics']['Query_time']['sum']) for c in top)!=Decimal('21650.869049'):
        raise ValueError('top totals changed')
    if any(i.get('measurement') or i.get('candidates') for i in report['items']):
        raise ValueError('fingerprint became executable')
    if any(i['diagnosis']['reasonCode'] != 'NO_SAMPLE' for i in report['items']):
        raise ValueError('fingerprint intake reason changed')
    if auto:
        coverage=report['optimizationCoverage']
        if (coverage['reasons'] != {'NO_SAMPLE':20,'NOT_SELECTED':9}
                or coverage['importedTemplates'] != 29
                or any(stage['templates'] for stage in coverage['stages'].values())):
            raise ValueError('fingerprint intake denominator or eligibility changed')
    return dict(source=meta, sha256={n:sha(SOURCE/n) for n in ('batch.json','template-shapes.csv','top-templates.csv','provenance.json')},
                digestSha256=digest_hash,jarSha256=sha(jar),mode='auto' if auto else 'legacy',
                inputKind='NORMALIZED_FINGERPRINT',session='UNKNOWN',snapshot='UNAVAILABLE',imported=len(classes),
                seconds=str(sum(Decimal(c['metrics']['Query_time']['sum']) for c in classes)),topCalls=sum(c['query_count'] for c in top),
                rows=[dict(rank=i['rank'],checksum=i['checksum'],diagnosis=i['diagnosis']['reasonCode'],
                           verification=i['verification']['reasonCode']) for i in report['items']],
                optimizationCoverage=report.get('optimizationCoverage'))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar',type=Path)
    parser.add_argument('--java',default='java')
    parser.add_argument('--auto',action='store_true')
    print(json.dumps(replay(**vars(parser.parse_args())),ensure_ascii=False,indent=2))
