"""One isolated WP instance: independent dispatch counter, injected entropy outage, rollback."""
import json, os, subprocess, sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from threading import Lock
HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent))
from canary import closed

def rehearse(env,tmp):
    def phase(name, mode, n, deny_entropy=False):
        d=tmp/name; d.mkdir()
        for f in ('data','health','admissions'): (d/f).touch()
        args=[env['PHP']]
        if deny_entropy:
            # PHP sandbox for this process only. WP and test dirs accessible, /dev/urandom not.
            args+=['-d','open_basedir='+str(tmp)+os.pathsep+str(HERE)]
        args += [str(HERE/'request.php'),'repeat']
        e=dict(env,QA_SAMPLE=str(mode),QA_LOG=str(d/'data'),QA_SELECTED_LOG=str(d/'admissions'))
        lock=Lock(); dispatched=0
        def request(_):
            nonlocal dispatched
            with lock: dispatched+=1  # admission at external driver BEFORE sending to WP
            x=subprocess.run(args,env=e,text=True,capture_output=True,timeout=45,check=True)
            r=json.loads(x.stdout)
            if r['outputs']!=[False]*3 or r['reader_workload_queries']!=3: raise RuntimeError('changed request')
            return r['selected'],x.stderr
        responses=0
        with ThreadPoolExecutor(max_workers=4) as pool,(d/'health').open('w') as h:
            for sel,stderr in pool.map(request,range(n)):
                h.write(stderr); responses+=sel
        (d/'eligible.json').write_text(json.dumps(dispatched))
        result=closed(d)
        assert responses==result['selected'] and dispatched==n
        return result,d
    active,d=phase('gray',20,1000)
    if active['action']=='STOP': raise RuntimeError('normal window triggered stop: '+str(active))
    # A single known RNG failure must stop even when below minimum rate-test volume.
    fault,_=phase('fault',20,1,True)
    if fault['action']!='STOP' or fault['report']['issues'].get('random_source_failed')!=1:
        raise RuntimeError('injected outage did not stop: '+str(fault))
    # Point the disabled phase at the SAME sinks to detect any post-switch activity.
    rollback_env=dict(env,QA_SAMPLE='0',QA_LOG=str(d/'data'),QA_SELECTED_LOG=str(d/'admissions'))
    before=[(d/f).read_bytes() for f in ('data','admissions','health')]
    for _ in range(20):
        x=subprocess.run([env['PHP'],str(HERE/'request.php'),'repeat'],env=rollback_env,
                         check=True,timeout=45,text=True,capture_output=True)
        r=json.loads(x.stdout)
        assert not r['selected'] and r['outputs']==[False]*3 and r['reader_workload_queries']==3 and not x.stderr
    assert before==[(d/f).read_bytes() for f in ('data','admissions','health')]
    return dict(instance='isolated WP CLI, no business traffic',normal=active,injected=fault,
                rollback=dict(one_in=0,requests=20,real_Q1560=60,new_admissions=0,new_data=0,new_receipts=0))
