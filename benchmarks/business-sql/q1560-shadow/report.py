"""Summarize a closed window. No independent reconciliation => no projections."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path

KEYS = ('one_in', 'N', 'Z', 'S', 'C')

def checked(row):
    if not isinstance(row, dict) or set(row) != set(KEYS) or any(type(row[k]) is not int for k in KEYS):
        raise ValueError('invalid request record')
    w,n,z,s,c = (row[k] for k in KEYS)
    if not (1 <= w <= 65536 and 0 <= s <= z <= n and 0 <= c <= n-z):
        raise ValueError('invalid request counters')
    return w,n,z,s,c

def summarize(rows, *, complete=False):
    n=z=s=c=wn=ws=num=0
    for row in rows:
        w,ni,zi,si,ci=checked(row)
        num+=1; n+=ni; z+=zi; s+=si; c+=ci; wn+=w*ni; ws+=w*si
    return dict(sample_requests=num,N=n,Z=z,S=s,C=c,window_complete=complete,
                conflict_observed=(c>0) if num else None,
                sample_saved_fraction_of_queries=s/n if complete and n else None,
                sample_saved_fraction_of_zeros=s/z if complete and z else None,
                estimated_saved_queries=ws if complete and num else None,
                estimated_saved_fraction_of_queries=ws/wn if complete and wn else None)

def window(log, health=None, selected=None):
    issues=Counter(); data=Counter(); receipts=Counter()
    expected=None
    if selected is not None:
        try:
            with Path(selected).open('rb') as f:
                count=0
                for line in f:
                    if line != b'S\n': raise ValueError()
                    count+=1
                expected=count
        except (ValueError,OSError): issues['selected_file_invalid_or_missing']+=1
    def records():
        try:
            with Path(log).open('rb') as f:
                for line in f:
                    try:
                        if not line.endswith(b'\n'): raise ValueError()
                        row=json.loads(line); checked(row)
                    except (ValueError, UnicodeError):
                        issues['invalid_data']+=1; continue
                    data[hashlib.sha256(line).hexdigest()]+=1
                    yield row
        except OSError: issues['data_unavailable']+=1
    stats=summarize(records(),complete=True)
    if health is None: issues['missing_health']+=1
    else:
        try:
            with Path(health).open('rb') as f:
                for line in f:
                    try:
                        if b'Q1560_RNG_FAILED' in line:
                            issues['random_source_failed']+=1; continue
                        if b'Q1560_COUNT_FAILED' in line:
                            issues['admission_write_failed']+=1; continue
                        # Export only Q1560_WRITE receipts from the independent PHP log.
                        if not line.endswith(b'\n'): raise ValueError()
                        r=json.loads(line.split(b'Q1560_WRITE ',1)[1])
                        if r['status'] not in ('ok','failed','short') or type(r['us']) is not int or r['us']<0 or not isinstance(r['sha256'],str): raise ValueError()
                        if r['status']=='ok': receipts[r['sha256']]+=1
                        else: issues['write_'+r['status']]+=1
                    except (IndexError,TypeError,KeyError,ValueError,UnicodeError): issues['invalid_health']+=1
        except OSError: issues['health_unavailable']+=1
    if expected is None: issues['expected_selected_unknown']+=1
    elif expected != stats['sample_requests']: issues['selected_count_mismatch']+=1
    if receipts!=data: issues['receipt_mismatch']+=1
    if issues:
        stats['window_complete']=False
        for k in tuple(stats):
            if k.startswith(('sample_saved_fraction','estimated_')): stats[k]=None
    return dict(**stats,request_selected=expected,issues=dict(issues))

if __name__ == '__main__':
    p=argparse.ArgumentParser(description=__doc__); p.add_argument('log')
    p.add_argument('--source',required=True,choices=('observed','synthetic'))
    p.add_argument('--health'); p.add_argument('--selected-log')
    a=p.parse_args()
    print(json.dumps(dict(source=a.source,**window(a.log,a.health,a.selected_log)),indent=2))
