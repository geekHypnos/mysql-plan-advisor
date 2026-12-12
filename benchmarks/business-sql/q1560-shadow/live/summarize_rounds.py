"""Render repeated pilots without pooling percentiles or dropping incomplete windows."""
import json
from pathlib import Path

root = Path(__file__).resolve().parent
rows = []
for n in (1, 2, 3):
    p = json.loads((root / 'repeat-pilot' / f'round-{n}.json').read_text())['pilot']
    a,b = p['off_ms'],p['on_ms']
    s = p['summary']
    counts = (p['actual_selected'],s['sample_requests'],p['successful_data_append_us']['n'],p['response_crosscheck'])
    assert (a['n'],b['n'],p['one_in'],p['concurrent_workers'])==(1000,1000,20,4)
    ok = s['window_complete'] and not s['issues'] and len(set(counts))==1
    rows.append(dict(round=n, off_p95=a['p95'],on_p95=b['p95'],off_p99=a['p99'],on_p99=b['p99'],
                     delta_ms=round(b['p99']-a['p99'],3),delta_pct=round((b['p99']/a['p99']-1)*100,2),
                     interval_ms=p['paired_block_bootstrap_p99_delta_ms_95pct'],entry_data_receipt_response=counts,
                     reconciled=ok,issues=s['issues']))
print(json.dumps(rows,indent=2))
