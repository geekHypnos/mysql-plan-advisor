"""Gate closed, consecutive single-instance 5% windows; never change business settings."""
import argparse
import json
import math
from pathlib import Path
from report import window

def tail(n,k):
    """Smaller-side binomial tail at k, p=1/20; stable even if P(X=0) underflows."""
    p=.05; lower=k<=n*p
    mass=math.exp(math.lgamma(n+1)-math.lgamma(k+1)-math.lgamma(n-k+1)
                  +k*math.log(p)+(n-k)*math.log1p(-p))
    total=mass
    while mass and (k>0 if lower else k<n):
        if lower:
            mass*=k/(n-k+1)*19; k-=1
        else:
            mass*=(n-k)/(k+1)/19; k+=1
        total+=mass
        if mass<1e-16*total: break
    return total

def gate(summary, eligible, prev=(), *, critical=False, latency_bad=False):
    """prev = flags for immediately preceding closed window in same rollout."""
    k=summary['request_selected']; flags=set(); stop=[]
    denom_ok=type(eligible) is int and eligible>=0 and type(k) is int and 0<=k<=eligible
    enough=denom_ok and eligible>=1000
    prob=tail(eligible,k) if enough else None
    if not denom_ok or not summary['window_complete']: flags.add('incomplete')
    if prob is not None and prob<.005: flags.add('rate_outside_99pct')
    if latency_bad: flags.add('latency')
    if critical: stop.append('service_alarm')
    if summary['issues'].get('random_source_failed'): stop.append('random_source_failed')
    if enough and k==0: stop.append('zero_selected')
    stop+=sorted(flags.intersection(prev))
    hold=bool(flags or stop or not enough)
    result=dict(summary)
    if hold:
        for key in result:
            if key.startswith(('estimated_','sample_saved_fraction')): result[key]=None
    return dict(eligible=eligible,selected=k,actual_rate=k/eligible if denom_ok and eligible else None,
                binomial_tail=prob,flags=sorted(flags),reasons=stop,
                action='STOP' if stop else 'HOLD' if hold else 'OBSERVE',report=result)

def closed(directory,prev=()):
    d=Path(directory)
    try: eligible=json.loads((d/'eligible.json').read_text())
    except (OSError,ValueError): eligible=None
    s=window(d/'data',d/'health',d/'admissions')
    # Never apply a fixed 5% rate check to an export containing other weights.
    if s['window_complete']:
        with (d/'data').open() as f:
            if any(json.loads(line)['one_in']!=20 for line in f):
                s['window_complete']=False; s['issues']['wrong_weight']=1
    # Optional independently exported service/SLO/queue alarm and same-route control.
    sigpath=d/'signals.json'
    critical=bad=False
    if sigpath.exists():
        try:
            sig=json.loads(sigpath.read_text())
            critical=sig['critical']
            if type(critical) is not bool: raise ValueError()
            on,off=sig['on_p99_ms'],sig['off_p99_ms']
            if not all(type(v) in (float,int) and math.isfinite(v) and v>=0 for v in (on,off)): raise ValueError()
            if not all(type(sig[k]) is int and sig[k]>=0 for k in ('on_n','off_n')): raise ValueError()
            bad=min(sig['on_n'],sig['off_n'])>=1000 and on>off*1.05 and on-off>20
        except (ValueError,TypeError,KeyError,OSError):
            s['window_complete']=False; s['issues']['invalid_service_signals']=1
            critical=bad=False
    result=gate(s,eligible,prev,critical=critical,latency_bad=bad)
    result['service_signals_supplied']=sigpath.exists()
    return result

if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('windows',nargs='+',help='in order, same instance; each contains eligible.json, data, health, admissions')
    prev=[]
    for path in ap.parse_args().windows:
        out=closed(path,prev); print(json.dumps(out)); prev=out['flags']
        if out['action']=='STOP': break
