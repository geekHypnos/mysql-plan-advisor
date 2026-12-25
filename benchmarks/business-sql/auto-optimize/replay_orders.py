"""Fixed Olist 2017 count, NOT production telemetry. See the v0.7.0 evidence README."""
import csv
import hashlib
import json
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import time

from collect import ROOT, require, save, sha, verify
from index_lab import verify_engine

JAR = ROOT/'target/mysql-plan-advisor-0.1-SNAPSHOT.jar'
DATA = '8df58ef3d2d7e9944010f7beecd9b75367f5588ec6e3c91cec19ae3345ef9ecf'
SQL = 'select count(order_id) from orders where year(order_purchase_timestamp) = 2017'
EXPECTED = SQL.split('year(')[0] + "(order_purchase_timestamp >= '2017-01-01' AND order_purchase_timestamp < '2018-01-01')"


def compare(schema, port, reader):
    with tempfile.TemporaryDirectory() as td:
        folder = Path(td)
        url = 'jdbc:mysql://127.0.0.1:'+port+'/'+schema
        (folder/'input.sql').write_text(SQL+';\n')
        profile = dict(url=url, user='reader', sourceSchema=schema,
                       samples={'BB':dict(schema=schema, sha256=hashlib.sha256(SQL.encode()).hexdigest())})
        # Placeholder weights are required by the transport; never aggregate these.
        item = dict(attribute='fingerprint', checksum='BB', fingerprint=SQL.replace('2017','?'),
                    example=dict(query=SQL), query_count=1, metrics={'Query_time':{'sum':'0'}})
        (folder/'profile').write_text(json.dumps(profile))
        (folder/'digest').write_text(json.dumps(dict(classes=[item])))
        result = {}
        for name, args in (
            ('compare',['--url',url,'--user','reader','--sql-file',folder/'input.sql','--save-json',folder/'compare']),
            ('workload',['--mode','compare','--target-profile',folder/'profile','--digest',folder/'digest',
                         '--include-sql','--private-report',folder/'workload'])):
            proc = subprocess.run(['java','-jar',JAR,name,*args,'--format','json','--auto-optimize',
                                   '--auto-shape','yearCount','--isolated-readonly','--password-stdin'],
                                  input=reader+'\n',capture_output=True,text=True,timeout=160)
            require(all(s not in proc.stdout+proc.stderr for s in
                        (reader,'order_purchase_timestamp','order_id','2017-01-01')), 'public leak')
            public = json.loads(proc.stdout)
            entry = public if name=='compare' else public['items'][0]
            opt = entry['optimization']
            code = entry['verification']['reasonCode']
            result[name] = dict(exit=proc.returncode, code=code)
            print(schema,name,code,opt['decision']['status'],flush=True)
            if schema=='raw':
                require(code=='SHAPE_PROOF_MISSING' and not opt['candidates'], 'TEXT must be refused')
                continue
            require(proc.returncode==0 and code=='MEASURED' and opt['resultRows']==1, 'incomplete measurement')
            private = json.loads((folder/name).read_text())
            raw = private if name=='compare' else private['items'][0]
            require(raw['_private']['candidateSql'][0].strip().removesuffix(';')==EXPECTED,'unexpected rewrite')
            verify(opt, suppress_empty=True)
            result[name]['optimization'] = opt
        return result


def trial(version, csv_path):
    require(version in ('8.0.20','8.0.44','8.4.4'), 'unsupported version')
    require(sha(csv_path)==DATA,'not the pinned order data')
    with csv_path.open() as fp:
        reader = csv.reader(fp)
        fields = next(reader)
        rows = list(reader)
    require(len(rows)==99441 and sum(r[3].startswith('2017-') for r in rows)==45101,'source counts')
    verify_engine()
    from dual_workload import run, wait_for_forward
    root, pwd = secrets.token_hex(18), secrets.token_hex(18)
    image = 'mysql:'+version
    platform = run('docker','image','inspect','--format','{{.Os}}/{{.Architecture}}',image)
    cid = run('docker','run','--detach','--pull=never','--platform',platform,'--tmpfs',
              '/var/lib/mysql:rw,size=1200m','-p','127.0.0.1::3306','-e','MYSQL_ROOT_PASSWORD='+root,image)
    try:
        def mysql(q, schema=None):
            return run('docker','exec','-i','-e','MYSQL_PWD='+(pwd if schema else root),cid,'mysql',
                       '--protocol=TCP','-h127.0.0.1','-BN','-u'+('reader' if schema else 'root'),
                       *([schema] if schema else []),data=q,timeout=160)
        for _ in range(120):
            try:
                if mysql('SELECT VERSION();')==version:
                    break
            except RuntimeError:
                pass
            time.sleep(1)
        else:
            raise RuntimeError('mysql not ready')
        port = run('docker','port',cid,'3306/tcp').split(':')[-1]
        wait_for_forward(port,version)
        mysql("CREATE USER 'reader'@'%' IDENTIFIED BY '"+pwd+"';"
              "GRANT SELECT ON performance_schema.threads TO 'reader'@'%';"
              "GRANT SELECT ON performance_schema.events_statements_history TO 'reader'@'%';"
              "UPDATE performance_schema.setup_consumers SET ENABLED='YES' WHERE NAME IN "
              "('events_statements_current','events_statements_history');")
        result = dict(version=version, jar=sha(JAR), data=DATA)
        for schema in ('raw','plain','indexed'):
            types = ['TEXT']*8 if schema=='raw' else ['CHAR(32) PRIMARY KEY','CHAR(32)','VARCHAR(20)']+['DATETIME']*5
            ddl = ', '.join(k+' '+t for k,t in zip(fields,types,strict=True))
            if schema=='indexed':
                ddl += ', KEY ix_time (order_purchase_timestamp)'
            setup = ["CREATE DATABASE "+schema+"; GRANT SELECT ON "+schema+".* TO 'reader'@'%';",
                     "USE "+schema+"; CREATE TABLE orders ("+ddl+") ENGINE=InnoDB;"]
            if schema=='indexed':
                setup.append('INSERT INTO orders SELECT * FROM plain.orders;')
            else:
                for j in range(0,len(rows),500):
                    values = ['('+','.join("X'"+v.encode().hex()+"'" if v else 'NULL' for v in r)+')'
                              for r in rows[j:j+500]]
                    setup.append('INSERT INTO orders VALUES '+','.join(values)+';')
            mysql('\n'.join(setup+['ANALYZE TABLE orders;']))
            require(mysql('SELECT COUNT(*) FROM orders;',schema)=='99441','load')
            require(mysql(SQL+';',schema)=='45101','original result')
            if schema!='raw':
                require(mysql(EXPECTED+';',schema)=='45101','candidate result')
            result[schema] = compare(schema,port,pwd)
        return result
    finally:
        run('docker','rm','-fv',cid)


if __name__=='__main__':
    version, source, output = sys.argv[1:]
    save(Path(output), trial(version, Path(source)))
