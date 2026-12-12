"""Check that CLI --soar-index-advice preserves SDK targets and points to the actual column in 85 pinned public inputs."""
import argparse,csv,hashlib,json,re,sys,tarfile,tempfile
from pathlib import Path
HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent))
from replay_noenv import COMMENTS,COMMIT,parse_table,SOURCE_SHA
from replay_workload_types import run_workload
def main():
    ap=argparse.ArgumentParser();ap.add_argument('archive',type=Path);ap.add_argument('jar',type=Path)
    ap.add_argument('--output',type=Path,required=True);ap.add_argument('--java',default='java');args=ap.parse_args()
    with tarfile.open(args.archive) as t:src=t.extractfile(f'soar-{COMMIT}/common/cases.go').read()
    if hashlib.sha256(src).hexdigest()!=SOURCE_SHA:raise ValueError('wrong fixture version')
    text=COMMENTS.sub(lambda m:m[1] if m[1] else re.sub(r'[^\n]',' ',m[0]),src.decode())
    fixtures=parse_table(text,re.search(r'TestSQLs\s*=\s*\[\]string\s*',text).end(),1)[0]
    with tempfile.TemporaryDirectory() as tmp:
        def replay(*extra):
            return run_workload(fixtures,['fixture']*len(fixtures),tmp,args.java,args.jar.resolve(),'--soar-index-advice',*extra)
        items=replay()
        config=Path(tmp)/'prefix.json';config.write_text(json.dumps({'index-prefix':'qa_'}))
        alternate=replay('--soar-config',str(config))
    want=list(csv.DictReader((HERE.parent/'soar-noenv-index-inputs.csv').open()))
    table=[['source_line','sdk_status','cli_reason','targets','locations','sdk_cli_match']]
    for (pos,sql),item,custom,w in zip(fixtures,items,alternate,want,strict=True):
        line=text.count('\n',0,pos)+1;assert line==int(w['source_line'])
        stage=item['indexAdvice'];targets=[];count=0
        custom_stage=custom['indexAdvice']
        assert custom_stage['reasonCode']==stage['reasonCode']
        for hint,other in zip(stage['suggestions'],custom_stage['suggestions'],strict=True):
            assert {k:v for k,v in hint.items() if k!='ddlPreview'}=={k:v for k,v in other.items() if k!='ddlPreview'}
            col,=hint['columns'];target='.'.join('`'+part+'`' for part in hint['table'].split('.'))
            for prefix,check in [('idx_',hint),('qa_',other)]:
                assert check['nameStatus']=='NAME_NOT_CATALOG_CHECKED'
                assert check['ddlPreview']==f'ALTER TABLE {target} ADD INDEX `{prefix}{col}` (`{col}`)',(line,check)
            assert hint['status']=='SCHEMA_UNVERIFIED' and hint['executed'] is False
            col,=hint['columns'];targets.append(hint['table']+'.'+col)
            for l in hint['locations']:
                span=l['span'];chunk=sql.encode('utf-16-le')[span['start']*2:span['end']*2].decode('utf-16-le')
                assert l['source']=='example.query' and chunk.split('.')[-1].strip('`').casefold()==col.casefold(),(line,chunk,col)
                count+=1
        code=stage['reasonCode'];match=(w['local_status']=={'UNVERIFIED_HINTS':'HINT','NO_INDEX_HINT':'NO_HINT','STATEMENT_TYPE_NOT_APPLICABLE':'NOT_APPLICABLE','UNSUPPORTED_INDEX_READ_SHAPE':'UNSUPPORTED'}[code]
                and '|'.join(targets)==w['single_column_targets'] and count==int(w['checked_spans']))
        table.append([line,w['local_status'],code,'|'.join(targets),count,match])
    with args.output.open('w',newline='') as f:csv.writer(f,lineterminator='\n').writerows(table)
    if not all(r[-1] for r in table[1:]):raise ValueError('SDK/workload drift; inspect report')
    print(len(items),'inputs: targets, locations and DDL names checked with default/custom prefix; not live equivalence')
if __name__=='__main__':main()
