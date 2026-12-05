"""Independent inventory check: every extracted upstream heuristic SQL assertion has a matrix family.

This is *not* rule parity. Never use the assertion count as the denominator for type coverage.
"""
import argparse
import collections
import csv
import hashlib
import re
import tarfile
from pathlib import Path
from replay_soar import COMMIT, HERE, SHA256, extract

def classify(sql):
    # Only inspect the fixed literal fixture corpus. Strip comments without interpreting words in values.
    tokens=re.findall(r"/\*[\s\S]*?\*/|'(?:''|\\.|[^'])*'|\"(?:\\.|[^\"])*\"|`(?:``|[^`])*`|[A-Za-z_][\w$]*|[^\s]",sql)
    words=[w.upper() for w in tokens if not w.startswith('/*')]
    lead=words[0]
    if lead=='SELECT':
        if 'OUTFILE' in words:return 'SELECT INTO OUTFILE'
        if 'DUMPFILE' in words:return 'SELECT INTO DUMPFILE'
        if 'UNION' in words:return 'SELECT UNION ALL' if words[words.index('UNION')+1]=='ALL' else 'SELECT UNION'
        return 'SELECT'
    if lead in ('UPDATE','DELETE'):return lead+(' JOIN' if 'JOIN' in words else '')
    if lead in ('INSERT','REPLACE'):
        if 'DUPLICATE' in words:return 'INSERT ON DUPLICATE KEY UPDATE'
        if 'SELECT' in words:return lead+' SELECT'
        if 'VALUES' in words:return lead+' VALUES'
        if 'SET' in words:return lead+' SET'
        raise ValueError('unmapped write fixture')
    if lead=='USE':return 'USE (client delimiter)'
    if words[:2]==['SHOW','DATABASES']:return 'SHOW DATABASES (client delimiter)'
    if words[:3]==['LOAD','DATA','INFILE']:return 'LOAD DATA INFILE'
    if words[:2] in (['CREATE','TEMPORARY'],['CREATE','UNIQUE']):return ' '.join(words[:3])
    if lead in ('CREATE','ALTER','DROP','TRUNCATE'):return ' '.join(words[:2])
    raise ValueError('unmapped upstream statement: '+lead)

def check(archive):
    with tarfile.open(archive) as t:src=t.extractfile('soar-'+COMMIT+'/advisor/heuristic_test.go').read()
    if hashlib.sha256(src).hexdigest()!=SHA256:raise ValueError('unverified upstream test source')
    cases,skipped=extract(src.decode())
    # Known bespoke functions: database-dependent ALTER metadata and error formatting.
    if set(skipped)!={'TestRuleMaxTextColsCountWithEnv','TestRuleMySQLError'}:raise ValueError(skipped)
    matrix={r['statement_type'] for r in csv.DictReader((HERE/'soar-type-matrix.csv').open())}
    groups=collections.defaultdict(list)
    for case in cases:
        family=classify(case.sql)
        if family not in matrix:raise ValueError((case.line,family))
        groups[family].append(str(case.line))
    return sorted((k,len(v),';'.join(v)) for k,v in groups.items())

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('archive',type=Path);p.add_argument('output',type=Path);a=p.parse_args()
    data=check(a.archive)
    with a.output.open('w',newline='') as f:
        w=csv.writer(f,lineterminator='\n');w.writerow(['matrix_family','fixture_assertions','heuristic_test_go_lines']);w.writerows(data)
    print(sum(r[1] for r in data),'fixture assertions;',len(data),'represented families')
