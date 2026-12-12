"""Compare the pinned primary-key callback and resulting-definition LOB counter to current reports."""
import hashlib,json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('MetadataRulesReplay.java')
KEYS=REFERENCE.with_name('update-key.jsonl')
LOBS=REFERENCE.with_name('lob-counter.jsonl')


def fixtures():
    cases=[];keyddl='CREATE TABLE t(id INT PRIMARY KEY,v INT, UNIQUE KEY uk_v(v))'
    for ref in map(json.loads,KEYS.read_text().splitlines()):
        write='SET id=' in ref['sql']
        for fixed in (True,False):
            hit=ref['code']=='CLA.016' and (fixed or write)
            cases.append((dict(sql=ref['sql'],ddl=keyddl,fixed=fixed),ref['code'] if hit else 'OK','write' if write else 'read'))
    old='CREATE TABLE t(old_name INT,a LONGTEXT,b TINYBLOB)'
    with_id='CREATE TABLE t(id INT,old_a TEXT,old_b BLOB)'
    group='CREATE TABLE t(id INT,history TEXT)'
    ops=[(old,'MODIFY old_name INT'),(with_id,'ADD new_lob LONGTEXT AFTER id'),(with_id,'ADD new_lob TEXT FIRST'),
         (with_id,'ADD new_lob VARCHAR(40) AFTER old_a'),(old,'CHANGE old_name new_name MEDIUMTEXT'),(old,'CHANGE a renamed VARCHAR(20)'),
         (group,'ADD (title TEXT,payload BLOB,price DECIMAL(12,2)), ADD label VARCHAR(40)'),(group,'ADD (price DECIMAL(12,2),payload BLOB)')]
    for ref,(ddl,op) in zip(map(json.loads,LOBS.read_text().splitlines()),ops,strict=True):
        cases.append((dict(sql='ALTER TABLE t '+op,ddl=ddl,resultingDefinition=ref['resultingDefinition']),ref['code'],'lob'))
    for mode in ('shadow','denied'):
        for sql,ddl in [('UPDATE t SET id=2',keyddl),('ALTER TABLE t ADD v TEXT',with_id)]:
            cases.append((dict(sql=sql,ddl=ddl,mode=mode),'UNKNOWN',None))
    return cases


def replay(jar,java):
    cases=fixtures()
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE,REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        raw=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.MetadataRulesReplay'],
                                   input=json.dumps([s for s,_,_ in cases]).encode(),timeout=30)
    if b'PRIVATE_ERROR' in raw:raise ValueError('metadata failure leaked')
    for (spec,expected,kind),line in zip(cases,raw.splitlines(),strict=True):
        row=json.loads(line);hits=row['findings'];codes=[f['code'] for f in hits]
        if row['requests']!=1 or row['confirmed']!=(expected!='UNKNOWN') or codes!=([] if expected in ('OK','UNKNOWN') else [expected]):
            raise ValueError((spec,expected,row))
        if kind=='lob' and row['createCodes']!=codes:raise ValueError('CREATE and projected ALTER disagree')
        if not hits:continue
        h,=hits;loc,=h['locations'];span=loc['span'];token=spec['sql'][span['start']:span['end']]
        if loc['source']!='example.query':raise ValueError(loc)
        if kind=='lob':
            if (token,loc['value'],loc['unit'],h['threshold'],h['executedDdl'],h['basis'])!=('t',3,'columns',2,False,'PROJECTED_PERSISTENT_TABLE'):raise ValueError(h)
        else:
            want='PRIMARY_KEY_ASSIGNMENT' if kind=='write' else 'PRIMARY_KEY_READ_IN_SET'
            if token not in ('id','x.id') or h['reasonCode']!=want or h['executed'] is not False or h['basis']!='CURRENT_PERSISTENT_TABLE':raise ValueError(h)
    return dict(primaryKeyCases=16,lobDefinitionPairs=8,unconfirmedCases=4,liveMysql=False,
                upstreamReferences={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in (KEYS,LOBS)})
