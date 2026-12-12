"""I10 and ARG.003: isolated dictionary transcripts, including the pinned index_test.go assertions."""
import json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('DomainReplay.java')


def cases():
    rows=[]
    def add(sql,sources,hit,route='comparison',fault='',keys=(),domains=None,token=None):
        rows.append((dict(sql=sql,sources=sources.split(),fault=fault,route=route),hit,list(keys),domains or {},token))
    # The first seven assertions are TestRuleImplicitConversion, fixed c12ae96.
    add('SELECT * FROM t1 WHERE title >= 60;','t1',True,domains={'columnType':'varchar'})
    add('SELECT * FROM t1, t2 WHERE t1.title = t2.title;','t1 t2',True,domains={'leftCharset':'utf8','rightCharset':'utf8mb4'})
    add('SELECT * FROM t1, t3 WHERE t1.title = t3.title;','t1 t3',True,domains={'leftCollation':'utf8_general_ci','rightCollation':'utf8_bin'})
    for val in ("60, '60'",'60'):
        add(f'SELECT * FROM t1 WHERE title in ({val});','t1',True,domains={'columnType':'varchar'})
    add("SELECT * FROM t4 WHERE col = '1'",'t4',True,domains={'columnType':'bit'})
    add('SELECT * FROM t4 WHERE col = 1','t4',False)
    for form,token in [('ON l.title=r.title',None),('USING (title)','title')]:
        add('SELECT * FROM t1 l JOIN t5 r '+form,'t1 t5',True,domains={'leftType':'varchar','rightType':'int'},token=token)
        add('SELECT * FROM t1 l JOIN t1 r '+form,'t1',False)
    for fault in ('shadow','denied'):
        for route in ('index','comparison'):
            add("SELECT * FROM t1 x WHERE x.title=60",'t1',False,route,fault)
    sql='SELECT * FROM a.t l JOIN b.t r ON l.title=r.title WHERE r.id=7'
    add(sql,'a.t b.t',True,'sdk-index',keys=['b.t:title,id'],domains={'leftType':'varchar','rightType':'int'})
    add(sql,'',False,'index','qualified-not-remapped')
    add(sql,'',False,'comparison','qualified-not-remapped')
    add('SELECT * FROM t1 x WHERE x.title=60','t1',True,'index',domains={'columnType':'varchar'})
    add("SELECT * FROM t1 x WHERE x.title='text'",'t1',False,'index',keys=['t1:title'])
    return rows


def replay(jar,java):
    specs=cases()
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE,REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        raw=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.DomainReplay'],input=json.dumps([s[0] for s in specs]).encode(),timeout=30)
    if b'PRIVATE_FAILURE' in raw:raise ValueError('driver error leaked')
    for (spec,hit,keys,domains,token),line in zip(specs,raw.splitlines(),strict=True):
        row=json.loads(line);hits=[h for h in row['findings'] if h['code']=='ARG.003']
        if len(hits)!=int(hit) or row['confirmed']!= (not spec['fault']) or keys!=row['candidates']:raise ValueError((spec['sql'],row))
        if hit:
            loc={v['metric']:v for v in hits[0]['locations']}
            if hits[0]['severity']!='L4' or loc['blockId'].get('value')!=0:raise ValueError(hits)
            for k,v in domains.items():
                entry=loc[k];span=entry['span'];text=spec['sql'][span['start']:span['end']]
                if entry.get('value')!=v or entry['source']!='example.query' or not text or token and text!=token:raise ValueError(entry)
                if not token and k.startswith(('left','right')) and 'JOIN' in spec['sql'] and text!=('l.title' if k.startswith('left') else 'r.title'):raise ValueError(text)
    return dict(transcripts=len(specs),fixedTestAssertions=7,upstreamTest='advisor/index_test.go:TestRuleImplicitConversion',
                upstreamTestSourceSha256='eed254382e976208ba143eb7c5460d197383cd1dee74b995655e93693ec52dfa',liveMysql=False)
