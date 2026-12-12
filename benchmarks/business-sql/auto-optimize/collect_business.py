"""Independent v0.4 controls. Never infer workload weights from synthetic examples."""
from decimal import Decimal


def summarize(items):
    stages = ('diagnosed', 'located', 'candidate', 'admitted', 'consistent', 'measured', 'recommended')
    counts = {k: [0, Decimal(0)] for k in ('imported', *stages)}
    seen = set()
    reasons = {}
    for item in items:
        key, seconds = item['id'], Decimal(item['seconds'])
        if key in seen or not key or not seconds.is_finite() or seconds < 0:
            raise ValueError('invalid template or duration')
        seen.add(key)
        reached = max((stages.index(stage)+1 for stage in item['outcomes']), default=0)
        for stage in ('imported', *stages[:reached]):
            counts[stage][0] += 1
            counts[stage][1] += seconds
        if reached < len(stages):
            reasons[key] = item.get('reason', 'UNKNOWN')
    result = {'notRecommended': reasons}
    for stage, values in counts.items():
        for unit, value, total in zip(('Templates', 'Seconds'), values, counts['imported']):
            result[stage+unit] = value
            if stage != 'imported':
                result[stage+unit+'Share'] = Decimal(value)/total if total else None
    return result
