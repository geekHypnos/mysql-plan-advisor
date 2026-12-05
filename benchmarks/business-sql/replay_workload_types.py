"""Check current packaged workload, rather than inferring CLI support from the SDK."""
import argparse
import csv
import hashlib
import json
import subprocess
import tarfile
import tempfile
from pathlib import Path

from inventory_statement_types import COMMIT, HERE, TEST_TYPES, PROBES, extract, SHA256

def inputs(archive):
    with tarfile.open(archive) as tar:
        source=tar.extractfile(f'soar-{COMMIT}/advisor/heuristic_test.go').read()
    if hashlib.sha256(source).hexdigest()!=SHA256: raise ValueError('fixture hash')
    cases={c.line:c for c in extract(source.decode())[0]}
    audit={r['statement_type']:r for r in csv.DictReader((HERE/'soar-statement-audit.csv').open())}
    for kind,q in [(v,cases[n].sql) for n,v in TEST_TYPES.items()]+[(k,q) for k,q,_,_ in PROBES]:
        r=audit[kind]
        yield kind,q,r['expected_any'],r['baseline_status'],r['upstream_rule']
    for r in csv.DictReader((HERE/'soar-statement-grammar.csv').open()):
        target='|'.join(k for k in r['upstream_default_codes'].split('|') if k!='OK' and not k.startswith('ERR.'))
        yield r['production'],r['sample'],target,r['baseline_on_sample'],r['grammar_evidence']

def run_workload(cases, fingerprints, tmp, java, jar, *options):
    if len(cases)>100:
        return [item for i in range(0,len(cases),100) for item in
                run_workload(cases[i:i+100],fingerprints[i:i+100],tmp,java,jar,*options)]
    classes=[{'checksum':format(i+1,'032X'),'attribute':'fingerprint','fingerprint':fp,
        'query_count':1,'metrics':{'Query_time':{'sum':'1.000000'}},'example':{'query':q}}
        for i,((_,q,*_),fp) in enumerate(zip(cases,fingerprints,strict=True))]
    path=Path(tmp)/'digest.json'; path.write_text(json.dumps({'classes':classes}))
    proc=subprocess.run([java,'-jar',str(jar),'workload','--digest',str(path),'--format','json','--top','100',*options],
                        capture_output=True,text=True,check=True,timeout=120)
    items=json.loads(proc.stdout)['items']
    if [x['checksum'] for x in items]!=[c['checksum'] for c in classes]:
        raise ValueError('lost ranking identity')
    return items

# Deliberately different claims, not exact rule matches. A LIKE source may
# already have a primary key: only mark a conditional, located key review.
DERIVED={'CREATE TABLE LIKE':'CHECK_INHERITED_ROW_KEY','CREATE TABLE AS SELECT':'CHECK_CTAS_ROW_KEY'}

def replay(archive,java,jar,soar):
    cases=list(inputs(archive))
    with tempfile.TemporaryDirectory() as tmp:
        fps=[subprocess.run([soar,'-online-dsn=','-test-dsn=','-report-type=fingerprint','-query',q],
                cwd=tmp,check=True,capture_output=True,text=True,timeout=15).stdout.strip() for _,q,*_ in cases]
        if not all(fps): raise ValueError('missing normalized fingerprint')
        items=run_workload(cases,fps,tmp,java,jar)
        strict=run_workload(cases,fps,tmp,java,jar,'--max-fingerprint-bytes','1')
    for (kind,q,target,baseline,ref),item,low in zip(cases,items,strict,strict=True):
        located=[]
        for f in item['findings']:
            if any(loc['source']=='example.query' and loc['span'] and
                   0<=loc['span']['start']<loc['span']['end']<=len(q.encode('utf-16-le'))//2 for loc in f['locations']):
                located.append(f['code'])
        def length_hit(it):
            return any(f['code']=='CLA.012' and any(loc['source']=='fingerprint' and loc['metric']=='fingerprintBytes'
                       for loc in f['locations']) for f in it['findings'])
        if not target:
            status='POLICY_MATCH' if length_hit(low) and not length_hit(item) else 'MISSING'
        elif set(target.split('|')).intersection(located):
            status='WORKLOAD_MATCH'
        elif DERIVED.get(kind) in located:
            status='CONDITIONAL_KEY_REVIEW'
        else: status='SDK_ONLY' if baseline=='SDK_ONLY' else 'MISSING'
        yield kind,ref,target or 'CLA.012 (limit=1)',baseline,'|'.join(sorted(set(located))),item['diagnosis']['reasonCode'],status

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('archive',type=Path);p.add_argument('--java',default='java')
    p.add_argument('--jar',required=True,type=Path);p.add_argument('--output',required=True,type=Path)
    p.add_argument("--soar",required=True,type=lambda p:str(Path(p).resolve()))
    a=p.parse_args();rows=list(replay(a.archive,a.java,a.jar,a.soar))
    with a.output.open('w',newline='') as f:
        w=csv.writer(f,lineterminator='\n');w.writerow('type upstream expected baseline located_cli_codes diagnosis current'.split());w.writerows(rows)
