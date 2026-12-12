"""I17/I18: prove page and DDL-preview boundaries using the packaged SDK/workload formatter."""
import hashlib,json,os,shutil,subprocess,tempfile
from pathlib import Path
REFERENCE=Path(__file__).with_name('InventoryReplay.java')


def verify(doc):
    first,second=doc['first'],doc['second']
    if (first['nextAfter'],second['nextAfter'])!=('fk_child',None):raise ValueError('page boundary')
    for page,cursor,counts in ((first,None,(2,1,0,0,1)),(second,'fk_child',(2,1,0,1,0)),(doc['changed'],'fk_child',(2,1,0,1,0))):
        if (page['scope'],page['schema'],page['after'],page['pageSize'])!=('VISIBLE_BASE_TABLES_PAGE','fixture',cursor,2):
            raise ValueError('incorrect visibility or cursor scope')
        keys=('inspectedTableCount','completeTableCount','partialTableCount','unconfirmedTableCount','failedTableCount')
        if tuple(page[k] for k in keys)!=counts:raise ValueError('page status partition')
    rows=first['tables']+second['tables']
    if [(r['table'],r['reasonCode']) for r in rows]!=[('fixture.denied','INDEX_READ_FAILED'),('fixture.fk_child','COMPLETE'),
            ('fixture.shadow','PERSISTENT_TABLE_UNCONFIRMED'),('fixture.zz_overlap','COMPLETE')]:raise ValueError('page inventory')
    if rows[0]['upstreamCode']!='ERR.003' or not first['hasReadErrors'] or second['hasReadErrors']:raise ValueError('page error attribution')
    if 'dropPreview' in first or any(page['executedDdl'] is not False for page in (first,second)):raise ValueError('unrequested action')
    drop=second['dropPreview']
    if drop['executed'] is not False or drop['ddlPreview']!='ALTER TABLE `fixture`.`zz_overlap` DROP INDEX `idx_a`':raise ValueError('not just the reviewed preview')
    changed=doc['changed']
    if changed['reasonCode']!='PARTIAL' or not changed['hasReadErrors'] or changed['dropPreview']['reasonCode']!='COVER_NOT_RECONFIRMED' or 'ddlPreview' in changed['dropPreview']:
        raise ValueError('stale catalog proof')
    normal={(o['shorter'],o['other'],o['kind']) for o in rows[-1]['overlaps']}
    if normal!={('idx_a','idx_copy','EXACT'),('idx_a','idx_ab','LEFT_PREFIX'),('idx_copy','idx_ab','LEFT_PREFIX')}:raise ValueError(normal)
    constraints={(o['shorter'],o['other'],o['kind']) for o in rows[-1]['constraintOverlaps']}
    if constraints!={('PRIMARY','ca','LEFT_PREFIX'),('uq_b','ba','LEFT_PREFIX')}:raise ValueError(constraints)
    plans=second['proposedReplacements']
    if [p['oldIndex'] for p in plans]!=['idx_a','idx_copy']:raise ValueError('incorrect proposed coverage')
    archives={}
    for version in ('8.0.20','8.0.44'):
        src=REFERENCE.parents[1]/'dual-mysql'/f'{version}-index-review.json'
        raw=src.read_bytes();ref=json.loads(raw);archives[version]=hashlib.sha256(raw).hexdigest()
        if ref['mysql']!=version or drop['reasonCode']!=ref['existing'] or ref['executedDdl'] is not False:raise ValueError('wrong archived checkpoint')
        for p in plans:
            if 'ddlPreview' in p or p['executed'] is not False or (p['reasonCode'],p['addEvidencePath'],p['steps'])!=(ref['proposed'],ref['addEvidencePath'],ref['steps']):
                raise ValueError('future replacement confused with an installed index')
    return dict(archivedObservations=archives,pages=2,tables=4,liveMysql=False)


def replay(jar,java):
    with tempfile.TemporaryDirectory() as d:
        javac=Path(shutil.which(str(java)) or java).with_name('javac')
        subprocess.run([javac,'-cp',jar,'-d',d,REFERENCE,REFERENCE.with_name('SessionReplay.java')],check=True,timeout=30)
        out=subprocess.check_output([java,'-cp',os.pathsep.join((d,str(jar))),'advisor.cli.InventoryReplay'],timeout=30)
    return verify(json.loads(out))
