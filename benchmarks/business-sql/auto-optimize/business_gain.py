"""Offline benchmark only. One frozen cohort/version per call, never production savings."""
from collections import Counter
from decimal import Decimal
from math import isfinite
from re import fullmatch

from collect import check_metrics, require, verify


def _complete(side):
    runs = side.get('rounds', [])
    if len(runs) != 8 or any(r.get('reasonCode') or r.get('serverMs') is None
                            or r.get('rowsExamined') is None for r in runs):
        return False
    require(all(isfinite(r['serverMs']) and isfinite(r['rowsExamined']) for r in runs), 'metrics')
    check_metrics(side)
    return True


def _sample(item, failures):
    """Return G, V, winner strategy (not C1/C2 ordinals), baseline and winner ms."""
    opt = item.get('optimization', {})
    decision = opt.get('decision', {})
    candidates = opt.get('candidates', [])
    base = opt.get('baseline', {})
    measured = _complete(base)
    valid = []
    require(len({c['id'] for c in candidates}) == len(candidates), 'duplicate candidate')
    mismatch = False
    if not candidates:
        reason = item.get('verification', {}).get('reasonCode')
        if reason in ('TIMEOUT', 'BATCH_BUDGET_EXHAUSTED'):
            failures[reason] += 1
    for c in candidates:
        if c.get('equalResults') is False or c.get('status') == 'RESULT_MISMATCH':
            failures['RESULT_MISMATCH'] += 1
            mismatch = True
        elif c.get('equalResults') is not True or not c.get('admitted'):
            failures[c.get('reasonCode') or item.get('verification', {}).get('reasonCode') or decision.get('reasonCode') or 'NOT_MEASURED'] += 1
        elif not measured or not _complete(c):
            failures['INCOMPLETE_COUNTERS'] += 1
        elif opt.get('resultRows', 0) <= 0:
            failures['EMPTY'] += 1
        else:
            valid.append(c)
            if (c['serverMsMedian'] > base['serverMsMedian']
                    or c['rowsExaminedMedian'] > base['rowsExaminedMedian']):
                failures['REGRESSION'] += 1
            elif decision.get('status') == 'NO_GAIN':
                failures['NO_GAIN'] += 1
    strategy = after = None
    if decision.get('status') == 'RECOMMENDED':
        require(not mismatch and valid and len(valid) == len(candidates), 'unsafe recommendation')
        verify(opt, suppress_empty=True)
        winner, = [c for c in valid if c['id'] == decision['winner']]
        # targetOrdinal is a frozen, literal-independent token position supplied
        # by the offline fixture, never the changing UTF-16 offset or C1/C2.
        strategy = tuple((e['rule'], e.get('blockId'), e.get('targetOrdinal'))
                         for e in winner['edits'])
        after = winner['serverMsMedian']
    return bool(candidates), bool(valid), strategy, base['serverMsMedian'] if measured else None, after


def summarize(rows):
    """Rows: (anonymous template ID, historical ms or None, {frozen sample ID: workload item}).
    Empty samples means not eligible; missing outcomes for eligible samples must remain as {}.
    """
    counts = dict.fromkeys('NEGVR', 0)
    failures = Counter()
    seen, recommended, missing = set(), [], []
    verified = []
    total = reached = before = adopted = Decimal(0)
    weighted = True
    for key, ms, samples in rows:
        require(key not in seen, 'duplicate template')
        seen.add(key)
        counts['N'] += 1
        if ms is None:
            weighted = False
        else:
            ms = Decimal(str(ms))
            require(ms.is_finite() and ms >= 0, 'historical ms')
            total += ms
        if not samples:
            continue
        counts['E'] += 1
        observations = [_sample(item, failures) for item in samples.values()]
        counts['G'] += all(o[0] for o in observations)
        if all(o[1] for o in observations):
            verified.append(key)
            counts['V'] += 1
        strategies = {o[2] for o in observations}
        take = None not in strategies and len(strategies) == 1
        if take and len(samples) > 1:
            if any(type(n) is not int or n < 0 for _, block, pos in observations[0][2]
                   for n in (block, pos)):
                take = False
                failures['UNPROVEN_STRATEGY'] += 1
        if take:
            counts['R'] += 1
            recommended.append(key)
            if ms is not None:
                reached += ms
        for sample, (_, _, _, original, winner) in zip(samples, observations, strict=True):
            if original is None:
                missing.append([key, sample])
                continue
            before += Decimal(str(original))
            adopted += Decimal(str(winner if take else original))

    def pct(a, b):
        return round(float(100 * a / b), 6) if b else None

    return dict(counts, H_ms=str(total) if weighted and seen else None,
                ratesPct={a+'/'+b: pct(counts[a], counts[b]) for a, b in ('RN','RE','GE','VG','RV')},
                reachedPct=pct(reached, total) if weighted else None, recommended=sorted(recommended), verified=sorted(verified),
                beforeMs=str(before) if before else None, adoptedMs=str(adopted) if before else None,
                savedMs=str(before-adopted) if before else None, replayGainPct=pct(before-adopted, before), excluded=missing,
                failures=dict(failures), blocked=bool(failures['RESULT_MISMATCH']))


def paired(rows):
    """Each sample maps to (old workload item, new item) for the SAME input/snapshot.
    Missing measurements stay in funnel counts but not in either paired time sum.
    """
    rows = list(rows)
    old, new = (summarize((key, ms, {k: pair[i] for k, pair in samples.items()})
                           for key, ms, samples in rows) for i in range(2))
    left, right = set(old['recommended']), set(new['recommended'])
    excluded = {tuple(k) for k in old['excluded'] + new['excluded']}
    sums = [Decimal(0), Decimal(0)]
    needs_three_way, new_only = [], []

    def adopted(item):
        opt = item['optimization']
        winner, = [c for c in opt['candidates'] if c['id'] == opt['decision']['winner']]
        return winner

    for key, _, samples in rows:
        if key in right-left:
            for sample, (a, b) in samples.items():
                if (key, sample) in excluded:
                    opt = b['optimization']
                    new_only.append(Decimal(str(opt['baseline']['serverMsMedian']))
                                    - Decimal(str(adopted(b)['serverMsMedian'])))
    for key, _, samples in rows:
        for sample, pair in samples.items():
            require(len(pair) == 2, 'sample pair')
            if (key, sample) in excluded:
                continue
            # Price both choices from ONE run. A winner compared with a
            # different winner needs independent three-way measurements.
            if key in left & right:
                a, b = (adopted(item).get('sqlSha256') for item in pair)
                if not isinstance(a, str) or not fullmatch('[0-9a-f]{64}', a) or a != b:
                    needs_three_way.append([key, sample])
                    continue
            ref = pair[int(key in right)]
            original = ref['optimization']['baseline']['serverMsMedian']
            for i, selected in enumerate((left, right)):
                ms = adopted(ref)['serverMsMedian'] if key in selected else original
                sums[i] += Decimal(str(ms))
    added = right-left
    return dict(old=old, new=new, added=sorted(added), lost=sorted(left-right),
                firstWinFromV=sorted(added.intersection(old['verified'])),
                firstWinNewV=sorted(added.difference(old['verified'])),
                newOnlySavedMs=str(sum(new_only)) if new_only else None,
                needsThreeWay=needs_three_way,
                net=len(right)-len(left), excluded=[list(k) for k in sorted(excluded)],
                pairedMs=[str(t) for t in sums] if sums[0] else None,
                pairedGainPct=round(float(100*(1-sums[1]/sums[0])),6) if sums[0] else None)
