"""Inspect saved hashes and the pinned upstream source; never load the Java SDK or a database."""
import argparse
import csv
import hashlib
import tarfile
import json
import re
from collections import Counter
from pathlib import Path
from replay_rewrites import HERE, COMMIT, digest, read_cases


def historical_spelling(case):
    """Reconstruct only documented display variants; digest match is not SQL equivalence."""
    n, sql = case.line, case.sql[0]
    if n in (33,37,112,116,139,143):
        columns = ', '.join(f"`film`.`{name}`" for name in case.schema['sakila.film'])
        return re.sub(r'(film\.)?\*', columns, sql, count=1)
    if n == 350: return sql.removesuffix(';')+' ENGINE=InnoDB;'
    if n == 371: return sql.replace('123802','1')
    if n == 392: return sql.replace('bigint(10)','bigint(20)')
    if n == 396: return sql.replace('bigint','bigint(20)')
    if n == 400: return sql.replace('int(20)','int(10)')
    if n in (537,543): return 'SELECT * FROM '+sql.split(' FROM ',1)[1]
    if n == 546: return 'SELECT * FROM '+sql.split(' USING ',1)[1]
    if n in (552,555): return 'SELECT * FROM '+sql[7:sql.index(' SET ')]+' WHERE '+sql.split(' WHERE ',1)[1]
    if n in (573,576): return sql[sql.index('SELECT 10'):]
    return None


def records(name):
    with (HERE/name).open(encoding='utf-8', newline='') as src:
        reader=csv.DictReader(src,strict=True)
        fields=reader.fieldnames or []
        if 'line' not in fields or len(fields)!=len(set(fields)):
            raise ValueError(f'invalid CSV header: {name}')
        rows=list(reader)
        if any(None in row or None in row.values() for row in rows):
            raise ValueError(f'wrong number of CSV fields: {name}')
    indexed={int(r['line']):r for r in rows}
    if len(indexed)!=len(rows): raise ValueError('duplicate source line: '+str(name))
    return indexed


def diff_replay(frozen,current):
    """Compare the same pinned assertions, not a probe run with different schema facts."""
    identity=('test','entry','upstream_setup','upstream_action','local_fixture','input_count',
              'expected_count','input_sha256','expected_sha256')
    matched={'EXACT','LEXICAL'}
    known=matched|{'DIFFERENT','NEEDS_SCHEMA','NO_CANDIDATE','REFUSED_INPUT','MISSING_FIXTURE_FACTS'}
    if frozen.keys()!=current.keys(): raise ValueError('cannot compare different replay row sets')
    counts=Counter(); changed=[]; regressions=[]
    for line,old in sorted(frozen.items()):
        new=current[line]
        if any(old[k]!=new[k] for k in identity): raise ValueError(f'different fixture or setup: {line}')
        a,b=old['result'],new['result']
        if b not in known: raise ValueError(f'unknown or unsuccessful replay result: {line}')
        h=new['candidate_sha256']
        if ((h and not re.fullmatch('[0-9a-f]{64}',h)) or
                (b in matched|{'DIFFERENT'} and (not h or not new['local_status'])) or
                (b=='EXACT' and h!=new['expected_sha256'])):
            raise ValueError(f'incomplete candidate evidence: {line}')
        output_changed=old['candidate_sha256']!=h
        status_changed=old['local_status']!=new['local_status']
        if a in matched and b not in matched: category='lost_text_match'
        elif a not in matched and b in matched: category='new_text_match'
        elif a!=b or output_changed or status_changed: category='changed'
        elif old['reason']!=new['reason']: category='reason_only'
        else: category='unchanged'
        counts[category]+=1
        # Matching SQL alone must not silently upgrade a read-only preview to a replacement.
        if a in matched and (b not in matched or status_changed): regressions.append(line)
        if category!='unchanged':
            changed.append(dict(line=line,test=old['test'],category=category,before=a,after=b,
                                prior_status=old['local_status'],current_status=new['local_status'],
                                candidate_hash_changed=output_changed))
    return dict(total=len(frozen),counts=dict(counts),changed=changed,protected_regressions=regressions)


def reconcile(archive):
    saved=(HERE/'soar-rewrite-replay.csv').read_text(encoding='utf-8')
    if hashlib.sha256(saved.encode()).hexdigest()!='632fb9a172ce526bb08af23fd3b9dd95c219adc5dd99a6f9819973b940abb847':
        raise ValueError('historical replay has changed; restore the frozen artifact before comparison')
    frozen=records('soar-rewrite-replay.csv')
    triage=records('soar-rewrite-triage.csv')
    cases,_=read_cases(archive)
    fixture=json.loads((HERE/'../../src/test/resources/fixtures/soar-rewrite-13.json').read_text(encoding='utf-8'))
    scoped={entry['line']:entry for entry in fixture['cases']}
    wanted={n for n,r in triage.items() if r['assessment'] in ('缺结构证明','空输出不作等价证据')}
    if (fixture['commit']!=COMMIT or fixture['source']!='ast/rewrite_test.go' or
            set(scoped)!=wanted or len(scoped)!=len(fixture['cases'])):
        raise ValueError('synthetic suite does not cover the frozen schema-dependent inputs')
    if set(frozen)!={c.line for c in cases} or set(triage)!={n for n,r in frozen.items() if r['result'] not in ('EXACT','LEXICAL')}:
        raise ValueError('frozen row set and triage disagree')
    matched=[]
    for case in cases:
        n=case.line
        row=frozen[n]
        if (row['test'],row['input_sha256'],row['expected_sha256'])!=(case.function,digest(case.sql),digest(case.want)):
            raise ValueError(f'upstream fixture mismatch: {n}')
        if n in scoped:
            item=scoped[n]
            if ([item['original']],[item['upstream']],[item['rule']],item['input_sha256'])!=(
                    case.sql,case.want,case.rules,row['input_sha256']):
                raise ValueError(f'synthetic suite changed a frozen statement or expectation: {n}')
        if n not in triage: continue
        item=triage[n]
        if (item['test'],item['input_sha256'],item['frozen_result'])!=(case.function,row['input_sha256'],row['result']):
            raise ValueError(f'wrong frozen reference: {n}')
        if not (HERE/item['local_test_source']).is_file(): raise ValueError(f'missing local source: {n}')
        s=historical_spelling(case)
        if s is None:
            if item['assessment']=='历史候选文本已定位': raise ValueError(f'missing reconstruction: {n}')
            continue
        if item['assessment']!='历史候选文本已定位' or not any(digest([v])==row['candidate_sha256'] for v in (s,s.rstrip(';'),s.rstrip(';')+';')):
            raise ValueError(f'historical output digest mismatch: {n}')
        matched.append(n)
    return dict(Counter(r['assessment'] for r in triage.values())), matched


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('archive',type=Path)
    p.add_argument('--current',type=Path,help='compare a separately produced standard rewrite replay CSV')
    args=p.parse_args()
    try:
        counts,lines=reconcile(args.archive)
        if args.current:
            if args.current.samefile(HERE/'soar-rewrite-replay.csv'):
                p.error('the frozen replay is not a current build result')
            delta=diff_replay(records('soar-rewrite-replay.csv'),records(args.current.resolve()))
            print(json.dumps(delta,ensure_ascii=False,indent=2))
            raise SystemExit(1 if delta['protected_regressions'] else 0)
        print('历史差异归类:', counts)
        print('已复原旧候选文本的上游行号:', ', '.join(map(str,lines)))
    except (ValueError, KeyError, OSError, csv.Error, tarfile.TarError) as exc:
        p.exit(2, f'回放对账未完成：{exc}\n')
