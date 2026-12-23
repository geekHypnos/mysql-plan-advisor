"""P18: validate packaged registration order, private version pointers and a fixed point."""
import csv,json,tempfile,subprocess
from pathlib import Path
REFERENCE=Path(__file__).resolve().parents[1]/'rewrites.csv'

def replay(jar,java):
    with REFERENCE.open() as f:order=[r[0] for r in list(csv.reader(f))[1:] if r[0]!='mergealter']
    if len(set(order))!=22:raise ValueError('unexpected registration inventory')
    sql="select   'private🐱'    from t"
    with tempfile.TemporaryDirectory() as d:
        def run(q,i,rules=order,*opts):
            path=Path(d)/'digest.json';private=Path(d)/f'private{i}.json'
            path.write_text(json.dumps({'classes':[{'checksum':'AB','attribute':'fingerprint','fingerprint':'select ?','query_count':1,
                'metrics':{'Query_time':{'sum':'1'}},'example':{'query':q}}]}))
            out=subprocess.check_output([java,'-jar',str(Path(jar).resolve()),'workload','--digest',path,'--format','json',
                '--soar-rewrite',','.join(reversed(rules)),*opts,'--include-sql','--private-report',private],text=True,timeout=30)
            if 'private🐱' in out:raise ValueError('unmasked intermediate')
            return json.loads(out)['items'][0],json.loads(private.read_text())['items'][0]
        public,private=run(sql,0);versions=private['_private']['rewriteVersions'];v=0
        for rule,step in zip(order,public['rewriteSteps'],strict=True):
            if step['rule']!=rule or step['inputVersion']!=v or step['inputSource']!=('example.query' if not v else f'/rewriteVersions/{v-1}'):
                raise ValueError(step)
            if step['reasonCode']=='CANDIDATE_GENERATED':
                source=(sql if not v else versions[v-1]).encode('utf-16-le')
                if not step['locations'] or any(not 0<=l['start']<l['end']<=len(source)//2 for l in step['locations']):raise ValueError(step)
                v+=1
                if step['outputVersion']!=v:raise ValueError(step)
            elif 'outputVersion' in step:raise ValueError(step)
        if v!=len(versions) or versions!=["SELECT 'private🐱' FROM t","SELECT 'private🐱' FROM t;"]:raise ValueError(versions)
        again,_=run(versions[-1],1)
        if again.get('candidates') or [s['rule'] for s in again['rewriteSteps']]!=order or any('outputVersion' in s for s in again['rewriteSteps']):raise ValueError('sequence not idempotent')
        # A following surface edit cannot bypass refusal or launder a semantic change.
        q="SELECT id FROM t UNION SELECT id FROM u"
        for accepted in (False,True):
            flags=('--accept-soar-semantics','unionall') if accepted else ()
            item,full=run(q,2+int(accepted),('unionall','delimiter'),*flags)
            first,last=item['rewriteSteps']
            candidate,=item['candidates']
            expected=q.replace(' UNION ',' UNION ALL ') if accepted else q
            if (first['rule']!='unionall' or first['reasonCode']!=('CANDIDATE_GENERATED' if accepted else 'SEMANTIC_CONSENT_REQUIRED')
                or last['rule']!='delimiter' or last['inputVersion']!=int(accepted)
                or full['_private']['rewriteVersions']!=([expected] if accepted else [])+[expected+';']
                or candidate['kind']!=('SEMANTICS_CHANGE_PREVIEW' if accepted else 'FORMAT_ONLY')
                or candidate['executableDisplay'] is not False or item['verification']['reasonCode']!='OFFLINE_MODE'):
                raise ValueError('risk boundary across ordered steps')
    return dict(registrations=len(order),generatedVersions=v,liveMysql=False)
