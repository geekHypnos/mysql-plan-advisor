"""Reproduce the public A/B offline check: python3 review_qan.py archive jar output.json"""
import csv
import re
import subprocess
import sys
from decimal import Decimal
from pathlib import Path
from tempfile import TemporaryDirectory
import json

from business_gain import summarize
from collect import HERE, read, require, save, sha

QAN = HERE.parent / 'public-cases/qan-week-20130701'


def review(rows, folder, jar):
    cases = []
    for start in range(0, len(rows), 10):
        batch = rows[start:start+10]
        inputs = []
        for row in batch:
            key = row['template_id']
            inputs.append(dict(attribute='fingerprint', checksum=row['fingerprint_id'],
                               query_count=int(row['calls']), fingerprint=(folder/f'{key}.fp').read_text(),
                               example=dict(query=(folder/f'{key}.sql').read_text()),
                               metrics={'Query_time': {'sum': str(Decimal(row['total_ms'])/1000)}}))
        digest = folder/'offline.json'
        digest.write_text(json.dumps(dict(classes=inputs)))
        cmd = ['java','-jar',str(jar),'workload','--digest',str(digest),'--top','10','--format','json']
        items = json.loads(subprocess.check_output(cmd, stderr=subprocess.PIPE, timeout=60))['items']
        indexed = {i['checksum']:i for i in items}
        require(len(indexed) == len(items) == len(batch), 'batch')
        for row, entry in zip(batch, inputs, strict=True):
            item = indexed[row['fingerprint_id']]
            require(item['calls'] == int(row['calls']) and
                    Decimal(str(item['totalSeconds']))*1000 == Decimal(row['total_ms']), 'weight')
            require(item['verification']['reasonCode'] == 'OFFLINE_MODE', 'offline only')
            query = entry['example']['query']
            cases.append(dict(id=row['template_id'], calls=item['calls'], ms=row['total_ms'],
                              rules=[f['code'] for f in item['findings']],
                              yearScreen=bool(re.search(r'\bYEAR\s*\(',query,re.I)),
                              gap='NO_MATCHING_SNAPSHOT' if re.match(r'\s*SELECT\b',query,re.I)
                              else 'NOT_SELECT'))
    return dict(summary=summarize((c['id'],c['ms'],{}) for c in cases),
                calls=sum(c['calls'] for c in cases), cases=cases)


def main(archive, jar, output):
    require(sys.flags.optimize == 0, 'extractor requires assertions')
    with TemporaryDirectory() as tmp:
        folder = Path(tmp)/'private'
        subprocess.run([sys.executable,str(QAN/'extract.py'),str(archive),tmp,str(folder),'--explore'], check=True)
        for name in ('top-templates.csv','template-shapes.csv'):
            require(sha(Path(tmp)/name) == sha(QAN/name), 'frozen inputs')
        for key, ref in read(QAN/'provenance.json')['examples'].items():
            require(sha(folder/f'{key}.sql') == ref['sql_sha256'], 'sample drift')
        with (QAN/'top-templates.csv').open() as f:
            rows = sorted(csv.DictReader(f),key=lambda r:(-Decimal(r['total_ms']),r['template_id']))
        require([r['template_id'] for r in rows[:20]] == read(QAN/'t1.json')['selected_ids'], 'rank')
        rest = sorted((r for r in rows[20:] if int(r['calls'])>0),
                      key=lambda r:(-Decimal(r['total_ms'])/int(r['calls']),r['template_id']))
        save(output,dict(source=read(QAN/'provenance.json')['commit'], jar=sha(jar),
                         A=review(rows[:20],folder,jar), B=review(rest[:30],folder,jar)))


if __name__ == '__main__':
    main(*map(Path,sys.argv[1:]))
