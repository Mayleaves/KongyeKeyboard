"""Local checks for emulator-only exact and shared English lookup experiments."""
import contextlib
from copy import deepcopy
import io
import sys
import unittest
from unittest.mock import patch

import run_daily as host


CORRECTED = ['halo', 'held', 'hell', 'helm', 'help', 'hero', 'hello', 'helo']


def parity():
    pages = []
    for raw, target, route in [('fan', 'fan', 'recognize'), ('man', 'man', 'recognize'),
                               ('can', 'can', 'recognize'), ('github', 'GitHub', 'recognize'),
                               ('chatgpt', 'ChatGPT', 'recognize'), ('nihaohello', '你好hello', 'mixed'),
                               ('helo', 'hello', 'correction')]:
        chinese = {'fan': '反饭凡番', 'man': '满慢蛮漫', 'can': '餐惨参残'}.get(raw, '')
        page = [dict(rank=i, word=w, py=raw, n=len(raw), correction=False, inputDisplay=None)
                for i, w in enumerate(chinese, 1)]
        page.append(dict(rank=len(page)+1, word=target, py=None, n=len(raw), correction=False,
                         inputDisplay=raw if route == 'recognize' else None))
        pages.append(dict(input=raw, expected=target, route=route, passed=True, page=page, rank=len(page)))
    return dict(passed=True, assetCount=21212, commonCount=17, brandCount=14, vocabularyCount=21222,
                twoLetterHits=55, twoLetterMisses=621, missCount=97109, productionPages=pages,
                positiveSha256='a'*64, negativeSha256='b'*64)


def shared_parity():
    row = parity()
    corrected = row['productionPages'][-1]
    corrected.update(rank=7, page=[dict(rank=i, word=w, py=None, n=4, correction=False,
                                        inputDisplay=None) for i, w in enumerate(CORRECTED, 1)])
    # The adapter and production probes emit the same targets in different orders.
    adapter = deepcopy(row['productionPages'][::-1])
    for item in adapter:
        if item['route'] == 'mixed':
            item['page'].append(dict(item['page'][0], rank=2, word='拟好hello'))
        for c in item['page']:
            c.update(score='0.0', abbr=False, fuzzy=False, sentence=False, mask=None,
                     hasEntry=False, hasNative=False)
    row.update(adapterPages=adapter, orderedCount=21222, dataBytes=407494, prefixCount=53314,
               nearbyCount=197, candidateCount=498, contractionCount=12, mixedCount=10,
               recognizeCount=41, mismatches=[], mismatchCount=0,
               positiveSha256='f78e7102e15b6224b580934764d919595959c1a8eaaafe9ab3d518a08d2a9a2a',
               negativeSha256='362010c43d18d0a8220321c09238ead998dbe7a67e8715bc459f9660542b61d7',
               orderedSha256='d7431d113d4fddc722f83dccaa4a882cf0f2eaabb98c3237b5299a936e61f189')
    return row


def shared_measure(arm, seed):
    entries = 21222 if arm == 'table' else 0
    sequence = {'git': ('prefix', 'exact', 'correct'), 'helo': ('correct', 'exact', 'prefix')}
    phases = [dict(kind=k, tableEntries=entries)
              for k in sequence.get(seed, ('exact', 'prefix', 'correct'))]
    row = dict(passed=True, arm=arm, seed=seed, cold=True, phases=phases, words=21222,
               arrayBytes=0 if entries else 407494, fullAtEnd=entries, lengthAtEnd=entries,
               exactInput='sj' if seed in ('git', 'helo', 'memory') else seed,
               hit=seed in ('fan', 'github'), prefix=['git', 'github', 'gitlab'],
               correct=CORRECTED.copy(), recognition=True, mixed=False, correction=True)
    if seed == 'memory':
        row['memory'] = [dict(stage=k, javaBytes=1234, nativeBytes=345, pssKb=12)
                         for k in ('before', 'exact', 'prefix', 'correct')]
    else:
        for phase in phases:
            phase.update(wallNs=10, cpuNs=9)
        row.update(processToEntryNs=12, entryToReadyNs=5, warmOps=128, pageOps=4,
                   warm=[dict(hits=80, exactNs=9, prefixNs=8, correctNs=7) for _ in range(7)])
    return row


def fixture(mode):
    if mode == 'lex-verify':
        row = parity()
    elif mode == 'lex-shared-verify':
        row = shared_parity()
    elif mode.startswith('lex-shared-'):
        row = shared_measure(*mode.split('-')[2:])
    else:
        _, arm, seed = mode.split('-')
        row = dict(passed=True, arm=arm, seed=seed, cold=True, fullAfterFirst=arm=='table',
                   fullAtEnd=True, assetBytes=237419, tableWords=21222,
                   bytesAfterFirst=237419 if arm=='bytes' else 0, bytesAtEnd=0,
                   firstHit=seed in ('fan', 'github'), prefix=['git','github','gitlab'],
                   recognition=True, mixed=False, correction=True)
        if seed == 'memory':
            row['memory'] = [dict(stage=s, javaBytes=1234, nativeBytes=345, pssKb=12)
                             for s in ('before','exact','english')]
        else:
            row.update(processToEntryNs=12, entryToReadyNs=5, firstNs=10, firstCpuNs=9,
                       laterNs=8, laterCpuNs=4, warmNs=[5]*7, warmOps=128, warmHits=80)
    return dict(mode=mode, pid=410, statsDataPreserved=True, cases=[row])


class LookupTests(unittest.TestCase):
    def test_mode_matrix_and_device_guard(self):
        old = {'lex-verify'} | {f'lex-{arm}-{seed}' for arm in ('table', 'bytes')
                                for seed in ('sj', 'yw', 'fan', 'github', 'memory')}
        shared = {'lex-shared-verify'} | {f'lex-shared-{arm}-{seed}' for arm in ('table', 'index')
                                          for seed in ('sj', 'yw', 'fan', 'github', 'git', 'helo', 'memory')}
        self.assertEqual(host.LOOKUP_MODES, old | shared)
        for mode in sorted(host.LOOKUP_MODES):
            self.assertTrue(host.check_lookup(fixture(mode), mode), mode)
            self.assertIn(mode, host.LEX_UI & host.DEDICATED_PROBES & host.PROBE_MODES & host.EXTRA_MODES)
            self.assertNotIn(mode, host.BACKLOG_MODES | host.PHONE_UI | host.PHONE_SAFE)
            for serial in ('physical-device', 'emulator-5554'):
                args = ['run_daily.py', '--serial', serial, '--phone-ui', '--splits', '--modes', mode]
                with self.subTest(mode=mode, serial=serial), patch.object(sys, 'argv', args), \
                        patch.object(host, 'check_corpora', side_effect=AssertionError('CLI guard missed')), \
                        contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as exc:
                    host.main()
                self.assertEqual(exc.exception.code, 2)

    def test_wrong_mode_incomplete_or_warm_process(self):
        mode = 'lex-bytes-sj'
        data = fixture(mode)
        for changes in (dict(pid=True), dict(pid=0), dict(mode='lex-table-sj'), dict(cases=[]),
                        dict(cases=data['cases']*2), dict(statsDataPreserved=False)):
            with patch.dict(data, changes):
                self.assertFalse(host.check_lookup(data, mode))
        for key, value in [('arm','table'), ('seed','yw'), ('cold',False), ('fullAfterFirst',True),
                           ('fullAtEnd',False), ('assetBytes',0), ('bytesAfterFirst',0), ('bytesAtEnd',1),
                           ('tableWords',0), ('firstHit',True), ('recognition',False), ('mixed',True),
                           ('prefix',['git']), ('prefix',['github','git']), ('correction',False),
                           ('processToEntryNs',-1), ('entryToReadyNs',False), ('firstNs',0),
                           ('laterCpuNs',0), ('warmNs',[1]*6), ('warmNs',[1]*6+[False]),
                           ('warmHits',79), ('warmOps',127), ('memory',[])]:
            with self.subTest(key=key), patch.dict(data['cases'][0], {key:value}):
                self.assertFalse(host.check_lookup(data, mode))

    def test_memory_snapshots_are_separate_and_ordered(self):
        mode = 'lex-table-memory'
        data = fixture(mode)
        row = data['cases'][0]
        with patch.dict(row, firstNs=10):
            self.assertFalse(host.check_lookup(data, mode))
        for changes in (dict(javaBytes=0), dict(nativeBytes=-1), dict(pssKb=True), dict(stage='english')):
            with patch.dict(row['memory'][1], changes):
                self.assertFalse(host.check_lookup(data, mode))
        row['memory'].pop()
        self.assertFalse(host.check_lookup(data, mode))

    def test_membership_and_production_pages(self):
        mode = 'lex-verify'
        data = fixture(mode)
        row = data['cases'][0]
        for changes in (dict(assetCount=1), dict(vocabularyCount=21500), dict(twoLetterHits=56),
                        dict(missCount=0), dict(positiveSha256='bad'), dict(negativeSha256='a'*64)):
            with patch.dict(row, changes):
                self.assertFalse(host.check_lookup(data, mode))
        pages = row['productionPages']
        for target, changes in [(pages[0], dict(input='man')), (pages[1], dict(rank=2)),
                                (pages[2]['page'][1], dict(py='fan')), (pages[3]['page'][0], dict(word='github')),
                                (pages[4]['page'][0], dict(inputDisplay=None)), (pages[5], dict(route='recognize')),
                                (pages[6]['page'][0], dict(n=5))]:
            with patch.dict(target, changes):
                self.assertFalse(host.check_lookup(data, mode))
        pages.pop()
        self.assertFalse(host.check_lookup(data, mode))


class SharedLookupTests(unittest.TestCase):
    def reject(self, data, target, **changes):
        mode = data['mode']
        for key, value in changes.items():
            with self.subTest(mode=mode, key=key), patch.dict(target, {key: value}):
                self.assertFalse(host.check_lookup(data, mode))

    def test_coverage_and_zero_discrepancies(self):
        data = fixture('lex-shared-verify')
        row = data['cases'][0]
        self.reject(data, row, passed=False, orderedCount=21221, orderedSha256=row['positiveSha256'],
                    positiveSha256='a'*64, negativeSha256='b'*64, missCount=97108,
                    dataBytes=0, prefixCount=53313, nearbyCount=196, candidateCount=496,
                    contractionCount=11, mixedCount=9, recognizeCount=40, mismatchCount=1,
                    mismatches=[dict(route='order', input='3')], adapterPages=None)
        for key in ('orderedSha256', 'prefixCount', 'adapterPages', 'mismatches', 'mismatchCount'):
            with self.subTest(key=key), patch.dict(row):
                del row[key]
                self.assertFalse(host.check_lookup(data, data['mode']))

    def test_both_engines_require_actual_consumption_and_rank(self):
        data = fixture('lex-shared-verify')
        row = data['cases'][0]
        for group in ('productionPages', 'adapterPages'):
            by_input = {p['input']: p for p in row[group]}
            self.reject(data, by_input['github']['page'][0], word='github', inputDisplay=None)
            self.reject(data, by_input['fan']['page'][0], correction=True, py='kan')
            self.reject(data, by_input['nihaohello']['page'][0], n=5, correction=True)
            self.reject(data, by_input['helo']['page'][6], n=3, correction=True)
            self.reject(data, by_input['helo']['page'][0], word='heyo', n=3)
        # The shifted target still clears the minimum three Chinese choices.
        # Only matching the rank by input across both engines catches the change.
        fan = next(p for p in row['adapterPages'] if p['input'] == 'fan')
        fan['page'].pop(3)
        fan['rank'] = fan['page'][-1]['rank'] = 4
        self.assertTrue(host.check_lookup_parity(dict(row, productionPages=row['adapterPages'])))
        self.assertFalse(host.check_lookup(data, data['mode']))

    def test_table_and_index_are_distinct_in_every_phase(self):
        for arm, wrong in [('index', 21222), ('table', 0)]:
            data = fixture(f'lex-shared-{arm}-git')
            row = data['cases'][0]
            self.reject(data, row, arm='bytes', seed='sj', cold=False, exactInput='git', hit=True,
                        words=21221, arrayBytes=1, fullAtEnd=wrong, lengthAtEnd=wrong,
                        recognition=False, mixed=True, correction=False, prefix=['git', 'github'],
                        correct=CORRECTED[::-1], phases=row['phases'][::-1], memory=[])
            for phase in row['phases']:
                self.reject(data, phase, tableEntries=wrong, wallNs=0, cpuNs=False)
                self.reject(data, phase, cpuNs=-1)
            self.reject(data, row['phases'][0], cpuNs=0)
            with patch.dict(row['phases'][1], cpuNs=0):
                self.assertTrue(host.check_lookup(data, data['mode']))

    def test_repeated_batches_require_all_timings_and_positive_counts(self):
        data = fixture('lex-shared-index-helo')
        row = data['cases'][0]
        self.reject(data, row, processToEntryNs=-1, entryToReadyNs=True, warmOps=127,
                    pageOps=3, warm=row['warm'][:-1], phases=row['phases'][:-1])
        self.reject(data, row['warm'][-1], hits=79, exactNs=0, prefixNs=-1, correctNs=True)
        del row['phases'][1]['cpuNs']
        self.assertFalse(host.check_lookup(data, data['mode']))

    def test_memory_keeps_all_four_stages_and_excludes_timing(self):
        data = fixture('lex-shared-table-memory')
        row = data['cases'][0]
        self.reject(data, row, warm=[], processToEntryNs=1, pageOps=4, memory=row['memory'][1:])
        self.reject(data, row['phases'][0], cpuNs=1, wallNs=1)
        self.reject(data, row['memory'][2], stage='correct', javaBytes=False, nativeBytes=0, pssKb=-1)
        del row['memory'][3]['pssKb']
        self.assertFalse(host.check_lookup(data, data['mode']))


if __name__ == '__main__':
    unittest.main()
