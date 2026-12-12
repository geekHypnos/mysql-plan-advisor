"""Single-rule entry, repeat and identity controls absent from the 90 upstream callback fixtures."""
import argparse,json,subprocess,tempfile
from pathlib import Path
from oracle_rewrites import BINARY,COMMIT,compare,sha
from replay_rewrites import Case
from replay_workload_rewrites import NAMES,run_cases
CONTROLS={
    'IN_NULL':["SELECT a FROM t WHERE a IN (1,NULL)","SELECT a FROM t WHERE a IN (1,2)"],
    'OR_TO_UNION':["SELECT a FROM t WHERE a=1 OR b=2","SELECT a FROM t WHERE a=1"],
    'JOIN_TO_SUB':["SELECT a.k FROM a JOIN b ON a.k=b.k","SELECT k FROM a"],
    'STANDARD':["SeLeCt  a   FrOm t WHERE k=2","select a from t where k = 2"],
    'DELIMITER':["SELECT a FROM t","SELECT a FROM t;"],
}
def main():
    p=argparse.ArgumentParser(description=__doc__)
    for arg in ('soar','jar','output'):p.add_argument(arg,type=Path)
    p.add_argument('--java',default='java');a=p.parse_args()
    if sha(a.soar)!=BINARY:raise ValueError("wrong SOAR")
    jar=sha(a.jar)
    def fixed(name,sql):
        with tempfile.TemporaryDirectory() as d:
            proc=subprocess.run([str(a.soar.resolve()),'-online-dsn=','-test-dsn=','-report-type=rewrite',
                                 '-rewrite-rules='+name,'-query',sql],cwd=d,check=True,capture_output=True,text=True,timeout=30)
        if not proc.stdout.strip():raise ValueError("unexpected missing output")
        return proc.stdout.strip()
    cases=[Case("IndependentControl",i,[s],[s],[k],{}) for k,ss in CONTROLS.items() for i,s in enumerate(ss)]
    def local(cases):
        rows={}
        def save(i,c,names,status,steps,sql):
            if len(sql)>1:raise ValueError("unexpected output arity")
            rows[i]=dict(status=status,steps=steps,candidate=sql[0] if sql else None)
        run_cases(cases,a.jar,a.java,save)
        return [rows[i] for i in range(len(cases))]
    first=local(cases)
    next_cases=[Case(c.function,c.line,[r['candidate'] or c.sql[0]],c.want,c.rules,{}) for c,r in zip(cases,first,strict=True)]
    second=local(next_cases)
    records=[]
    for c,r1,r2 in zip(cases,first,second,strict=True):
        rule=NAMES[c.rules[0]]; sql=c.sql[0]
        one=fixed(rule,sql);two=fixed(rule,one)
        if one!=two:raise ValueError("upstream not idempotent: "+rule)
        if rule in ('innull','or2union','join2sub'):
            if one!=sql or any(r['candidate'] or r['steps']!=[rule+':UPSTREAM_NO_OP'] for r in (r1,r2)):
                raise ValueError("incorrect no-op behavior: "+rule)
            result='UPSTREAM_IDENTITY_LOCAL_EXPLICIT_NO_OP'
        else:result=compare(one,r1['candidate']) if r1['candidate'] else 'NO_LOCAL_CANDIDATE'
        if r2['candidate'] is not None:
            raise ValueError("local second application should produce no new candidate: "+rule)
        if rule=='standard' and result not in ('EXACT','LEXICAL'):
            raise ValueError("formatter changed tokens or emitted no candidate")
        if rule=='delimiter':
            if not sql.endswith(';') and result!='EXACT':raise ValueError("missing delimiter candidate")
            if sql.endswith(';') and (one!=sql or r1['candidate'] is not None):raise ValueError("duplicated delimiter")
        records.append(dict(control=f'{rule}:{c.line+1}',input=sql,upstream=one,upstreamRepeat=two,
                            local=r1,localRepeat=r2,comparison=result))
    if sha(a.jar)!=jar:raise ValueError("JAR changed")
    a.output.write_text(json.dumps(dict(commit=COMMIT,jarSha256=jar,soarBinarySha256=BINARY,controls=records),indent=1)+'\n')
if __name__=='__main__':main()
