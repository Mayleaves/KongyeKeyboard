"""Device-free checks for apply-sample and apply-control result validation."""
import contextlib
import io
import sys
import unittest
from unittest.mock import patch

import run_daily as host


def fixture(enabled=True, version=1):
    rows, windows, cases = [], [], []
    for repeat in range(8):
        for text in ('sj', 'yw', 'jintian', 'shijian'):
            for n in range(1, len(text) + 1):
                rows.append(dict(input=text[:n], revision=len(rows)+1,
                                 startNs=len(rows)*35_000_000, submit=1))
            end = rows[-1]
            end.update(worker=10, prefix=0, matched=True, events=1, firstReady=50,
                       firstPost=75, firstPostHadPending=False, finalApply=4_000_000,
                       primary=3_000_000, complete=5_000_000)
            # Include a coalesced first page with only a finalApply marker.
            if text == 'yw':
                end.update(primary=end['complete'], finalApply=100)
            else:
                end['firstApply'] = 100
            attempts = [[200, 300, 'candidateMeasure']] if enabled and not windows else []
            windows.append(dict(revision=end['revision'], openNs=100, preDrawNs=2_000_000,
                                cpuNs=900_000, stage='firstApply' if 'firstApply' in end else 'finalApply',
                                attempts=attempts))
            cases.append({'pass': repeat, 'input': text, 'end': len(rows), 'flags': 15,
                          'gap': 35, 'clock': False, 'pageHash': 'a'*64})
    probe = dict(version=1, enabled=enabled, finished=True, limit=16,
                 budgetNs=32_000_000, delayNs=1_000_000, windows=windows)
    if version == 2:
        probe.update(version=2, mixed=True, recognizeEnglish=False)
        for window in windows:
            window['sites'] = [['none', '', -1] for _ in window['attempts']]
    response = dict(profilePid=101, profileStartNs=100, profileEntryNs=200,
                    beforeTypingNs=300, firstStrokeStartNs=400, neutral=False,
                    neutralCostMs=0, clockFrames=[], pipelineNs=rows, applyProbe=probe)
    return dict(scenarioSet='apply-sample' if enabled else 'apply-control',
                response=response, physicalUiAuthorized=False, cases=cases,
                correctionFlagsAtStart=15, nativeBatchEnabled=True, statsDataPreserved=True)


def valid(data):
    return host.check_backlog(data, frames=True, warm=True)


class ApplyWindowTests(unittest.TestCase):
    def test_window_coverage(self):
        data = fixture()
        self.assertTrue(valid(data))
        window = data['response']['applyProbe']['windows'][0]
        window['attempts'].append([1_800_000, 2_100_000, 'renderer'])
        self.assertTrue(valid(data))
        window['attempts'].pop(0)
        self.assertFalse(valid(data))  # A boundary race alone is not coverage.
        window['attempts'].clear()
        self.assertFalse(valid(data))

    def test_no_sampling_in_control_or_repeats(self):
        for enabled, index in [(False, 0), (True, 4)]:
            data = fixture(enabled)
            self.assertTrue(valid(data))
            data['response']['applyProbe']['windows'][index]['attempts'].append([500, 700, 'pinyin'])
            self.assertFalse(valid(data))

    def test_identity_and_cleanup(self):
        for key, value in [('enabled', False), ('version', 0), ('finished', False),
                           ('limit', 17), ('delayNs', 0), ('budgetNs', 80_000_000), ('windows', [])]:
            with self.subTest(key=key):
                data = fixture()
                data['response']['applyProbe'][key] = value
                self.assertFalse(valid(data))
        data = fixture()
        data['scenarioSet'] = 'warm-repeat'
        self.assertFalse(valid(data))
        del data['response']['applyProbe']
        self.assertTrue(valid(data))
        data['scenarioSet'] = 'apply-sample'
        self.assertFalse(valid(data))

    def test_wrong_generation_or_stage(self):
        for key, value in [('revision', 1), ('stage', 'finalApply'), ('cpuNs', -1),
                           ('openNs', 99), ('preDrawNs', 90), ('preDrawNs', 3_000_001)]:
            with self.subTest(key=key, value=value):
                data = fixture()
                data['response']['applyProbe']['windows'][0][key] = value
                self.assertFalse(valid(data))
        data = fixture()
        data['response']['applyProbe']['windows'][1]['stage'] = 'firstApply'
        self.assertFalse(valid(data))

    def test_invalid_attempts(self):
        for attempt in ([299, 400, 'ime'], [301, 300, 'ime'], [32_000_100, 32_000_101, 'ime'],
                        [301, 400, 'unknown'], [301, 400], [301, 400, 'ime', 'extra']):
            with self.subTest(attempt=attempt):
                data = fixture()
                data['response']['applyProbe']['windows'][0]['attempts'].append(attempt)
                self.assertFalse(valid(data))
        data = fixture()
        data['response']['applyProbe']['windows'][0]['attempts'] = [[400+i, 401+i, 'ime'] for i in range(17)]
        self.assertFalse(valid(data))

    def test_v2_flags_and_site_coverage(self):
        self.assertTrue(valid(fixture(False, 2)))
        for key in ('mixed', 'recognizeEnglish'):
            data = fixture(version=2)
            probe = data['response']['applyProbe']
            del probe[key]
            self.assertFalse(valid(data))
            probe[key] = 1
            self.assertFalse(valid(data))
        data = fixture(version=2)
        windows = data['response']['applyProbe']['windows']
        self.assertTrue(valid(data))
        del windows[-1]['sites']
        self.assertFalse(valid(data))
        windows[-1]['sites'] = []
        windows[0]['sites'] = []
        self.assertFalse(valid(data))
        windows[-1]['sites'] = [['none', '', -1]]
        self.assertFalse(valid(data))  # Matching global counts cannot repair a mismatched window.

    def test_v2_method_site_schema(self):
        data = fixture(version=2)
        probe = data['response']['applyProbe']
        sites = probe['windows'][0]['sites']
        for site in (['englishLoad', '<init>', -2], ['englishRecognize', 'a-b$_2', 22],
                     ['symbols', 'x'*100, -1], ['none', '', -1]):
            sites[0] = site
            self.assertTrue(valid(data), site)
        for site in (['none', '', 0], ['none', 'X', -3], ['other', 'X', -1],
                     ['none', 'a.b', 3], ['latin', 'X', 2], ['none', '漢', 2], ['none', 'x'*101, 1],
                     ['none', 'a', True], ['none', None, -1], ['none', 'a', -1, 'extra']):
            sites[0] = site
            self.assertFalse(valid(data), site)
        probe['version'] = 1
        self.assertFalse(valid(data))

    def test_english_index_state_and_order(self):
        for mode in sorted(host.LEX_MODES):
            data = fixture('-sample-' in mode, 2)
            data['scenarioSet'] = mode
            response = data['response']
            on = mode.endswith('-on')
            response['applyProbe'].update(mixed=False, recognizeEnglish=on)
            response.update(englishReadyBeforeSecondKey=False,
                            englishReadyAfterFirstWord=on, englishReadyAtEnd=on)
            if '-yw-' in mode:
                self.assertFalse(valid(data))
                swap = {'s':'y', 'sj':'yw', 'y':'s', 'yw':'sj'}
                for case in data['cases']:
                    if case['input'] in swap:
                        case['input'] = swap[case['input']]
                        for row in response['pipelineNs'][case['end']-2:case['end']]:
                            row['input'] = swap[row['input']]
            self.assertTrue(valid(data), mode)
            for key in ('englishReadyBeforeSecondKey', 'englishReadyAfterFirstWord', 'englishReadyAtEnd'):
                with patch.dict(response, {key: not response[key]}):
                    self.assertFalse(valid(data))
            for key in ('mixed', 'recognizeEnglish'):
                with patch.dict(response['applyProbe'], {key: not response['applyProbe'][key]}):
                    self.assertFalse(valid(data))

    def test_lex_guard_requires_real_rank_and_full_commit(self):
        rows = []
        for raw, words in [('fan','反饭凡番'), ('man','满慢蛮漫'), ('can','餐惨参残'),
                           ('github',''), ('chatgpt','')]:
            name = {'github':'GitHub', 'chatgpt':'ChatGPT'}.get(raw, raw)
            page = [dict(word=w, n=len(raw), py=raw, correction=False, inputDisplay=None) for w in words]
            page.append(dict(word=name, n=len(raw), py=None, correction=False, inputDisplay=raw))
            for target in {'fan':['饭',name], 'man':['慢',name], 'can':['餐',name]}.get(raw, [name]):
                rows.append(dict(input=raw, target=target, targetRank=next(i for i,c in enumerate(page,1)
                                 if c['word']==target), englishRank=len(page), committed=target, page=page,
                                 mask=15, mixed=False, recognizeEnglish=True, rawPreserved=True, passed=True,
                                 completeCommit=True, deleted=True, confirmation='candidate' if words else 'space'))
        data = dict(cases=rows, statsDataPreserved=True)
        self.assertTrue(host.check_lex_guards(data))
        for index, changes in ((0, dict(targetRank=1)), (1, dict(englishRank=4)), (2, dict(mixed=True)),
                               (3, dict(mask=3)), (4, dict(rawPreserved=False)), (5, dict(deleted=False)),
                               (6, dict(confirmation='candidate')), (7, dict(committed='Chat'))):
            with patch.dict(rows[index], changes):
                self.assertFalse(host.check_lex_guards(data))
        for change in (dict(n=1), dict(py='man'), dict(correction=True)):
            with patch.dict(rows[0]['page'][1], change):
                self.assertFalse(host.check_lex_guards(data))
        rows.pop()
        self.assertFalse(host.check_lex_guards(data))

    def test_cli_rejects_before_device_access(self):
        for mode in sorted(host.APPLY_MODES | host.LEX_UI):
            self.assertIn(mode, host.PROBE_MODES)
            self.assertNotIn(mode, host.PHONE_SAFE | host.PHONE_UI)
            for args in (['--serial', 'physical-device', '--phone-ui', '--phone-checkpoint'],
                         ['--serial', 'emulator-5554', '--system-trace']):
                with self.subTest(mode=mode, args=args), patch.object(
                    sys, 'argv', ['run_daily.py', '--splits', '--modes', mode] + args
                ), patch.object(host, 'check_corpora', side_effect=AssertionError('CLI guard missed')), \
                        contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as exc:
                    host.main()
                self.assertEqual(exc.exception.code, 2)


if __name__ == '__main__':
    unittest.main()
