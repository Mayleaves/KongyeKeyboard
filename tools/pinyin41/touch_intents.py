"""Offline evaluation of one-letter touch ambiguity, on synthetic IME observations only."""
from collections import Counter
from itertools import product
from pathlib import Path
import json
import sys

from touch_pairs import audit, plain

ASSETS = Path(__file__).resolve().parents[2] / 'app/src/androidTest/assets'
FIXTURE = ASSETS / 'touch-intents.txt'
POSITIONS = ('center', 'toward', 'away')
MASKS = (15, 14, 0)
ROWS = ('qwertyuiop', 'asdfghjkl', 'zxcvbnm')


def adjacent(a, b):
    if len(a) != len(b):
        return False
    diffs = [(x, y) for x, y in zip(a, b) if x != y]
    if len(diffs) != 1:
        return False
    x, y = diffs[0]
    return any(x in r and y in r and abs(r.index(x)-r.index(y)) == 1 for r in ROWS)


def fixture():
    out = {}
    reserved = {r[k] for split in ('train', 'validation', 'test')
                for r in json.loads((ASSETS/'pinyin41'/f'{split}.json').read_text('utf8'))['cases']
                for k in ('family', 'input')}
    for line in FIXTURE.read_text('utf8').splitlines():
        group, raw, original, rival, target, third, word = line.split()
        assert raw not in out and adjacent(raw, rival)
        assert len({original, target, word}) == 3
        assert not {raw, rival, third} & reserved
        if group == 'neighbor':
            assert third != rival and adjacent(raw, third)
        elif group == 'missing':
            assert any(third[:i]+third[i+1:] == raw for i in range(len(third)))
        else:
            assert group == 'mixed' and len(third) > len(raw)
            assert any(raw in (third[:i+1], third[0]+third[i:]) for i in range(1, len(third)))
        out[raw] = group, [(original, raw), (target, rival), (word, third)]
    assert len(out) == 24 and set(Counter(g for g, _ in out.values()).values()) == {8}
    assert len({s for _, labels in out.values() for _, s in labels}) == 72
    return out


def project(page, raw, mask, eligible, depth, slot, protect):
    """Return 1-based source rank or zero. Never receive labels, position or baseline ranks."""
    if not mask & 1 or len(page) <= slot:
        return 0
    w, py, n, fix, abbr, fuzzy = page[slot-1]
    if protect and n == len(raw) and plain(py) == raw and not (fix or abbr or fuzzy):
        return 0
    return next((i for i in eligible if slot < i <= depth), 0)


def verify(r, group, labels):
    raw, page = r['raw'], r['first48']
    assert r['group'] == group and r['extendedFallbackChecks'] == 3
    assert [r['correct'], r['target'], r['rival']] == [labels[0][0], labels[1][0], labels[1][1]]
    assert page[:12] == r['first12'] and len(page) == min(48, r['count'])
    assert len(r['strict']) == len(r['labelHits']) == 3
    for idx, (word, py) in enumerate(labels):
        rank, hit = r['strict'][idx], r['labelHits'][idx]
        assert 0 <= rank <= r['count'] and bool(rank) == (hit is not None)
        if rank:
            assert hit[0] == word and hit[2] == len(raw) and plain(hit[1]) == py
        actual = next((i for i, c in enumerate(page, 1) if c[0] == word and
                       c[2] == len(raw) and plain(c[1]) == py), 0)
        assert actual == (rank if rank <= 48 else 0)
        if actual:
            assert page[actual-1] == hit
    assert r['strict'][:2] == [r['base']['correctRank'], r['base']['targetRank']]
    eligible = r['eligibleRanks']
    assert eligible == sorted(set(eligible))
    for i in eligible:
        assert 1 <= i <= len(page) and r['mask'] == 15 and r['position'] != 'center'
        _, py, n, _, abbr, fuzzy = page[i-1]
        assert not (abbr or fuzzy) and n == len(raw) and adjacent(raw, plain(py))
        if r['position'] == 'toward':
            assert plain(py) == r['rival'] and 0 <= r['delta'] <= .10
    if r['position'] == 'toward' and r['mask'] == 15:
        assert 0 <= r['delta'] <= .10
        assert eligible == [i for i, c in enumerate(page, 1)
                            if c[2] == len(raw) and not (c[4] or c[5]) and plain(c[1]) == r['rival']]
    for strategy, guard in [('plain', False), ('guarded', True)]:
        assert r[strategy]['movedFrom'] == project(page, raw, r['mask'], eligible, 12, 3, guard)


def evaluate(r, depth, slot, protect):
    page, raw = r['first48'], r['raw']
    source = project(page, raw, r['mask'], r['eligibleRanks'], depth, slot, protect)
    before = r['strict']
    after = [(slot if rank == source else rank+int(slot <= rank < source))
             if source else rank for rank in before]
    event = dict(raw=raw, group=r['group'], before=before, after=after, moved=source)
    if source:
        c, d = page[source-1], page[slot-1]
        event.update(promoted=c[0], reading=c[1], displaced=d[0], displacedPy=d[1],
                     displacedKind=('partial' if d[2] != len(raw) else 'abbr' if d[4] else
                                    'fuzzy' if d[5] else 'repair' if d[3] else
                                    'exact' if plain(d[1]) == raw else 'other'),
                     homophone=plain(c[1]) == r['rival'] and c[0] != r['target'],
                     otherDirection=plain(c[1]) != r['rival'])
        # Cross-check ranks against an actual permutation, including hidden tail.
        order = list(range(1, r['count']+1))
        order.insert(slot-1, order.pop(source-1))
        assert order[0] == 1 and [order.index(i)+1 if i else 0 for i in before] == after
    return event


def summary(events):
    moves = [e for e in events if e['moved']]
    out = dict(n=len(events), moved=len(moves),
               homophone=sum(e['homophone'] for e in moves),
               otherDirection=sum(e['otherDirection'] for e in moves),
               displaced=dict(Counter(e['displacedKind'] for e in moves)))
    for k in [3, 4]:
        def hit(r):
            return 0 < r <= k
        out[f'top{k}'] = {name:dict(
            base=sum(hit(e['before'][i]) for e in events),
            result=sum(hit(e['after'][i]) for e in events),
            lost=sum(hit(e['before'][i]) and not hit(e['after'][i]) for e in events),
            gained=sum(not hit(e['before'][i]) and hit(e['after'][i]) for e in events))
            for i, name in enumerate(['original','rival','third'])}
    return out


def analyze(data):
    assert data['complete'] and data['passed'] and data['synthetic'] and data['liveIme']
    assert data['rankingChanged'] is False and data['runToken']
    assert data['settingsPreserved'] and data['statsDataPreserved'] and data['personalDataPreserved']
    trials = fixture()
    rows = data['cases']
    audit(rows)
    assert {r['raw'] for r in rows} == set(trials)
    assert all(b['generation'] > a['generation'] for a,b in zip(rows,rows[1:]))
    for r in rows:
        verify(r, *trials[r['raw']])
    result = {}
    for mask, pos in product(MASKS, POSITIONS):
        group = [r for r in rows if r['mask'] == mask and r['position'] == pos]
        report = {}
        for name,depth,slot,protect in [('direct12',12,3,False), ('guard12',12,3,True),
                                        ('guard48',48,3,True), ('fourth48',48,4,False)]:
            events = [evaluate(r,depth,slot,protect) for r in group]
            report[name] = dict(summary=summary(events), events=[e for e in events if e['moved']])
            if mask != 15 or pos == 'center':
                assert not report[name]['events']
        result[f'{mask}-{pos}'] = report
    focus = [r for r in rows if r['mask']==15 and r['position']=='toward']
    bins = Counter()
    for r in focus:
        rank = r['strict'][1]
        bins['missing' if not rank else '1-3' if rank<=3 else '4-12' if rank<=12
             else '13-48' if rank<=48 else '49+'] += 1
    changes = {f'{mask}-{pos}': [r['raw'] for r in rows if r['mask']==mask and r['position']==pos and
               r['first12']!=next(c['first12'] for c in rows if c['mask']==mask and
                                 c['position']=='center' and c['raw']==r['raw'])]
               for mask,pos in product(MASKS, ('toward','away'))}
    return dict(groups=result, rivalBins=dict(bins), prefixDifferences=changes,
                observed=[dict(raw=r['raw'],group=r['group'],labels=trials[r['raw']][1],
                               ranks=r['strict'],hits=r['labelHits'],eligible=r['eligibleRanks']) for r in focus])


if __name__ == '__main__':
    print(json.dumps(analyze(json.loads(Path(sys.argv[1]).read_text('utf8'))),ensure_ascii=False,indent=2))
