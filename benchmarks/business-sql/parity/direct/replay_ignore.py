"""P15: compare packaged filtering and OK presentation against pinned single-query CLI controls."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

REFERENCE=Path(__file__).with_name('ignore-blacklist.json')
SQL='select id from t where id=7'
STAR='select * from t where id=7'


def freeze(binary):
    if hashlib.sha256(binary.read_bytes()).hexdigest()!='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c':
        raise ValueError('wrong SOAR executable')
    cases=[(SQL,p,None) for p in (None,'OK','*OK*','O','*')]+[
        (STAR,p,None) for p in ('COL.001','COL.*','*COL*','col.*','COL.00X')]+[
        (SQL,None,p) for p in ('select id from t where id=?','^SeLeCt','^','^$','[','^select id from t where id=7$','not_a_match')]
    rows=[]
    with tempfile.TemporaryDirectory() as d:
        for sql,ignore,black in cases:
            base=[str(binary.resolve()),'-online-dsn=','-test-dsn=','-query',sql]
            fingerprint=subprocess.check_output(base+['-report-type=fingerprint'],text=True,cwd=d,timeout=30).strip()
            opts=[]
            if ignore is not None:opts+=['-ignore-rules='+ignore]
            if black is not None:
                file=Path(d)/'blacklist';file.write_text(black+'\n');opts+=['-blacklist='+str(file)]
            out=json.loads(subprocess.check_output(base+['-report-type=json',*opts],cwd=d,text=True,timeout=30))
            codes=sorted(next(iter(out.values()))) if out else None
            rows.append(dict(sql=sql,fingerprint=fingerprint,ignore=ignore,blacklist=black,fixedCodes=codes))
    return rows


def replay(jar,java):
    cases=json.loads(REFERENCE.read_text())
    with tempfile.TemporaryDirectory() as d:
        digest,cfg=[Path(d)/n for n in ('digest.json','cfg.json')]
        for case in cases+[dict(sql=SQL,fingerprint='fixture',ignore=None,blacklist=None,sampleBlacklist='id=7$',fixedCodes=None)]:
            sql=case['sql']
            row=dict(attribute='fingerprint',checksum='1',fingerprint=case['fingerprint'],query_count=3,
                     metrics={'Query_time':{'sum':'7.5'}},example={'query':sql})
            digest.write_text(json.dumps({'classes':[row]}))
            config={k:[v] for k,v in [('ignore-rules',case['ignore']),('blacklist',case['blacklist']),
                                        ('blacklist-sql',case.get('sampleBlacklist'))] if v is not None}
            cfg.write_text(json.dumps(config))
            report=json.loads(subprocess.check_output([java,'-jar',str(jar),'workload','--digest',digest,'--soar-config',cfg,
                          '--format','json','--soar-rule-policy'],timeout=30))
            item,=report['items'];codes=case['fixedCodes'];stage=item['diagnosis']['reasonCode']
            if (item['rank'],item['calls'],float(item['totalSeconds']))!=(1,3,7.5):
                raise ValueError('blacklist or ignore changed rank or weight')
            if codes is None:
                why='BLACKLISTED_SAMPLE' if 'sampleBlacklist' in case else 'BLACKLISTED_FINGERPRINT'
                if stage!=why or item['findings'] or 'fixedNoFindingDisplay' in item or item.get('candidates'):
                    raise ValueError((case,item))
            else:
                got={f['code'] for f in item['findings']}
                if item.get('fixedNoFindingDisplay')=='OK':got.add('OK')
                if sorted(got)!=codes or (not codes and item.get('fixedNoFindingDisplay')!='OMITTED'):
                    raise ValueError((case,got,item))
    return dict(fixedCliControls=len(cases),sampleBlacklistExtensionControls=1)


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('binary',type=Path)
    print(json.dumps(freeze(p.parse_args().binary),indent=2))
