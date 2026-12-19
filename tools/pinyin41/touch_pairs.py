"""Summarize synthetic touch-pairs observations without tuning against target words."""
from itertools import product
from pathlib import Path
import json
import sys


def top3(rank):
    return 1 <= rank <= 3


def plain(py):
    return py.replace(" ", "").replace("'", "")


def audit(rows):
    # Recount ranks using the captured prefix, including homophones, rather
    # than counting a move of a different word as a hit on the chosen target.
    expected = set(product((0, 14, 15), ("center", "toward", "away")))
    raw = {r['raw'] for r in rows}
    assert len(raw) in (24, 28) and len(rows) == len(raw) * len(expected)
    assert {(r['raw'], (r['mask'], r['position'])) for r in rows} == set(product(raw, expected))
    for r in rows:
        assert r['observed'] == r['raw'] and r['passed'] and r['identityPreserved']
        assert r['fallbackChecks'] == 3
        assert len(r['raw']) == len(r['rival'])
        assert [i for i, (a, b) in enumerate(zip(r['raw'], r['rival'])) if a != b] == [r['index']]
        for name in ('base', 'plain', 'guarded'):
            record = r[name]
            prefix = list(r['first12'])
            moved = record['movedFrom']
            if moved:
                assert 4 <= moved <= len(prefix) and r['mask'] == 15
                assert r['possibleMove'] == moved
                prefix.insert(2, prefix.pop(moved - 1))
            for label, spelling in [('correct', 'raw'), ('target', 'rival')]:
                rank = record[label + 'Rank']
                found = next((i for i, (w, py, n, *_) in enumerate(prefix, 1)
                              if w == r[label] and n == len(r['raw']) and plain(py) == r[spelling]), 0)
                assert (rank if rank <= 12 else 0) == found
                assert 0 <= rank <= r['count']
            exact = [w for w, py, n, fix, abbr, fuzzy in prefix[:3]
                     if n == len(r['raw']) and plain(py) == r['raw'] and not (fix or abbr or fuzzy)]
            assert record['exactTop3'] == exact
        assert set(r['base']['exactTop3']) <= set(r['guarded']['exactTop3'])


def stats(rows):
    result = dict(n=len(rows), labelledCorrect=sum(bool(r['correct']) for r in rows),
                  rivalEdge=sum(r['delta'] is not None and 0 <= r['delta'] <= .10 for r in rows),
                  targetText=sum(bool(r['targetTextRank']) for r in rows))
    for mode in ('base', 'plain', 'guarded'):
        block = [r[mode] for r in rows]
        result[mode] = dict(
            moves=sum(bool(z['movedFrom']) for z in block),
            recalled=sum(bool(z['targetRank']) for z in block),
            targetTop3=sum(top3(z['targetRank']) for z in block),
            correctTop3=sum(top3(z['correctRank']) for z in block),
            gains=sum(top3(r[mode]['targetRank']) and not top3(r['base']['targetRank']) for r in rows),
            losses=sum(top3(r['base']['targetRank']) and not top3(r[mode]['targetRank']) for r in rows),
            correctLosses=sum(top3(r['base']['correctRank']) and not top3(r[mode]['correctRank']) for r in rows),
            exactLosses=sum(bool(set(r['base']['exactTop3']) - set(r[mode]['exactTop3'])) for r in rows))
    return result


def replay(row):
    """Exploratory policy. Only use displayed metadata and the first geometric match.
    The held-out spellings are scored after all decisions, never passed to the policy.
    """
    original = row['first12']
    raw = row['raw']
    source = row['possibleMove'] - 1
    def full(c):
        return c[2] == len(raw) and bool(c[1]) and not (c[4] or c[5])
    def repair(c):
        return full(c) and c[3] and plain(c[1]) != raw
    if not (row['mask'] & 1 and 3 <= source < len(original)):
        return original
    if not full(original[0]) or original[0][3] or plain(original[0][1]) != raw:
        return original
    if not repair(original[source]) or any(plain(c[1]) == plain(original[source][1]) for c in original[:3]):
        return original
    slot = next((k for k in (2, 1) if repair(original[k])), None)
    if slot is None:
        return original
    out = list(original)
    displaced = out[slot]
    out[slot] = out.pop(source)
    out.insert(3, displaced)
    assert sorted(map(id, out)) == sorted(map(id, original))
    assert out[0] is original[0] and all(out[k] is original[k] for k in (1, 2) if k != slot)
    return out


def compare(rows):
    moves = []
    for row in rows:
        new = replay(row)
        old = row['first12']
        if new is old:
            continue
        slot = next(k for k in (2, 1) if old[k] is not new[k])
        def scored(c):
            return c[0] == row['target'] and plain(c[1]) == row['rival'] and c[2] == len(row['raw'])
        moves.append(dict(raw=row['raw'], position=row['position'], first=old[0][0],
                          promoted=new[slot][0], originalRank=row['possibleMove'], newRank=slot+1,
                          displaced=old[slot][0], displacedTo=4, originalFourth=old[3][0],
                          gained=scored(new[slot]) and not top3(row['base']['targetRank']),
                          lost=scored(old[slot]) and not any(scored(c) for c in new[:3])))
    return moves


def summarize(rows):
    audit(rows)
    return {str(mask): {pos: stats([r for r in rows if r['mask'] == mask and r['position'] == pos])
                        for pos in ('center','toward','away')} for mask in (15,14,0)}


if __name__ == '__main__':
    report = json.loads(Path(sys.argv[1]).read_text(encoding='utf8'))
    assert report['passed'] and report['complete'] and report['rankingChanged'] is False
    print(json.dumps(dict(summary=summarize(report['cases']), exploratory=compare(report['cases'])), ensure_ascii=False, indent=2))
