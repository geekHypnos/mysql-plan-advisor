"""Compare the actual workload private output to every pinned Go rewrite assertion; no DB, only public fixture SQL."""
import argparse,csv,json,subprocess,sys,tempfile
from collections import defaultdict,Counter
from pathlib import Path
HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent))
from replay_rewrites import read_cases,digest,classify,same
NAMES=dict(STANDARD='standard',DELIMITER='delimiter',IN_NULL='innull',OR_TO_UNION='or2union',JOIN_TO_SUB='join2sub',DML_TO_SELECT='dml2select',STAR_TO_COLUMNS='star2columns',INSERT_COLUMNS='insertcolumns',HAVING='having',ORDER_BY_NULL_ACCEPT_UNORDERED='orderbynull',
           UNION_ALL_ACCEPT_DUPLICATES='unionall',OR_TO_IN='or2in',DML_ORDER_ACCEPT_ORDER_INDEPENDENT='dmlorderby',SUB_TO_JOIN='sub2join',DISTINCT_STAR='distinctstar',
           ALWAYS_TRUE='alwaystrue',COUNT_STAR='countstar',ENGINE_ACCEPT_INNODB='innodb',AUTO_INCREMENT_ACCEPT_RESET='autoincrement',
           INTEGER_WIDTH_ACCEPT_LEGACY='intwidth',TRUNCATE_ACCEPT_DDL='truncate',RM_PARENTHESIS='rmparenthesis',MERGE_BATCH='mergealter')
RISK={'orderbynull','unionall','dmlorderby','innodb','autoincrement','intwidth','truncate','mergealter'}
def run(archive,jar,java,observe=None):
    return run_cases(read_cases(archive)[0],jar,java,observe)

def run_cases(cases,jar,java,observe=None,*,extra_consent=frozenset()):
    batches=defaultdict(list)
    for i,c in enumerate(cases):
        names=[NAMES[r] for r in c.rules]
        if c.function=='TestRewrite': names.append('delimiter') # registered; groupbyconst was not
        batches[tuple(names)].append((i,c))
    seen={}
    for names,group in batches.items():
        ordered=names==('mergealter',)
        with tempfile.TemporaryDirectory() as work:
            d=Path(work); rows=[];opts=[]
            for i,c in group:
                if ordered:
                    (d/'ddl.json').write_text(json.dumps(c.sql));opts+=['--ordered-ddl',str(d/'ddl.json')]
                elif len(c.sql)!=1: raise ValueError('ambiguous sample')
                rows.append({'checksum':format(i+1,'X'),'attribute':'fingerprint','fingerprint':'fixture','query_count':1,
                             'metrics':{'Query_time':{'sum':'1'}},'example':{'query':c.sql[0]}})
            (d/'in.json').write_text(json.dumps({'classes':rows}))
            accept=sorted(set(names)&(RISK|extra_consent))
            if accept:opts+=['--accept-soar-semantics',','.join(accept)]
            proc=subprocess.run([java,'-jar',str(jar.resolve()),'workload','--digest',str(d/'in.json'),'--top','100','--soar-rewrite',','.join(names),'--format','json',
                                 '--include-sql','--private-report',str(d/'out.json'),*opts],text=True,capture_output=True,timeout=120)
            if proc.returncode:
                if not ordered or proc.returncode!=2:raise ValueError(f'{names} failed: {proc.returncode}')
                refusal=json.loads(proc.stderr)
                at=refusal.get('statementIndex')
                if (len(group)!=1 or refusal.get('reasonCode')!='ORDERED_STATEMENT_UNSUPPORTED'
                    or refusal.get('source')!='ordered-ddl' or refusal.get('executed') is not False
                    or type(at) is not int or not 0<=at<len(group[0][1].sql)
                    or proc.stdout.strip() or (d/'out.json').exists()):
                    raise ValueError('expected located atomic refusal without partial report')
            if not proc.returncode:
                public=json.loads(proc.stdout);private=json.loads((d/'out.json').read_text())
                if '_private' in proc.stdout:raise ValueError('public output contains private fields')
                items={it['checksum']:it for it in private['items']}
                if len(items)!=len(group):raise ValueError('lost fixture')
            for i,c in group:
                actual=[];steps=[]
                if proc.returncode:
                    status='ORDERED_INPUT_REFUSED';steps=[f'mergealter:ORDERED_STATEMENT_UNSUPPORTED@ordered-ddl[{at}]']
                else:
                    it=private['orderedDdl'] if ordered else items[format(i+1,'X')]
                    status=it['rewrite']['reasonCode'];steps=[f"{s['rule']}:{s['reasonCode']}" for s in it.get('rewriteSteps',[])]
                    candidate=it.get('_private',{}).get('candidateSql',[])
                    actual=[candidate] if isinstance(candidate,str) else candidate
                    if (status=='CANDIDATE_GENERATED')!=bool(actual):raise ValueError('candidate/output contract')
                if observe is not None: observe(i,c,names,status,steps,actual)
                result=classify(c.want,{'result':'CANDIDATE','sql':actual}) if actual else status
                seen[i]=[c.function,c.line,'+'.join(names),digest(c.sql),digest(c.want),digest(actual) if actual else '',
                         'PINNED_COLUMNS_NOT_LOADED' if c.schema else 'NO_SCHEMA',result,'|'.join(steps),
                         int(same(c.sql,c.want))]
    if len(seen)!=len(cases):raise ValueError('missing fixture')
    return [seen[i] for i in range(len(cases))]
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('archive',type=Path);p.add_argument('jar',type=Path);p.add_argument('--output',type=Path,required=True);p.add_argument('--java',default='java')
    a=p.parse_args();results=run(a.archive,a.jar,a.java)
    with a.output.open('w',newline='') as f:
        w=csv.writer(f,lineterminator='\n');w.writerow('function line rules input_sha256 expected_sha256 candidate_sha256 schema_basis result rule_steps upstream_input_lexically_unchanged'.split());w.writerows(results)
    print(len(results),Counter(r[7] for r in results))
