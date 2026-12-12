"""Regenerate only with the fixed callback probe built with explain_screen_overlay.go."""
import argparse
import json
import subprocess


def inputs():
    def pair(specs, selects, accesses, n, pct):
        traditional=[]; tables=[]
        for i,(sel,access,ref,rows,filtered) in enumerate(specs):
            name=f't{i}'
            traditional.append(dict(TableName=name,SelectType=sel,AccessType=access,Ref=ref,Rows=rows,Filtered=filtered))
            tables.append({'table':dict(table_name=name,access_type=access,ref=ref,rows_examined_per_scan=rows,filtered=f'{filtered:.3f}')})
        query=tables[0] if len(tables)==1 else dict(nested_loop=tables)
        settings=dict(Selects=selects,Accesses=accesses,MaxRows=n,MaxFiltered=pct)
        return [dict(**settings,Rows=traditional),dict(**settings,Plan=dict(query_block=query))]
    mixed=[('PRIMARY','ALL',[],9,100),('SUBQUERY','index',['const'],10,79),('SIMPLE','ref',[],11,80),
           ('SUBQUERY','ALL',['t1.id'],1,81)]
    single=[('SIMPLE','ALL',[],10,80)]
    cases=pair(mixed,['SUBQUERY'],['ALL','index'],10,80)+pair(single,['SIMPLE'],['ALL'],10,80)
    cases+=pair(single,[],[],0,.001)+pair(single,[''],[''],0,0)
    cases+=pair([('SIMPLE','ref',['const'],10,.002)],['simple'],['REF'],11,.002)
    # An empty enum cell never matches, even when configured alongside a nonempty warning.
    cases.append(dict(Selects=['','PRIMARY'],Accesses=['','ALL'],MaxRows=0,MaxFiltered=0,
                      Rows=[dict(TableName='t0',SelectType='',AccessType='',Ref=['const'],Rows=0,Filtered=0)]))
    return cases


def freeze(probe):
    cases=inputs()
    lines=subprocess.check_output([probe],input=json.dumps(cases),text=True,timeout=30).splitlines()
    return [dict(input=c,upstream=json.loads(line)) for c,line in zip(cases,(line for line in lines if line.startswith('{')),strict=True)]

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('probe')
    print(json.dumps(freeze(p.parse_args().probe),indent=1))
