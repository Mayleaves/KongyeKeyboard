"""Secondary replay, defined after the 2026-12-18 collection. Not a holdout."""
from pathlib import Path
import json
import sys

from touch_intents import MASKS, POSITIONS, analyze, evaluate, summary, plain


def new_readings(page, n, eligible):
    # Suppress a second promotion of the same full-length spelling even when
    # the visible candidate is a correction. Do not inspect intended text.
    visible = {plain(c[1]) for c in page[:4] if c[2] == n and c[1]}
    return [i for i in eligible if plain(page[i-1][1]) not in visible]


def replay(data):
    original = analyze(data)
    results = {}
    for mask in MASKS:
        for pos in POSITIONS:
            name = f'{mask}-{pos}'
            rows = [r for r in data['cases'] if r['mask'] == mask and r['position'] == pos]
            events = []
            for row in rows:
                allowed = new_readings(row['first48'], len(row['raw']), row['eligibleRanks'])
                events.append(evaluate(dict(row, eligibleRanks=allowed), 48, 4, False))
            assert all(e['before'][i]==e['after'][i] for e in events for i in range(3)
                       if 1 <= e['before'][i] <= 3)
            assert all(plain(e['reading']) not in {plain(c[1]) for c in row['first48'][:4]
                       if c[2]==len(e['raw'])} for row,e in zip(rows,events) if e['moved'])
            if not mask & 1 or pos == 'center':
                assert not any(e['moved'] for e in events)
            results[name] = dict(summary=summary(events), events=[e for e in events if e['moved']],
                                 previous=original['groups'][name]['fourth48']['summary'])
    return results


if __name__ == '__main__':
    print(json.dumps(replay(json.loads(Path(sys.argv[1]).read_text('utf8'))),ensure_ascii=False,indent=2))
