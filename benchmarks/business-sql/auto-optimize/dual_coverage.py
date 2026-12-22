"""Replay the historical single-table subset on a disposable 8.0.44 fixture only."""
import csv
import json
import os
import secrets
import subprocess
import tempfile
import time
from collections import Counter
from pathlib import Path
from index_lab import verify_engine, HERE, ROOT
from collect_index_v06 import check, digest

JAR=ROOT/'target/mysql-plan-advisor-0.1-SNAPSHOT.jar'
VERSION='8.0.44'


def prepare():
    # Same historical rows and group2 values; K0 omits secondary indexes.
    sql="""CREATE DATABASE base0; CREATE DATABASE base1; USE base0;
    CREATE TABLE orders(id INT NOT NULL PRIMARY KEY,created_at DATETIME(6),state INT,label VARCHAR(16))
    ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;
    INSERT INTO orders VALUES(1,'2024-02-29',1,NULL),(2,'2024-02-29 23:59:59.999999',2,NULL),(3,'2024-03-01',1,'x'),(4,NULL,2,'x');
    SET SESSION cte_max_recursion_depth=12000;
    INSERT INTO orders WITH RECURSIVE seq(n) AS (SELECT 5 UNION ALL SELECT n+1 FROM seq WHERE n<12000)
        SELECT n,'2023-01-01',3,'y' FROM seq;
    """
    for line in (HERE/'group-page-v05.sql').read_text().splitlines():
        if line.startswith(('CREATE TABLE g_', 'INSERT INTO g_', 'CREATE TABLE digits', 'INSERT INTO digits','CREATE VIEW seq')):
            sql+=line+'\n'
    for table in ('orders','g_orders','g_empty','g_scale'):
        sql+=f'CREATE TABLE base1.{table} LIKE {table}; INSERT INTO base1.{table} SELECT * FROM {table};'
        col='created_at' if table=='orders' else 'tenant_id'
        sql+=f'CREATE INDEX delta ON base1.{table}({col}); ANALYZE TABLE base1.{table},{table};'
    return sql


def replay(port,password):
    summary={}
    for group in ('controls','extended','business-v04','group-page-v05'):
        path=HERE/(group+'.tsv')
        with path.open() as f:
            rows=list(csv.DictReader(f,delimiter='\t'))
        counts=Counter(dict(selected=0,authorized=0,admitted=0,completed=0,four=0,completeCounters=0))
        stops,skips=Counter(),Counter()
        seen=set()
        for item in rows:
            sql=item.get('sql',item.get('sourceSql'))
            # No pt checksum in these TSVs: collapse byte-identical SQL in file order.
            if sql in seen:
                continue
            seen.add(sql)
            counts['selected']+=1
            if '?' in sql:
                stops['NO_SAMPLE']+=1
                continue
            counts['authorized']+=1
            shape=item.get('shape','rows')
            if shape not in ('rows','group2') or group=='controls' and item['id']=='year':
                stops['UNSUPPORTED_SHAPE']+=1
                continue
            with tempfile.TemporaryDirectory() as tmp:
                file=Path(tmp)/'query.sql'
                file.write_text(sql)
                p=subprocess.run([Path(os.environ['JAVA_HOME'])/'bin/java','-jar',JAR,'compare','--auto-optimize',
                    '--isolated-readonly','--auto-shape',shape,'--format','json','--user','reader','--password-stdin',
                    '--url',f'jdbc:mysql://127.0.0.1:{port}/base0','--index-schema','base1','--expect-index','delta',
                    '--sql-file',file],input=password+'\n',text=True,capture_output=True,timeout=135)
            r=json.loads(p.stdout)['dualCompare']
            if p.returncode:
                reason,=r['reasonCodes']
                check(p.returncode==1 and reason in ('RESULT_BUDGET_EXCEEDED','SHAPE_PROOF_MISSING',
                    'SOURCE_OUTSIDE_COMPARE_SHAPE','BOUNDED_TABLE_NOT_CONFIRMED'),'unexpected fixture rejection: '+reason)
                stops[reason]+=1
                counts['admitted']+=int(reason=='RESULT_BUDGET_EXCEEDED')
                continue
            counts['admitted']+=1
            four='B' in r['rounds'][0]
            check(len(r['rounds'])==2 and r['resultEquality']=='MATCH' and
                  r['plannedExecutions']==r['actualExecutions']==(72 if four else 36),'case completion')
            counts['completed']+=1
            counts['four']+=int(four)
            if not four:
                skips[r['rewriteStatus']]+=1
            if 'INCOMPLETE_COUNTERS' in r['reasonCodes']:
                stops['INCOMPLETE_COUNTERS']+=1
            else:
                counts['completeCounters']+=1
        n=len(seen)
        check(n==sum(stops.values())+counts['completeCounters'],'coverage denominator')
        summary[group]=dict(tsvSha256=digest(path),inputRows=len(rows),n=n,counts=counts,blocked=stops,acOnly=skips,
            fractions={k:round(v/n,6) for k,v in counts.items()},weightedSeconds='UNKNOWN',
            completionPerAuthorized=round(counts['completed']/counts['authorized'],6))
    return summary


def main():
    verify_engine()
    from dual_workload import run,wait_for_forward
    root,reader=secrets.token_hex(16),secrets.token_hex(16)
    cid=run('docker','run','--detach','--pull=never','--tmpfs','/var/lib/mysql:rw,size=768m',
            '-p','127.0.0.1::3306','-e','MYSQL_ROOT_PASSWORD='+root,'mysql:'+VERSION)
    try:
        def mysql(sql):
            return run('docker','exec','-i','-e','MYSQL_PWD='+root,cid,'mysql','--protocol=TCP',
                       '-h127.0.0.1','-uroot','-BN',data=sql)
        for i in range(120):
            try:
                if mysql('SELECT VERSION()')==VERSION:
                    break
            except RuntimeError:
                pass
            time.sleep(1)
        else:
            raise RuntimeError('fixture unavailable')
        mysql(prepare()+f"""CREATE USER 'reader'@'%' IDENTIFIED BY '{reader}';
            GRANT SELECT ON base0.* TO 'reader'@'%';
            GRANT SELECT ON base1.* TO 'reader'@'%';
            GRANT SELECT ON performance_schema.threads TO 'reader'@'%';
            GRANT SELECT ON performance_schema.events_statements_history TO 'reader'@'%';
            UPDATE performance_schema.setup_consumers SET ENABLED='YES' WHERE NAME IN ('events_statements_current','events_statements_history');""")
        port=run('docker','port',cid,'3306/tcp').split(':')[-1]
        wait_for_forward(port,VERSION)
        print(json.dumps(dict(jarSha256=digest(JAR),version=VERSION,synthetic=replay(port,reader)),indent=2))
    finally:
        run('docker','rm','-fv',cid)


if __name__=='__main__':
    main()
