"""Reconcile packaged compare/workload and frozen SOAR identities; never export SQL."""
import argparse
import csv
import hashlib
import json
import math
import os
import sys
from pathlib import Path
from uuid import UUID

from collect import HERE, ROOT, read, require, save, sha, source_hash, verify
from collect_index_v06 import VERSIONS

sys.path.insert(0, str(HERE.parent/'parity'))
import soar_v062

JAR = ROOT/'target/mysql-plan-advisor-0.1-SNAPSHOT.jar'
BASE = 'da908a8c3de2ca7e4914f1d70da70a39137a27376585f02b2852563ebee6cbc8'
CASES = HERE/'automatic-v062.tsv'
DDL = HERE/'automatic-v062.sql'
RULES = dict(or2in='OR_EQ_TO_IN', sub2join='POSITIVE_IN_SEMIJOIN', having='GROUP_KEY_IN_PUSH')
ANCHORS = {'go218','go222','go226','semi6','semi22','join1','join12'}


def digest(text):
    return hashlib.sha256(text.encode()).hexdigest()


def manifest(oracle):
    require(sha(CASES)=='4e6d308c183601275c07477eba5c62686e26da498ccfb8c7cea5afe268a143cb'
            and sha(DDL)=='76b38d59b4a6bcf3a49bb77f24b05aa06b0174f317fa2100b65a56e38ad43d63', 'fixture drift')
    rows=list(csv.DictReader(CASES.read_text().splitlines(),delimiter='\t'))
    focus={(Path(r['source']).name,int(r['line']),r['rule']):r for r in oracle['focus']}
    require(len(focus)==len(oracle['focus'])==58 and len({r['id'] for r in rows})==len(rows)==69,'identity')
    for r in rows:
        r['group']='synthetic' if r['source']=='synthetic' else 'upstream' if r['source']=='rewrite_test.go' else 'history'
        if r['group']!='synthetic':
            match=focus.pop((r['source'],int(r['line']),r['rule']))
            fingerprint=r['input_sha256']
            if r['group']=='history':
                sql=(HERE.parent/'parity/direct'/r['source']).read_text().splitlines()[int(r['line'])-1]
                require(digest(sql)==r['sha256'],'history SQL')
                fingerprint=soar_v062.digest([sql])
            require(match['inputSha256']==fingerprint,'input digest '+r['id'])
            r['preview']=match['preview']
    require(not focus,'missing replay')
    return rows


def metrics(item,r):
    opt=item['optimization']
    require(len(opt['candidates'])==1 and opt['resultRows']==int(r['rows']),'results')
    original=opt['baseline']
    trial=opt['candidates'][0]
    require(trial['edits'][0]['rule']==RULES[r['rule']] and trial['id']=='C1','rule')
    require((opt['comparison']=='TYPED_ORDERED_ROWS')==r['id'].startswith('go'),'order')
    require('_private' not in item and 'sql' not in item,'private data')
    notes=trial['planNotes']
    require(trial['soarRule']==r['rule'] and isinstance(notes,list) and
            set(notes)<={'FIRST_MATCH','MATERIALIZATION','SAME_ACCESS','UNPAIRED'},'plan note')
    plans=[]
    for side in (original,trial):
        plan=[]
        plans.append(plan)
        for v in side['rounds']:
            require(type(v['rowsExamined']) is int and type(v['serverMs']) in (float,int)
                    and math.isfinite(v['serverMs']),'bad metric')
        for node in side['accessPlan']:
            require(node['indexRole'] in ('SELECTED','NONE','UNKNOWN') and node['path'].startswith('root/'),'plan')
            access=node.get('access','UNKNOWN')
            require(access in ('ALL','index','ref','eq_ref','const','system','range','index_merge',
                                'ref_or_null','unique_subquery','index_subquery','UNKNOWN'),'access')
            plan.append(dict(access=access,index=node['indexRole'],materialized=node.get('materialized') is True))
    before_mat,after_mat=[any(n['materialized'] for n in plan) for plan in plans]
    require(('MATERIALIZATION' in notes)==(bool(plans[0]) and after_mat and not before_mat),'bad materialization')
    require(('UNPAIRED' in notes)==(trial['pairing']=='SIDE_BY_SIDE'),'bad pairing')
    require('UNPAIRED' not in notes or 'SAME_ACCESS' not in notes,'unproven path comparison')
    status=verify(opt,suppress_empty=True)
    wins=sum(a['serverMs']<b['serverMs'] for a,b in zip(trial['rounds'],original['rounds'],strict=True))
    require(opt['decision']['scores'][0]['wins']==wins,'paired wins')
    before,after=[s['serverMsMedian'] for s in (original,trial)]
    scans=[s['rowsExaminedMedian'] for s in (original,trial)]
    reason=('MORE_ROWS_EXAMINED' if scans[1]>scans[0] else 'TOO_FEW_PAIRED_WINS' if wins<6 else
            'BELOW_TIME_THRESHOLD' if before-after<1 or after>before*.9 else 'QUALIFIED')
    require(opt['decision']['scores'][0]['reasonCode']==reason,'score reason')
    return dict(reason=reason if opt['resultRows'] else 'EMPTY_RESULT',plans=plans,planNotes=notes,serverMs=[before,after],rowsExamined=scans,wins=wins,recommended=status=='RECOMMENDED',
                regression=after-before>=1 and after>=1.1*before,moreRows=scans[1]>scans[0])


def previous(item):
    opt=item.get('optimization',{})
    if not opt.get('order'):
        require(item.get('verification',{}).get('reasonCode') in
                ('SOURCE_OUTSIDE_COMPARE_SHAPE','UNSUPPORTED_ONLINE_SHAPE') and
                opt.get('decision',{}).get('status')=='NO_ELIGIBLE_CANDIDATE','missing old evidence')
        return False
    verify(opt,suppress_empty=True)
    return True


def version(folder,rows,jar):
    meta=read(folder/'meta.json')
    require(meta['version']==folder.name and meta['image']=='mysql:'+folder.name and meta['jar']==jar and
            meta['baseline']==BASE and meta['cases']==sha(CASES) and meta['schema']==sha(DDL) and
            meta['baseRows']==100000 and meta['seed']==1 and meta['scenarios']==30,'run mismatch')
    for key in ('shadowRejected','counterRevoked','excessiveGrantRejected','truncated','disconnected'):
        require(meta['controls'][key] is True,key)
    for name in ('revoked','truncated','disconnect','excess'):
        control=read(folder/(name+'.json'))
        decision=control['optimization']['decision']
        require(not decision.get('winner') and decision['status']!='RECOMMENDED','negative control')
        if name in ('revoked','truncated'):
            expected='COUNTERS_PERMISSION_DENIED' if name=='revoked' else 'UNATTRIBUTED_COUNTERS'
            require(control['optimization']['baseline']['rounds'][0]['reasonCode']==expected,name)
    observed=meta['results'].copy()
    out={}
    for shape in ('joinKeys','semiKeys','groupFilter'):
        group=[r for r in rows if r['shape']==shape and r['expected']!='UNTESTED']
        public=read(folder/(shape+'.json'))['items']
        private=read(folder/(shape+'-private.json'))['items']
        old=[read(folder/(shape+'-old-'+s+'.json'))['items'] for s in group[0]['legacy'].split(',')]
        require(all(len(batch)==len(group)<=10 for batch in old),'old batch')
        for i,(r,item,secret) in enumerate(zip(group,public,private,strict=True)):
            key=r['id']
            checksum=f'{160+i:02X}'
            require(all(b[i]['checksum']==checksum for b in [public,private,*old]),'ranking')
            baseline=[previous(b[i]) for b in old]
            entry=out[key]=dict(old=any(baseline),measured=False)
            if r['expected']!='MEASURED':
                require(item['verification']['reasonCode']==r['expected'] and not item['optimization'].get('order'),key)
                entry['reason']=r['expected']
                continue
            result=observed.pop(key)
            data=secret['_private']
            candidate,=data['candidateSql']
            require(result==dict(typed=True,rows=int(r['rows']),checksum=checksum,candidateSha256=digest(candidate),
                                 workloadRequests=18,compareRequests=18) and digest(data['sourceSql'])==r['sha256'],key)
            saved=read(folder/(key+'-private.json'))
            require(saved['sql']==data['sourceSql'] and saved['_private']['candidateSql']==[candidate],key)
            entry.update(measured=True,empty=not result['rows'],workload=metrics(item,r),
                         compare=metrics(read(folder/(key+'.json')),r))
    require(not observed and all(out[key]['measured'] for key in ANCHORS),'anchors')
    require(not any(v['old'] and not v['measured'] for v in out.values()),'lost measurement')
    summary={}
    for rule in RULES:
        cases=[r for r in rows if r['rule']==rule]
        new=[r for r in cases if (v:=out.get(r['id'])) and not v['old'] and v['measured']]
        require(any(int(r['scale'])>=100000 and int(r['rows']) for r in new),'scale')
        count=len({r['template'] for r in new})
        require(count>=3 and any(v['rows']!='0' for v in new),rule)
        require(any(r['expected']=='SOURCE_OUTSIDE_COMPARE_SHAPE' for r in cases),'negative fixture')
        summary[rule]=dict(newStructures=count)
        for group in ('upstream','history','synthetic'):
            ids=[r['id'] for r in cases if r['group']==group]
            tested=[out[k] for k in ids if k in out]
            done=[v for v in tested if v['measured']]
            nonempty=[v['workload'] for v in done if not v['empty']]
            summary[rule][group]=dict(total=len(ids),old=sum(v['old'] for v in tested),
                untested=len(ids)-len(tested),rejected=len(tested)-len(done),measured=len(done),
                added=sum(not v['old'] for v in done),nonempty=len(nonempty),
                recommended=sum(v['recommended'] for v in nonempty),regressed=sum(v['regression'] for v in nonempty))
    for r in rows:
        if r['id'] not in out:
            out[r['id']]=dict(reason=r['reason'],tested=False)
        else:
            out[r['id']]['tested']=True
    template=next(r for r in rows if r['id']=='semiAnd')
    distributions={}
    for scenario in ('duplicates','smallOuter','noInnerIndex'):
        saved=read(folder/(scenario+'-private.json'))
        require(digest(saved['sql'])==template['sha256'] and
                saved['_private']['candidateSql']==read(folder/'semiAnd-private.json')['_private']['candidateSql'],
                'distribution SQL drift')
        distributions[scenario]=metrics(read(folder/(scenario+'.json')),template)
    return UUID(meta['runId']),dict(summary=summary,observed=out,semiAndControls=distributions)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--soar-only',action='store_true')
    for key in ('soar','runs','output'):
        parser.add_argument('--'+key,type=Path,required=key=='output')
    a=parser.parse_args()
    if a.soar_only:
        oracle=soar_v062.collect(Path(os.environ['MPA_SOAR_ARCHIVE']),Path(os.environ['MPA_SOAR_ORACLE']),JAR)
        manifest(oracle)
        a.output.write_text(json.dumps(oracle,indent=2))
        return
    if not a.soar or not a.runs:
        parser.error('need --soar and --runs')
    oracle=read(a.soar)
    soar_v062.verify(oracle,JAR)
    rows=manifest(oracle)
    jar=sha(JAR)
    runs={v:version(a.runs/v,rows,jar) for v in VERSIONS}
    require(len({pair[0] for pair in runs.values()})==1,'mixed runs')
    save(a.output,dict(jarSha256=jar,javaSourceSha256=source_hash(JAR),baseline=BASE,fixture=sha(CASES),
                       soar=oracle['commit'],cases={r['id']:dict(rule=r['rule'],group=r['group'],
                           preview=r.get('preview','NOT_APPLICABLE'),template=r['template']) for r in rows},
                       versions={k:p[1] for k,p in runs.items()}))


if __name__=='__main__':
    main()
