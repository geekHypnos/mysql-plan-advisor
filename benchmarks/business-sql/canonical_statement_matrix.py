"""Crosswalk alternate observation IDs into audit types. Preserve the original sources and test IDs."""
import csv, collections
from pathlib import Path
from replay_soar import HERE

# Only aliases of the **sampled statement**, not different leaf types in the production.
ALIASES={
'CREATE TABLE LIKE (target name)':'CREATE TABLE LIKE','CREATE TABLE AS SELECT (target name)':'CREATE TABLE AS SELECT',
'AlterTableStmt':'ALTER TABLE','AnalyzeTableStmt':'ANALYZE TABLE','DeleteFromStmt':'DELETE',
'CreateDatabaseStmt':'CREATE DATABASE','CreateIndexStmt':'CREATE UNIQUE INDEX','CreateTableStmt':'CREATE TABLE',
'CreateViewStmt':'CREATE VIEW','DropDatabaseStmt':'DROP DATABASE','DropIndexStmt':'DROP INDEX','DropTableStmt':'DROP TABLE',
'DropViewStmt':'DROP VIEW','InsertIntoStmt':'INSERT VALUES','LoadDataStmt':'LOAD DATA INFILE','ReplaceIntoStmt':'REPLACE VALUES',
'SelectStmt':'SELECT','UnionStmt':'SELECT UNION','TruncateTableStmt':'TRUNCATE TABLE','UpdateStmt':'UPDATE',
'UseStmt':'USE (client delimiter)',
}
DISPLAY={
'AdminStmt':'ADMIN','AlterUserStmt':'ALTER USER','BeginTransactionStmt':'BEGIN / START TRANSACTION','BinlogStmt':'BINLOG',
'CommitStmt':'COMMIT','DeallocateStmt':'DEALLOCATE PREPARE','ExecuteStmt':'EXECUTE','ExplainStmt':'EXPLAIN',
'CreateUserStmt':'CREATE USER','CreateBindingStmt':'CREATE BINDING','DoStmt':'DO','DropUserStmt':'DROP USER',
'DropStatsStmt':'DROP STATS','DropBindingStmt':'DROP BINDING','FlushStmt':'FLUSH','GrantStmt':'GRANT',
'KillStmt':'KILL','LoadStatsStmt':'LOAD STATS','PreparedStmt':'PREPARE','RollbackStmt':'ROLLBACK',
'RenameTableStmt':'RENAME TABLE','RevokeStmt':'REVOKE','SetStmt':'SET','ShowStmt':'SHOW (除单列的 SHOW DATABASES)',
'SubSelect':'(SELECT)','TraceStmt':'TRACE','UnlockTablesStmt':'UNLOCK TABLES','LockTablesStmt':'LOCK TABLES',
'vitess:stream_statement':'STREAM','vitess:alter_statement:VSCHEMA':'ALTER VSCHEMA',
}
def canonical(key):
    if key in ALIASES:return ALIASES[key]
    if key in DISPLAY:return DISPLAY[key]
    if key.startswith('vitess:other_statement:'):return key.split(':')[-1]
    if key.endswith('Stmt') or key.startswith('vitess:'):raise ValueError('unmapped: '+key)
    return key

def build():
    rows=list(csv.DictReader((HERE/'soar-workload-current.csv').open()))
    base={r['statement_type']:r for r in csv.DictReader((HERE/'soar-statement-audit.csv').open())}
    grammar={r['production']:r for r in csv.DictReader((HERE/'soar-statement-grammar.csv').open())}
    if {r['type'] for r in rows}!=set(base)|set(grammar):raise ValueError('unreconciled inventory')
    groups=collections.defaultdict(list)
    for r in rows:groups[canonical(r['type'])].append(r)
    # Require all fixed syntax alternatives, not a generic low-threshold hit on one arbitrary sample.
    terminal=collections.defaultdict(set)
    expected=collections.defaultdict(set)
    for line in (HERE/'terminal-statement-controls.tsv').read_text().splitlines():
        if not line.startswith('#'):
            nk,q=line.split('\t');expected[nk].add(q)
    for e in csv.DictReader((HERE/'soar-terminal-controls.csv').open()):
        if (e['upstream_default']=='OK' and e['upstream_strict']=='CLA.012' and
            e['workload_default']==e['workload_strict']=='CONTROL_POLICY_CHECKED'):
            terminal[e['family']].add(e['sample'])
    verified={k for k,shapes in expected.items() if shapes==terminal[k]}
    for kind,data in groups.items():
        ids=[r['type'] for r in data]
        modes=[r['current'] for r in data]
        if not set(modes)<={'WORKLOAD_MATCH','POLICY_MATCH','CONDITIONAL_KEY_REVIEW'}:status='MISSING'
        elif 'WORKLOAD_MATCH' in modes:status='WORKLOAD'
        elif 'CONDITIONAL_KEY_REVIEW' in modes:status='WORKLOAD_CONDITIONAL'
        elif all(i in verified for i in ids):status='WORKLOAD_CONTROL_POLICY_VERIFIED'
        else:status='WORKLOAD_FINGERPRINT_POLICY'
        refs=[base[x]['upstream_fixture'] if x in base else grammar[x]['grammar_evidence'] for x in ids]
        if status=='WORKLOAD_CONTROL_POLICY_VERIFIED':refs+=['soar-terminal-controls.csv; soar-grammar-dispatch.csv; advisor/heuristic.go:1907']
        yield [kind,status,'; '.join(ids),'; '.join(refs),'; '.join(r['upstream'] for r in data),
               '; '.join(r['expected'] for r in data),'; '.join(r['baseline'] for r in data),
               'explicit subset' if kind=='SELECT' else 'not asserted for this type',
               'single-table grouped COUNT(*) with YEAR equality only' if kind=='SELECT' else 'no',
               'SoarStatementAuditContractTest: '+', '.join(ids),
               '; '.join(i+':'+r['diagnosis'] for i,r in zip(ids,data)),
               ('complete example + imported fingerprint; explicit byte threshold; no JDBC'
                if status=='WORKLOAD_CONTROL_POLICY_VERIFIED' else
                'complete example; key certainty requires independently attested source definition in analyze mode'
                if kind=='CREATE TABLE LIKE' else
                'complete example; projection alone does not prove a final row key'
                if kind=='CREATE TABLE AS SELECT' else
                'complete example; explicit threshold only for separate length-policy observations'
                if 'POLICY_MATCH' in modes else 'complete example; offline, no catalog required for the observed finding')]

if __name__=='__main__':
    rows=list(build())
    with (HERE/'soar-type-matrix.csv').open('w',newline='') as f:
        w=csv.writer(f,lineterminator='\n');w.writerow(['statement_type','current_support','probe_ids','source_or_fixture','rule_or_grammar','expected','baseline_by_probe','workload_rewrite','live_compare','contract_test','observed_workload_stage','required_context_for_probes']);w.writerows(rows)
    print(len(rows),collections.Counter(r[1] for r in rows))
