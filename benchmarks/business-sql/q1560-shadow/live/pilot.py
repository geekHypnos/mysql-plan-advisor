"""Controlled 5% pilot: identical requests, balanced blocks, end-to-end timing."""
from concurrent.futures import ThreadPoolExecutor
import json, math, os, random, subprocess, sys, time
from pathlib import Path
HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE.parent))
from report import window

def percentiles(xs):
    xs=sorted(xs)
    return dict(n=len(xs), **{f'p{q}':round(xs[math.ceil(len(xs)*q/100)-1],3)
                              for q in (50,95,99) if xs})

def measure(env,tmp):
    log=tmp/'pilot.ndjson'; log.touch()
    health=tmp/'pilot.health'; health.touch()
    entries=tmp/'pilot.selected'; entries.touch()
    def one(mode):
        start=time.perf_counter_ns()
        r=subprocess.run([env['PHP'],str(HERE/'request.php'),'repeat'],timeout=30,
                         capture_output=True,env=dict(env,QA_SAMPLE=str(mode),QA_LOG=str(log),QA_SELECTED_LOG=str(entries)),check=True)
        elapsed=(time.perf_counter_ns()-start)/1e6
        d=json.loads(r.stdout)
        if d['outputs']!=[False]*3 or d['reader_workload_queries']!=3:
            raise ValueError('pilot changed query behavior')
        return mode,elapsed,d['selected'],r.stderr
    response_crosscheck=0; durations={0:[],20:[]}; writes=[]
    seed=int(os.environ.get('QA_PILOT_SEED','1560')); rng=random.Random(seed)
    with ThreadPoolExecutor(max_workers=4) as pool, health.open('wb') as out:
        for _ in pool.map(one,[0]*16): pass
        for _ in range(50):
            block=[0]*20+[20]*20; rng.shuffle(block)
            for mode,ms,selected,err in pool.map(one,block):
                if not mode and selected: raise ValueError('unexpected selection')
                response_crosscheck+=int(selected); durations[mode].append(ms)
                for line in err.splitlines(keepends=True):
                    if b'Q1560_WRITE ' in line:
                        out.write(line)
                        r=json.loads(line.split(b'Q1560_WRITE ',1)[1])
                        if r['status']=='ok': writes.append(r['us'])
                    elif b'Q1560_COUNT_FAILED' in line or b'Q1560_RNG_FAILED' in line: out.write(line)
                    else: raise RuntimeError('unexpected PHP diagnostic')
    summary=window(log,health,entries)
    counts=summary['request_selected']
    if summary['window_complete'] and response_crosscheck!=counts:
        raise RuntimeError('independent admission count differs from CLI crosscheck')
    rejected={}
    if summary['window_complete'] and counts:
        for label,delta in [('missing',None),('undercount',-1),('overcount',1)]:
            path=tmp/('control-'+label)
            if delta is not None: path.write_bytes(b'S\n'*(counts+delta))
            control=window(log,health,path)
            if control['window_complete'] or control['estimated_saved_queries'] is not None or control['S']!=summary['S']:
                raise RuntimeError('bad counter not rejected: '+label)
            rejected[label]={k:control[k] for k in ('request_selected','issues','S','estimated_saved_queries')}
    # Resample paired time blocks, not isolated requests. Each block has 20 per arm.
    boot=random.Random(seed+10000); diffs=[]
    for _ in range(2000):
        starts=[20*boot.randrange(50) for _ in range(50)]
        q=[sorted(v for j in starts for v in durations[m][j:j+20])[989] for m in (0,20)]
        diffs.append(q[1]-q[0])
    diffs.sort()
    return dict(order_seed=seed,paired_block_bootstrap_p99_delta_ms_95pct=[round(diffs[49],3),round(diffs[1949],3)],
                count_negative_controls=rejected,environment='local CLI WordPress/MySQL, not production HTTP',one_in=20,
                concurrent_workers=4,off_ms=percentiles(durations[0]),on_ms=percentiles(durations[20]),
                actual_selected=counts,response_crosscheck=response_crosscheck,successful_data_append_us=percentiles(writes),summary=summary)
