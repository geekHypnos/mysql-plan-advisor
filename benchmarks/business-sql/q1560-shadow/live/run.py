"""Run only against an isolated disposable QA MySQL container with general_log=TABLE."""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
EXPECTED = {"repeat": (3, 3, 2, 0), "write": (2, 1, 0, 0), "concurrent": (2, 1, 0, 1)}
LOOKUP = "SELECT * FROM wp_users WHERE ID = '830017'"

def require(cond, why):
    if not cond:
        raise ValueError(why)

def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()

def command(args, **kw):
    return subprocess.run(args, text=True, capture_output=True, check=True, timeout=90, **kw).stdout.strip()

def main():
    name = os.environ['QA_CONTAINER']
    require(name.startswith('q1560-qa-'), 'dedicated QA container required')
    archive = Path(os.environ['QA_WP_ARCHIVE'])
    require(hashlib.sha256(archive.read_bytes()).hexdigest() ==
            '4cce99c3fb245db8ebbfd1f1f7772a1b132a32abdd1483a2b26facc57ee652b1', 'wrong archive')
    endpoint = command(['docker','port',name,'3306/tcp'])
    require(re.fullmatch(r'127\.0\.0\.1:\d+',endpoint), 'expected a private loopback port')
    def sql(query):
        return command(['docker','exec','-i','-e','MYSQL_PWD',name,'mysql','--batch',
                        '--raw','--skip-column-names','-uroot'],input=query+';\n')
    version, enabled, output = sql('SELECT VERSION(),@@global.general_log,@@global.log_output').split('\t')
    require(enabled == '1' and 'TABLE' in output, 'server audit not enabled')
    schema = 'qa_q1560_'+secrets.token_hex(6)
    def audit(tid):
        require(type(tid) is int and tid > 0, 'bad MySQL connection id')
        lines = sql(f"SELECT HEX(argument) FROM mysql.general_log WHERE thread_id={tid} "
                    "AND command_type='Query' ORDER BY event_time").splitlines()
        return [bytes.fromhex(s).decode() for s in lines]
    sql('CREATE DATABASE '+schema)
    try:
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            command(['tar','-xzf',str(archive),'-C',str(tmp)])
            site = tmp/'wordpress'
            shutil.copy(HERE/'wp-config.php', site/'wp-config.php')
            shutil.copy(HERE.parent/'db.php', site/'wp-content/db.php')
            log = tmp/'request.ndjson'; log.touch()
            entries=tmp/'admissions'; entries.touch()
            env = dict(os.environ, QA_SELECTED_LOG=str(entries), QA_SITE=str(site), QA_PORT=endpoint.split(':')[1],
                       QA_SCHEMA=schema, QA_LOG=str(log))
            health=tmp/'health'; health.touch()
            def request(case, sample):
                with health.open('a') as h:
                    return subprocess.run([env['PHP'],str(HERE/'request.php'),case],
                        env=dict(env, QA_SAMPLE=str(sample)),text=True,stdout=subprocess.PIPE,
                        stderr=h,timeout=90,check=True).stdout.strip()
            require(request('install',0).endswith('installed'), 'WP installation failed')
            # First regular boot persists WP's cron schedule after installation.
            require(request('warmup',0) == 'ready' and not log.stat().st_size, 'warmup')
            results = {}
            for case, counters in EXPECTED.items():
                runs = []
                for mode in (0,1):
                    sql(f'DELETE FROM {schema}.wp_users WHERE ID=830017')
                    before = log.read_text().splitlines()
                    r = json.loads(request(case, mode))
                    require(r['selected'] == bool(mode), 'request selection')
                    after = log.read_text().splitlines()
                    row = dict(zip(('N','Z','S','C'),counters),one_in=1)
                    require(after[:len(before)] == before and
                            [json.loads(s) for s in after[len(before):]] == ([row] if mode else []),
                            'unexpected shadow log: '+case)
                    reader = audit(r['reader'])
                    writer = audit(r['writer']) if r['writer'] else []
                    mark = reader.index('SELECT CONNECTION_ID()')
                    work = reader[mark+1:]
                    require(work.count(LOOKUP)==counters[0] and
                            len(work)==r['reader_workload_queries'], 'audit/WordPress counts disagree')
                    expect_hit = case != 'repeat'
                    answers = r['outputs']
                    require(len(answers)==3 and answers[0] is False and
                            ((answers[1:]==[False,False]) if not expect_hit else
                             (isinstance(answers[1],dict) and answers[1]==answers[2])), 'wrong returns')
                    if case == 'concurrent':
                        require(writer[-3:][0]=='START TRANSACTION' and
                                writer[-2].startswith('INSERT INTO wp_users ') and writer[-1]=='COMMIT',
                                'missing independent committed insert')
                    require(sum(s.startswith('INSERT INTO wp_users ') for s in work)==int(case=='write'),
                            'wrong writer')
                    runs.append((reader,writer,answers))
                require(runs[0]==runs[1], 'SQL sequence or returned data changed: '+case)
                results[case] = dict(reader_query_count_off_on=[len(x[0]) for x in runs],
                                     writer_query_count_off_on=[len(x[1]) for x in runs],
                                     workload_queries=r['reader_workload_queries'],
                                     q1560_queries=counters[0], N_Z_S_C=counters,
                                     returns=['absent' if v is False else 'qa_fixture' for v in answers],
                                     same_ordered_sql_and_results=True,
                                     workload_sql_sha256=digest(work), result_sha256=digest(answers))
            summary = json.loads(command([sys.executable,str(HERE.parent/'report.py'),str(log),
                                          '--source','observed','--health',str(health),'--selected-log',str(entries)]))
            require(summary == dict(source='observed',request_selected=3,window_complete=True,issues={},sample_requests=3,N=7,Z=5,S=2,C=1,
                                    conflict_observed=True,sample_saved_fraction_of_queries=2/7,
                                    sample_saved_fraction_of_zeros=2/5,estimated_saved_queries=2,
                                    estimated_saved_fraction_of_queries=2/7), 'summary mismatch')
            pilot_result=None
            if '--pilot' in sys.argv:
                from pilot import measure
                sql(f'DELETE FROM {schema}.wp_users WHERE ID=830017')
                sql('SET GLOBAL general_log=OFF')
                try: pilot_result=measure(env,tmp)
                finally: sql('SET GLOBAL general_log=ON')
            drill_result=None
            if '--drill' in sys.argv:
                from drill import rehearse
                sql(f'DELETE FROM {schema}.wp_users WHERE ID=830017')
                sql('SET GLOBAL general_log=OFF')
                try: drill_result=rehearse(env,tmp)
                finally: sql('SET GLOBAL general_log=ON')
            print(json.dumps(dict(drill=drill_result,pilot=pilot_result,environment='controlled-real-db-not-production',wp=r['wp'],
                                  php=r['php'],mysql=version,cases=results,summary=summary),indent=2))
    finally:
        sql('DROP DATABASE '+schema)

if __name__ == '__main__':
    try:
        main()
    except subprocess.CalledProcessError as err:
        sys.exit(f'command exited {err.returncode}: {err.stderr[-2400:]} {err.stdout[-1000:]}')
