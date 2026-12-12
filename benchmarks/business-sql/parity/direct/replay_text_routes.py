"""Distinguish the pinned CLI registry from its direct client and collation callbacks."""
import argparse,hashlib,json,subprocess,tempfile
from pathlib import Path

REFERENCE=Path(__file__).with_name('registered-text-routes.json')
DELIM=REFERENCE.with_name('client-delimiter.jsonl')
COLLATE=REFERENCE.with_name('table-collate.jsonl')


def freeze(binary):
    if hashlib.sha256(binary.read_bytes()).hexdigest()!='a07b4750e2b5f9a650b8876f98eaa4787ebd4bfabdc60e520124ec157bc1469c':raise ValueError('wrong SOAR binary')
    cases=['USE db','USE db;','SHOW DATABASES','SHOW DATABASES;','SELECT 1',*[json.loads(l)['sql'] for l in COLLATE.read_text().splitlines()],
           'CREATE TABLE t(c int) DEFAULT CHARACTER SET latin1','ALTER TABLE t DEFAULT CHARACTER SET latin1']
    with tempfile.TemporaryDirectory() as d:
        rows=[]
        for sql in cases:
            raw=subprocess.check_output([str(binary.resolve()),'-online-dsn=','-test-dsn=','-report-type=json','-query='+sql],cwd=d,timeout=20)
            result=json.loads(raw)
            hits=sorted([code,r['Severity']] for group in result.values() for code,r in group.items() if code in ('LIT.004','TBL.005','TBL.008'))
            rows.append(dict(sql=sql,exit=0,registered=hits))
    return rows


def replay(jar,java):
    jar=Path(jar).resolve()
    def workload(cases,opts):
        entries=[dict(attribute='fingerprint',checksum=f'{i:02X}',fingerprint='fixture',query_count=1,
                      metrics={'Query_time':{'sum':'1'}},example={'query':c['sql']}) for i,c in enumerate(cases,1)]
        with tempfile.TemporaryDirectory() as d:
            dst=Path(d);(dst/'digest').write_text(json.dumps(dict(classes=entries)))
            (dst/'config').write_text(json.dumps({'allow-collates':[' Utf8Mb4_Bin ']}))
            raw=subprocess.check_output([java,'-jar',str(jar),'workload','--digest','digest','--top',str(len(entries)),'--format','json',*opts],cwd=d,timeout=40)
            report=json.loads(raw);items={i['checksum']:i for i in report['items']}
        if len(items)!=len(entries) or len(report['items'])!=len(entries):raise ValueError('partial batch')
        return [items[r['checksum']] for r in entries]
    registered=json.loads(REFERENCE.read_text())
    for case,item in zip(registered,workload(registered,['--soar-rule-policy']),strict=True):
        observed=sorted([h['code'],h['severity']] for h in item['findings'] if h['code'] in ('LIT.004','TBL.005','TBL.008'))
        if case['exit']!=0 or observed!=case['registered']:raise ValueError((case,observed))
        hidden={(h['finding']['code'],h['reason']) for h in item.get('suppressedFindings',[])}
        if case['sql'] in ('USE db','SHOW DATABASES') and ('LIT.004','UPSTREAM_DIRECT_ONLY') not in hidden:
            raise ValueError('registered absence is not documented')
        if case['sql']=='CREATE TABLE t(c int) DEFAULT COLLATE latin1_bin' and ('TBL.008','UPSTREAM_DIRECT_ONLY') not in hidden:
            raise ValueError('registered collation dispatch not explained')
    def direct(cases,opts,code):
        for case,item in zip(cases,workload(cases,opts),strict=True):
            hits=[h for h in item['findings'] if h['code']==code]
            if len(hits)!=int(case['code']==code) or item['verification']['reasonCode']!='OFFLINE_MODE' or item.get('candidates'):
                raise ValueError((case,hits,item['verification']))
            for hit in hits:
                loc,=hit['locations'];s=loc['span'];sql=case['sql'];token=sql[s['start']:s['end']]
                if loc['source']!='example.query' or not 0<=s['start']<s['end']<=len(sql):raise ValueError(loc)
                if code=='LIT.004' and token.upper() not in ('USE','SHOW DATABASES'):raise ValueError(token)
                if code=='TBL.008' and token.strip('"\'').lower()!='latin1_bin':raise ValueError(token)
    delim=[json.loads(l) for l in DELIM.read_text().splitlines()]
    for term in sorted({r['delimiter'] for r in delim}):
        direct([r for r in delim if r['delimiter']==term],['--client-delimiter',term],'LIT.004')
    coll=[json.loads(l) for l in COLLATE.read_text().splitlines()];direct(coll,['--soar-config','config'],'TBL.008')
    return dict(registeredCases=len(registered),directDelimiterCases=len(delim),directCollationCases=len(coll),
                callbackReferenceHashes={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in (DELIM,COLLATE)})


if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--freeze',type=Path,required=True)
    print(json.dumps(freeze(p.parse_args().freeze),indent=2))
