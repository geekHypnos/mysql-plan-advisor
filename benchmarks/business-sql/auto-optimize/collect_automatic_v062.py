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
BASE62 = '151b36b8ccfa187fcc3aeb353192275688211038c834b3b9637977beb890a2fe'
DELTA = HERE/'automatic-v063.tsv'
FIXTURE = HERE/'automatic-v063.sql'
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


def expand(rows):
    extra = list(csv.DictReader(DELTA.read_text().splitlines(),delimiter='\t'))
    delta = {r['id']:r for r in extra}
    require(len(extra)==len(delta)==12 and set(delta)==set(
        'go720 go734 go738 go742 go746 semi1 semi2 semi4 semi9 semi12 semi17 semi25'.split()),'delta identity')
    for r in rows:
        key=r['id']
        r['batch']=r['shape']
        r['legacy']=r['shape']
        if key in delta:
            v=delta.pop(key)
            shape=v['shape']
            require(shape==('orKeys' if r['rule']=='or2in' else 'semiKeys'),'wrong family')
            r.update(batch='extra-'+shape,shape=shape,template=v['structure'],expected='MEASURED',
                     rows=str(len(v['oracle'].split(';'))),legacy='default' if shape=='orKeys' else 'semi,semiKeys')
    require(not delta,'missing frozen original')


def metrics(item,r):
    opt=item['optimization']
    require(len(opt['candidates'])==1 and opt['resultRows']==int(r['rows']),'results')
    original=opt['baseline']
    trial=opt['candidates'][0]
    require(trial['edits'][0]['rule']==RULES[r['rule']] and trial['id']=='C1','rule')
    require((opt['comparison']=='TYPED_ORDERED_ROWS')==(r['rule']=='having' and r['id'].startswith('go')),'order')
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


def previous(item, row=None):
    opt=item.get('optimization',{})
    if row and not opt.get('order'):
        reason=item['verification']['reasonCode']
        require(reason in ('SOURCE_OUTSIDE_COMPARE_SHAPE','UNSUPPORTED_ONLINE_SHAPE','COMPARISON_DOMAIN_UNPROVEN'),
                'indeterminate baseline')
        return False
    if not opt.get('order'):
        require(item.get('verification',{}).get('reasonCode') in
                ('SOURCE_OUTSIDE_COMPARE_SHAPE','UNSUPPORTED_ONLINE_SHAPE') and
                opt.get('decision',{}).get('status')=='NO_ELIGIBLE_CANDIDATE','missing old evidence')
        return False
    verify(opt,suppress_empty=True)
    if row:
        require(opt['resultRows']==int(row['rows']) and any(
            c.get('equalResults') is True and len(c.get('rounds',[]))==8 and
            [e['rule'] for e in c['edits']]==[RULES[row['rule']]] for c in opt['candidates']),'wrong baseline candidate')
    return True


def new_templates(cases,out):
    before={r['template'] for r in cases if out.get(r['id'],{}).get('old')}
    after={r['template'] for r in cases if out.get(r['id'],{}).get('measured')}
    return after-before


def version(folder,rows,jar,v063=False,v065=False):
    meta=read(folder/'meta.json')
    if v063:
        require(meta['focused'] is False and meta['delta']==sha(DELTA) and meta['fixture']==sha(FIXTURE),'wrong fixture')
    require(meta['version']==folder.name and meta['image']=='mysql:'+folder.name and meta['jar']==jar and
            meta['baseline']==(BASE62 if v063 else BASE) and meta['cases']==sha(CASES) and meta['schema']==sha(DDL) and
            meta['baseRows']==100000 and meta['seed']==1 and meta['scenarios']==(41 if v063 else 30),'run mismatch')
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
    batches=('joinKeys','semiKeys','groupFilter')
    if v063:
        batches+=('extra-orKeys','extra-semiKeys')
    for shape in batches:
        group=[r for r in rows if r.get('batch',r['shape'])==shape and r['expected']!='UNTESTED']
        public=read(folder/(shape+'.json'))['items']
        private=read(folder/(shape+'-private.json'))['items']
        require(group and len({r['legacy'] for r in group})==1,'mixed baseline routes')
        old=[read(folder/(shape+'-old-'+s+'.json'))['items'] for s in group[0]['legacy'].split(',')]
        require(all(len(batch)==len(group)<=10 for batch in old),'old batch')
        for i,(r,item,secret) in enumerate(zip(group,public,private,strict=True)):
            key=r['id']
            checksum=f'{160+i:02X}'
            require(all(b[i]['checksum']==checksum for b in [public,private,*old]),'ranking')
            baseline=[previous(b[i],r if v063 else None) for b in old]
            entry=out[key]=dict(old=any(baseline),measured=False)
            if v063:
                entry['baselineRoutes']={route:('MEASURED' if ok else batch[i]['verification']['reasonCode'])
                    for route,batch,ok in zip(r['legacy'].split(','),old,baseline,strict=True)}
            if v065:
                entry['diagnosed']=item['diagnosis']['status']=='COMPLETED'
                entry['generated']=bool(secret.get('_private',{}).get('candidateSql'))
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
        count=len({r['template'] for r in new})
        if v063:
            count=len(new_templates(cases,out))
            require(all(out[r['id']]['measured'] for r in cases if r['expected']=='MEASURED'),'missing regression')
        else:
            require(any(int(r['scale'])>=100000 and int(r['rows']) for r in new),'scale')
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
    report=dict(summary=summary,observed=out,semiAndControls=distributions)
    if v063:
        controls=report['scaleControls']={}
        for key in ('go738','semi9'):
            template=next(r for r in rows if r['id']==key)
            for variant in ('scan','indexed'):
                name=key+'-'+variant
                saved=read(folder/(name+'-private.json'))
                require(digest(saved['sql'])==template['sha256'] and
                        saved['_private']['candidateSql']==read(folder/(key+'-private.json'))['_private']['candidateSql'],
                        'scale SQL drift')
                controls[name]=metrics(read(folder/(name+'.json')),template)
        measured={r['id'] for r in rows if r['group']!='synthetic' and out[r['id']].get('measured')}
        require(len(measured)==20,'incomplete frozen positive set')
        fixed={r['id'] for r in rows if r['group']!='synthetic'}
        limited={r['id'] for r in rows if r['group']!='synthetic' and r['expected']=='SOURCE_OUTSIDE_COMPARE_SHAPE'}
        limited.update(('go508','go513','go518','go725','go730'))
        safe={r['id'] for r in rows if r['group']!='synthetic' and r['expected']=='MEASURED'}
        require(len(fixed)==58 and len(limited)==15 and not safe & limited and safe==measured,'safety set drift')
        report['frozen']=dict(fixed=len(fixed),safe=len(safe),measured=len(measured),
            limited=sorted(limited),unproven=sorted(fixed-safe-limited),
            alreadyMeasured=sorted(k for k in measured if out[k]['old']),
            newlyMeasured=sorted(k for k in measured if not out[k]['old']))
    if v065:
        report['countRange']=meta['countRange']
        for phase in ('old','new'):
            sample,=read(folder/(phase+'-cnt-private.json'))['items']
            require('measurement' not in sample and sample['rewriteSteps'][0]['reasonCode']==meta['countRange'][phase],phase)
            candidates=sample['_private'].get('rewriteVersions',[])
            require([digest(v) for v in candidates]==([meta['countRange']['candidateHash']] if phase=='new' else []),phase)
        tested=[out[k] for k in fixed if out[k].get('tested')]
        report['business']={'fixed':len(fixed),'workloadTested':len(tested),
            'workloadDiagnosed':sum(t['diagnosed'] for t in tested),
            'workloadGenerated':sum(t['generated'] for t in tested)}
        for mode in ('compare','workload'):
            pairs=[out[k][mode] for k in measured]
            wrong=sum(t['recommended'] and (t['reason']!='QUALIFIED' or t['moreRows']) for t in pairs)
            require(not wrong,'unsafe recommendation')
            report['business'][mode]=dict(equal=len(pairs),fewerRows=sum(
                t['rowsExamined'][1]<t['rowsExamined'][0] for t in pairs),
                lowerMedian=sum(t['serverMs'][1]<t['serverMs'][0] for t in pairs),
                recommended=sum(t['recommended'] for t in pairs),wrongRecommendations=wrong)
    return UUID(meta['runId']),report


def main():
    parser=argparse.ArgumentParser()
    version_flags=parser.add_mutually_exclusive_group()
    version_flags.add_argument('--v063',action='store_true')
    version_flags.add_argument('--v064',action='store_true',help='check v0.6.3 measured IDs on the same IT fixtures')
    version_flags.add_argument('--v065',action='store_true',help='separate scoped proofs from pinned compatibility')
    version_flags.add_argument('--v066',action='store_true',help='verify physical keys, catalog lifecycle and safe membership previews')
    parser.add_argument('--effective',type=Path,help='isolated CLI pair evidence for this JAR')
    parser.add_argument('--soar-only',action='store_true')
    for key in ('soar','runs','output'):
        parser.add_argument('--'+key,type=Path,required=key=='output')
    a=parser.parse_args()
    if a.v066: a.v065=True
    if a.v065: a.v064=True
    if a.v064: a.v063=True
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
    if a.v063:
        expand(rows)
    runs={v:version(a.runs/v,rows,jar,a.v063,a.v065) for v in VERSIONS}
    require(len({pair[0] for pair in runs.values()})==1,'mixed runs')
    result=dict(jarSha256=jar,javaSourceSha256=source_hash(JAR),baseline=BASE62 if a.v063 else BASE,fixture=sha(CASES),
                       soar=oracle['commit'],cases={r['id']:dict(rule=r['rule'],group=r['group'],
                           preview=r.get('preview','NOT_APPLICABLE'),template=r['template']) for r in rows},
                       versions={k:p[1] for k,p in runs.items()})
    if a.v063:
        import effective_v063
        require(a.v064 or a.effective is not None,'missing diagnostic evidence')
        result.update(runId=str(next(iter(runs.values()))[0]),deltaSha256=sha(DELTA),fixtureSha256=sha(FIXTURE))
        metadata=effective_v063.metadata_controls(a.runs.parent/'metadata-rewrite',jar)
        if a.v064:
            old=effective_v063.baseline64()
            effective_v063.retain64(old,result)
            report=effective_v063.offline64(Path(os.environ['MPA_SOAR_ORACLE']),JAR,
                Path(os.environ['MPA_V063_JAR']),Path(os.environ['MPA_SOAR_ARCHIVE']),correlated=a.v066)
            require(report['jarSha256']==jar,'mixed offline and online builds')
            for row in report['rows']:
                key=row['key']
                if key in metadata:
                    row['metadata']=dict(source='CURRENT_MYSQL',mode='preview only',lines=metadata[key])
                prior=old[row['category'],key].get('automatic')
                if prior:
                    row['automatic']=dict(source='CURRENT_MYSQL',reference='versions.*.observed',
                        measured=prior['measured'],modes=['compare','workload'],versions=sorted(runs))
            import verify_v064
            verify_v064.reconcile(a.runs.parent,report,correlated=a.v066)
            report['liveMysql']=True
            result['effective']=report
            if a.v065:
                verify_v064.assess65(a.runs.parent,result)
                if a.v066: verify_v064.assess66(a.runs.parent,result)
        else:
            result['effective']=effective_v063.attach_rewrites(read(a.effective),oracle,result,metadata)
    save(a.output,result)


if __name__=='__main__':
    main()
