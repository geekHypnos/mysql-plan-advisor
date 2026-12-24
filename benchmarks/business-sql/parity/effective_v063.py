"""Join actual packaged controls to the pinned ledger. Do not export example SQL."""
from collections import Counter, defaultdict
from pathlib import Path
import json
import os
import check_diagnostic_pairs as pairs
import soar_v062 as pinned

EXCLUDED = {'JOI.003','JOI.004','innull','or2union','join2sub'}


def classify(ledger, controls, jar):
    if controls['jarSha256'] != jar or controls['soarSha256'] != pinned.REBUILT or controls['commit'] != pinned.COMMIT:
        raise ValueError('wrong build')
    observed = defaultdict(dict)
    for case in controls['cases']:
        key, polarity = case['rule'], case['positive']
        if polarity in observed[key] or type(polarity) is not bool:
            raise ValueError('duplicate polarity')
        observed[key][polarity] = case['problems']
    if set(observed) != set(pairs.PAIRS) or any(len(v)!=2 for v in observed.values()):
        raise ValueError('missing polarity')
    rows = {}
    inactive = set()
    for item in ledger:
        cat, key = item['category'], item['key']
        if item['entry'] != 'workload':
            inactive.add(key)
            continue
        if (cat,key) in rows:
            raise ValueError('duplicate id')
        row = rows[cat,key] = dict(category=cat,key=key,source='HISTORICAL',status='INSUFFICIENT',
            reference='ledger/release-rows.json',action='RETEST',mode='workload')
        if cat=='diagnostics' and key in observed:
            failures = [problem for problems in observed[key].values() for problem in problems]
            row.update(source='CURRENT_CLI',mode='isolated offline workload',reference='check_diagnostic_pairs.audit:'+key,
                       status='PARTIAL' if failures else 'VERIFIED', differences=failures,
                       action='REVIEW' if failures else 'REGRESSION')
    if inactive!=EXCLUDED or Counter(k[0] for k in rows)!=dict(diagnostics=123,rewrites=20,indexes=21,dispatch=19):
        raise ValueError('effective ledger drift')
    return list(rows.values())


def collect(binary, jar):
    build = pinned.sha(jar)
    ledger = pinned.summary(pinned.history(),build)['historicalLedger']
    audit = pairs.audit(binary, jar, 'java', isolated=True, rebuilt=True)
    rows = classify(ledger,audit,build)
    return dict(commit=pinned.COMMIT,jarSha256=build,soarSha256=pinned.REBUILT,
                excluded=sorted(EXCLUDED),counts=Counter(r['status'] for r in rows),rows=rows)


def direct_controls(report, jar, *, correlated=False):
    """Replay the existing SDK/dictionary controls. Transcript tests are not current servers."""
    import acceptance_balance as balance
    from audit_release_rows import special_pairs
    from direct import replay_candidates, replay_explain_failures, replay_observations
    from direct import replay_parser_dispatch, replay_scratch_errors, replay_step_order
    state=dict(jarSha256=report['jarSha256'],items=[dict(r,supplementedStatus=None) for r in report['rows']])
    for replay in (balance.ordered_target_evidence,balance.domain_evidence,balance.fixed_group_key_evidence,
                   balance.metadata_rule_evidence,balance.text_route_evidence,balance.noenv_evidence,
                   balance.inventory_evidence,balance.candidate_evidence,balance.coverage_evidence,
                   balance.width_evidence,balance.sampling_evidence,balance.index_names_evidence,
                   balance.index_format_evidence,balance.screen_evidence,balance.glossary_evidence,
                   balance.session_evidence,balance.ignore_evidence,balance.conflict_evidence,
                   balance.direct_group_evidence):
        state=replay(state,jar,'java')
    if len(special_pairs(state))!=7:
        raise ValueError('incomplete special controls')
    for module,keys in ((replay_explain_failures,['P11']),(replay_observations,['P13','P14']),
                        (replay_parser_dispatch,['P09']),(replay_scratch_errors,['P10']),
                        (replay_step_order,['P18'])):
        module.replay(jar,'java')
        for row in state['items']:
            if row['key'] in keys:
                row['supplementedStatus']=module.__name__
    for replay,keys in ((replay_candidates.replay_sources,['I06']),(replay_candidates.replay_suffixes,['I07','I08'])):
        if replay is replay_candidates.replay_sources:
            replay(jar,'java',correlated=correlated)
        else:
            replay(jar,'java')
        for row in state['items']:
            if row['key'] in keys:
                row['supplementedStatus']=replay.__name__
    if pinned.sha(jar)!=state['jarSha256']:
        raise ValueError('different direct control build')
    for row,control in zip(report['rows'],state['items'],strict=True):
        if (row['category'],row['key'])!=(control['category'],control['key']):
            raise ValueError('reordered direct control')
        if control['supplementedStatus']:
            row.update(mode='direct control only',source='CURRENT_UNIT',status='PARTIAL',
                       reference='effective_v063.direct_controls:'+control['supplementedStatus'],action='REVIEW_OTHER_MODES')
    report['counts']=Counter(r['status'] for r in report['rows'])
    return report


def remaining_controls(report,jar,binary):
    """CLI-only DDL previews and replayed checkpoints. Never treat them as DDL execution."""
    import verify_fixed_projection
    import verify_name_history
    from direct import replay_ddl_policy, replay_index_format
    if pinned.sha(jar)!=report['jarSha256'] or pinned.sha(binary)!=report['soarSha256']:
        raise ValueError('mixed supplemental evidence')
    replay_ddl_policy.replay(jar,'java')
    replay_index_format.replay(jar,'java',binary)
    verify_name_history.verify(jar,'java')
    for v in ('8.0.20','8.0.44'):
        verify_fixed_projection.verify(pinned.HERE/'dual-mysql'/(v+'-upstream-projected.json'),jar,'java')
    if pinned.sha(jar)!=report['jarSha256']:
        raise ValueError('changed build')
    for row in report['rows']:
        reference={'I16':'replay_index_format','I20':'verify_name_history','I21':'verify_fixed_projection',
                   'P17':'replay_ddl_policy'}.get(row['key'])
        if reference:
            row.update(source='CURRENT_UNIT' if row['key']=='I16' else 'CURRENT_CLI',
                       reference=reference,mode='offline controls',status='PARTIAL',action='REVIEW_OTHER_MODES')
    report['counts']=Counter(r['status'] for r in report['rows'])
    return report


def validate_controls(report,ledger):
    expected={(r['category'],r['key']) for r in ledger if r['entry']=='workload'}
    rows=report['rows']
    if (len(rows)!=183 or {(r['category'],r['key']) for r in rows}!=expected
            or report['counts']!=Counter(r['status'] for r in rows)
            or report['soarSha256']!=pinned.REBUILT or report['excluded']!=sorted(EXCLUDED)):
        raise ValueError('invalid controls ledger')
    for row in rows:
        key=row['key']
        if key in pairs.PAIRS:
            if (row['source']!='CURRENT_CLI' or row['mode']!='isolated offline workload'
                    or row['reference']!='check_diagnostic_pairs.audit:'+key or row['differences']
                    or row['status']!='VERIFIED'):
                raise ValueError('unresolved isolated diagnostic: '+key)
        elif row['category']=='rewrites':
            if row['source']!='HISTORICAL' or row['status']!='INSUFFICIENT':
                raise ValueError('premature rewrite verification')
        elif (row['source'] not in ('CURRENT_UNIT','CURRENT_CLI') or not row['reference']
              or row['status']!='PARTIAL'):
            raise ValueError('invalid transcript evidence: '+key)


def metadata_controls(folder,build):
    """Only credit actual metadata preview branches. No automatic execution inference."""
    keys={'countstar','sub2join','star2columns','insertcolumns'}
    result={k:{} for k in keys}
    for version in ('8.0.20','8.0.44'):
        path,=(folder/version).glob('run-*/evidence.json')
        doc=json.loads(path.read_text())
        rows=doc['metadataLifecycle']
        if (doc['jarSha256']!=build or doc['mysql']!=version or len(rows)!=len(keys)
                or {r['rule'] for r in rows}!=keys):
            raise ValueError('metadata controls identity')
        for r in rows:
            reason='RULE_PRECONDITION_NOT_MET'
            outside='ADMISSION:UNSUPPORTED_ONLINE_SHAPE'
            if (r['first']!='CANDIDATE_GENERATED' or r['disabledSteps']!=0 or
                    r['control']!=(outside if r['rule']=='insertcolumns' else reason) or
                    r['second']!=(reason if r['rule']=='countstar' else outside)):
                raise ValueError('metadata lifecycle drift')
            result[r['rule']][version]=r['line']
    return result


def attach_rewrites(report, oracle, measured, metadata):
    """A CLI lifecycle is not a database proof. Require both commands on every server."""
    validate_controls(report,oracle['historicalLedger'])
    if not (report['jarSha256']==oracle['jarSha256']==measured['jarSha256'] and
            report['commit']==oracle['commit']==measured['soar']==pinned.COMMIT and
            set(measured['versions'])=={'8.0.20','8.0.44','8.4.4'}):
        raise ValueError('cross-build or partial observations')
    for row in report['rows']:
        if row['category']!='rewrites':
            continue
        key=row['key']
        row['lifecycle']=oracle['lifecycle'][key]
        row.update(source='CURRENT_CLI',reference='check_rewrite_lifecycle.audit:'+key,mode='offline lifecycle')
        if key in metadata:
            row['metadata']=dict(source='CURRENT_MYSQL',reference='MetadataRewriteParityIT.metadataLifecycle',
                                 mode='preview only',lines=metadata[key])
        if row['lifecycle']=='NO_OUTPUT':
            row['limitation']='Fixed CLI emitted no DDL; only local detached preview checked'
        if row['lifecycle']!='NO_LOCAL_CANDIDATE' or key in metadata:
            row.update(status='PARTIAL',action='REVIEW_OTHER_MODES')
        if key not in ('or2in','sub2join','having'):
            continue
        fixed = {k for k,v in measured['cases'].items() if v['group']!='synthetic' and v['rule']==key}
        completed = []
        for name,version in measured['versions'].items():
            observations=version['observed']
            good={k for k in fixed if observations[k].get('measured') and all(
                observations[k].get(mode,{}).get('serverMs') and observations[k][mode].get('rowsExamined')
                for mode in ('compare','workload'))}
            completed.append(good)
        common=sorted(set.intersection(*completed))
        if not common:
            raise ValueError('no common trials')
        row.update(status='PARTIAL',action='REVIEW_OTHER_MODES',
                   automatic=dict(source='CURRENT_MYSQL',reference='automatic-v063-summary.json',
                                  modes=['compare','workload'],versions=sorted(measured['versions']),
                                  measured=common,fixed=len(fixed)))
    report['counts']=Counter(r['status'] for r in report['rows'])
    return report



# v0.6.4 offline audit. No external status file is accepted for promotion.
BASE64 = pinned.HERE.parent/'acceptance/2026-12-23-automatic-v063/automatic-v063-summary.json'
OFFLINE64 = {
    'P15': ('IGNORE_BLACKLIST_REPLAY','ignore-blacklist.json','29e9800d784dad67c6f36615b9c8c6039e8954eebde1b5cb43573c74690a60bf'),
    'P16': ('CONFLICT_SET_REPLAY','conflict-sets.json','a0341f5368b4d279ec432ce5d5af218c12b29c246bb9060cae0a20797027cd1c'),
    'P19': ('DIRECT_GROUP_CALLBACK_REPLAY','group-results.json','1eb1f5b9d17ace387b27bee7b58712f5c5312ec6165ab6025a18a7bde4eb28b9'),
}


def baseline64():
    if pinned.sha(BASE64)!='8e7f266c226e03dd04eb3214d7b7b58e25b8dcf8c94a6a3b2f2e433278727cc2':
        raise ValueError('v0.6.3 archive changed')
    doc=json.loads(BASE64.read_text())
    ledger=pinned.summary(pinned.history(),doc['jarSha256'])['historicalLedger']
    expected={(r['category'],r['key']) for r in ledger if r['entry']=='workload'}
    rows=doc['effective']['rows']
    baseline={(r['category'],r['key']):r for r in rows}
    partial=Counter(r['category'] for r in rows if r['status']=='PARTIAL')
    if (len(rows)!=183 or len(baseline)!=183 or set(baseline)!=expected or
            partial!=dict(diagnostics=7,indexes=21,dispatch=19,rewrites=20) or doc['soar']!=pinned.COMMIT):
        raise ValueError('effective identity drift')
    return baseline


def delta64(old, rows, passed=frozenset()):
    if len(rows)!=len(old) or {(r['category'],r['key']) for r in rows}!=set(old):
        raise ValueError('duplicate or missing identity')
    total=dict.fromkeys(('VERIFIED','PARTIAL','MISSING','INSUFFICIENT'),0)
    remaining=total.copy()
    for r in rows:
        identity=r['category'],r['key']
        previous=old[identity]['status']
        status=r['status']
        if previous=='VERIFIED' and (status!='VERIFIED' or r['source']!='CURRENT_CLI' or r.get('differences')!=[]):
            raise ValueError('regression: '+r['key'])
        if previous=='PARTIAL':
            if status=='VERIFIED' and (identity not in passed or r['source']!='CURRENT_CLI' or
                    r['category']!='dispatch' or r['key'] not in OFFLINE64 or
                    r['reference']!='direct/'+OFFLINE64[r['key']][1]):
                raise ValueError('missing packaged replay: '+r['key'])
            remaining[status]+=1
        total[status]+=1
    return dict(total=total,remaining=remaining)


def retain64(old,measured):
    """Check the original identities, not just a total across versions or commands."""
    import math
    if set(measured['versions'])!={'8.0.20','8.0.44','8.4.4'}:
        raise ValueError('incomplete server matrix')
    for row in old.values():
        for key in row.get('automatic',{}).get('measured',[]):
            case=measured['cases'].get(key,{})
            if case.get('rule')!=row['key'] or case.get('group')=='synthetic':
                raise ValueError('replaced control: '+key)
            for version in measured['versions'].values():
                obs=version['observed'].get(key,{})
                for mode in ('compare','workload'):
                    metrics=obs.get(mode,{})
                    if not obs.get('measured') or len(metrics.get('plans',[]))!=2:
                        raise ValueError('missing control: '+key+'/'+mode)
                    for field in ('serverMs','rowsExamined'):
                        values=metrics.get(field,[])
                        if len(values)!=2 or not all(type(v) in (int,float) and math.isfinite(v) and v>=0 for v in values):
                            raise ValueError('missing metric: '+key+'/'+mode+'/'+field)


def ddl_tokens64(sql):
    # Only the eight pinned CREATE TABLE cases: t1 is a table, not a function call.
    from replay_rewrites import signature
    tokens=signature(sql)
    if not tokens or any(t.startswith(("'",'"','`')) or t==';' for t in tokens):
        raise ValueError('unexpected DDL fixture')
    if tokens[:4]==('CREATE','TABLE','t1','<gap-before-call>'):
        return tokens[:3]+tokens[4:]
    return tokens


def ddl64(report,archive,jar):
    """Fixed Go test expectations, not live DDL or observed Go callback results."""
    import replay_workload_rewrites as rw
    if pinned.sha(archive)!=pinned.ARCHIVE or pinned.sha(jar)!=report['jarSha256']:
        raise ValueError('DDL fixture identity')
    expected={'innodb':[350,354],'autoincrement':[371,375],'intwidth':[392,396,400,404]}
    cases=[c for c in rw.read_cases(archive)[0] if len(c.rules)==1 and rw.NAMES[c.rules[0]] in expected]
    seen=defaultdict(list)
    def observe(i,c,names,status,steps,actual):
        key,=names
        want,=c.want
        output,=actual or c.sql
        if ddl_tokens64(output)!=ddl_tokens64(want) or bool(actual)!=(c.line not in (375,404)):
            raise ValueError('DDL preview differs at line '+str(c.line))
        seen[key].append(c.line)
    rw.run_cases(cases,jar,'java',observe)
    if seen!=expected or pinned.sha(jar)!=report['jarSha256']:
        raise ValueError('incomplete DDL controls')
    for row in report['rows']:
        if row['category']=='rewrites' and row['key'] in seen:
            if row.get('lifecycle')!='NO_OUTPUT':
                raise ValueError('recheck fixed CLI output')
            row.update(status='PARTIAL',fixedTestLines=seen[row['key']],
                       mode='offline preview vs ast/rewrite_test.go; fixed CLI silent')


def offline64(binary,jar,previous,archive,*,correlated=False):
    old=baseline64()
    build=pinned.sha(jar)
    if (pinned.sha(previous)!=json.loads(BASE64.read_text())['jarSha256'] or
            build==pinned.sha(previous) or pinned.sha(archive)!=pinned.ARCHIVE):
        raise ValueError('wrong baseline, archive or candidate')
    for _,name,digest in OFFLINE64.values():
        if pinned.sha(pinned.HERE/'direct'/name)!=digest:
            raise ValueError('changed reference: '+name)
    report=remaining_controls(direct_controls(collect(binary,jar),jar,correlated=correlated),jar,binary)
    life=pinned.check_rewrite_lifecycle.audit(binary,jar,'java',soar_build=pinned.REBUILD_NAME)
    if build!=report['jarSha256'] or build!=life['jarSha256'] or build!=pinned.sha(jar):
        raise ValueError('mixed replay builds')
    comparisons={c['rule']:c['comparison'] for c in life['cases']}
    passed=set()
    for r in report['rows']:
        key=r['key']
        if r['category']=='rewrites':
            result=comparisons[key]
            r.update(source='CURRENT_CLI',mode='offline lifecycle',reference='check_rewrite_lifecycle.audit:'+key,
                     lifecycle=result,action='REVIEW_OTHER_MODES',
                     status='INSUFFICIENT' if result=='NO_OUTPUT' else 'PARTIAL')
        if r['category']=='dispatch' and key in OFFLINE64:
            replay,name,_=OFFLINE64[key]
            if r['reference']!='effective_v063.direct_controls:'+replay or r['source']!='CURRENT_UNIT':
                raise ValueError('missing callback or workload evidence: '+key)
            passed.add(('dispatch',key))
            r.update(source='CURRENT_CLI',mode='offline workload + fixed controls',status='VERIFIED',
                     reference='direct/'+name,action='EVIDENCE_ONLY')
        r['previous']=old[r['category'],key]['status']
    if passed!={('dispatch',key) for key in OFFLINE64}:
        raise ValueError('incomplete dispatch replay')
    report['liveMysql']=False
    ddl64(report,archive,jar)
    report['counts']=delta64(old,report['rows'],passed)
    return report


if __name__=='__main__':
    import sys
    jar=Path(sys.argv[1]).resolve()
    if sys.argv[2:]==['--offline-v064']:
        report=offline64(Path(os.environ['MPA_SOAR_ORACLE']),jar,
                         Path(os.environ['MPA_V063_JAR']),Path(os.environ['MPA_SOAR_ARCHIVE']))
    elif len(sys.argv)==3:
        report=direct_controls(json.loads(Path(sys.argv[2]).read_text()),jar)
        remaining_controls(report,jar,Path(os.environ['MPA_SOAR_ORACLE']))
    else:
        report=collect(Path(os.environ['MPA_SOAR_ORACLE']),jar)
    print(json.dumps(report,indent=2))
