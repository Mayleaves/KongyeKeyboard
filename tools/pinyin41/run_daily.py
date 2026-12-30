"""Build and run one explicit device profile, preserving timestamped evidence for daily QA."""
from pathlib import Path
from datetime import datetime, timezone, timedelta
import argparse
import hashlib
import json
import math
import msvcrt
import re
from statistics import median
import subprocess
import sys
import uuid
import time

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT/'tools'))
from format_candidate_review import format_report
from corpus import check as check_corpora

ADB = Path('D:/Program/Android/Sdk/platform-tools/adb.exe')
BUILD_SHELL = Path('E:/Vibe Coding/Android/Open Android Build Shell.cmd')
TZ = timezone(timedelta(hours=8))
PACKAGE = 'com.kongye.keyboard'
RUNNER = PACKAGE+'.test/'+PACKAGE+'.OfflineResourcesCheck'


UU_SHORT_CODES = {'uuyc', 'uuyuanc', 'uuycheng'}
REQUESTED_PHRASES = {
    'bzhan': 'B站', 'shabuhui': '啥不会', 'sjabuhui': '啥不会',
    'uuyuancheng': 'UU远程', **dict.fromkeys(UU_SHORT_CODES, 'UU远程'),
}


def check_requested_page(row, stage):
    raw = row['input']
    target = REQUESTED_PHRASES.get(raw)
    if not target or row.get('target') != target:
        return False
    # The probe also asks the native abbreviation path for an independent
    # expanded page. The IME never calls that path with abbreviations off.
    page = row[stage]
    rank = row[stage+'Rank']
    hits = [(idx, c) for idx, c in enumerate(page, 1) if c['word'] == target]
    if raw in UU_SHORT_CODES and not row['abbr'] and stage != 'expanded':
        return rank == 0 and not hits
    if raw == 'sjabuhui' and not row['mask'] & 1:
        # The existing full-spelling engine can independently offer the word.
        return True
    if not 1 <= rank <= 2:
        return False
    if target == 'UU远程':
        if len(hits) != 1 or hits[0][0] != rank:
            return False
        c = hits[0][1]
        literal = (all(c.get(k) is None for k in ('py', 'schema', 'raw', 'source'))
                   and c.get('abbr') is (raw in UU_SHORT_CODES))
        native = (c.get('schema') == 'fcitx/pinyin' and c.get('source') == c.get('raw') == raw
                  and c.get('py') == 'U U yuan cheng' and c.get('abbr') is False)
        return c['n'] == len(raw) and c.get('correction') is False and (literal or native)
    return any(idx == rank and c['n'] == len(raw)
               and c.get('py') == (None if raw == 'bzhan' else 'sha bu hui') for idx, c in hits)


LEX_MODES = {f'lex-{group}-{first}-{state}'
             for group in ('control', 'sample') for first in ('sj', 'yw') for state in ('on', 'off')}
LOOKUP_MODES = {'lex-verify'} | {f'lex-{arm}-{seed}' for arm in ('table', 'bytes')
                                 for seed in ('sj', 'yw', 'fan', 'github', 'memory')}
SHARED_LOOKUP_MODES = {'lex-shared-verify'} | {
    f'lex-shared-{arm}-{seed}' for arm in ('table', 'index')
    for seed in ('sj', 'yw', 'fan', 'github', 'git', 'helo', 'memory')}
LOOKUP_MODES.update(SHARED_LOOKUP_MODES)
LEX_UI = LEX_MODES | LOOKUP_MODES | {'lex-guards'}
FLOW_MODES = {'flow-35','flow-50','flow-70','flow-actions'}
DEDICATED_PROBES = LEX_UI | FLOW_MODES
APPLY_MODES = {'apply-sample', 'apply-control'} | LEX_MODES
WARM_MODES = APPLY_MODES | {'layer-record', 'warm-complete', 'warm-neutral', 'warm-repeat'}
BACKLOG_MODES = WARM_MODES | {'live-frame-sample', 'live-frame-reverse', 'live-frame', 'live-backlog'}
APPLY_CATEGORIES = {
    'candidateMeasure', 'candidateLayout', 'candidateOther', 'pinyin', 'compose', 'ime',
    'hostLayout', 'renderer', 'queue', 'observer', 'other',
}
APPLY_DETAILS = {
    'englishLoad', 'englishRecognize', 'englishOther', 'expressions', 'candidatePinyin',
    'symbols', 'unicode', 'preferences', 'io', 'font', 'classLoad', 'none',
}


def valid_apply_site(site):
    if not isinstance(site, list) or len(site) != 3:
        return False
    detail, method, line = site
    if (not isinstance(detail, str) or detail not in APPLY_DETAILS
            or not isinstance(method, str) or type(line) is not int or line < -2):
        return False
    return bool(re.fullmatch(r'[A-Za-z0-9_$<>-]{1,100}', method)) if method else line == -1


def check_lex_guards(data):
    expected = {('fan','饭'), ('man','慢'), ('can','餐'), ('github','GitHub'), ('chatgpt','ChatGPT')}
    expected.update((word, word) for word in ('fan', 'man', 'can'))
    rows = data.get('cases', [])
    if (len(rows) != len(expected) or data.get('statsDataPreserved') is not True
            or {(r.get('input'), r.get('target')) for r in rows} != expected):
        return False
    for row in rows:
        raw, target = row['input'], row['target']
        space = raw in ('github', 'chatgpt')
        page = row.get('page', [])
        at, english = row.get('targetRank'), row.get('englishRank')
        if (not all(type(k) is int and 1 <= k <= len(page) for k in (at, english))
                or row.get('committed') != target or row.get('mask') != 15
                or row.get('mixed') is not False or row.get('recognizeEnglish') is not True
                or row.get('confirmation') != ('space' if space else 'candidate')
                or any(row.get(k) is not True for k in ('passed', 'rawPreserved', 'completeCommit', 'deleted'))):
            return False
        chosen, literal = page[at-1], page[english-1]
        if (chosen['word'] != target or literal['word'] != (target if space else raw)
                or literal['inputDisplay'] != raw or literal['py']
                or any(c['n'] != len(raw) or c['correction'] is not False for c in (chosen, literal))):
            return False
        if space:
            if at != 1 or english != 1:
                return False
        elif ((raw == target and at != english) or (raw != target and chosen['py'] != raw)
              or sum(c['n'] == len(raw) and c['py'] == raw and not c['correction']
                     and any('一' <= ch <= '鿿' for ch in c['word']) for c in page[:english-1]) < 3):
            return False
    return True


def check_lookup_parity(row):
    """Check exhaustive membership coverage separately from the seven real engine pages."""
    counts = ('assetCount', 'commonCount', 'brandCount', 'vocabularyCount',
              'twoLetterHits', 'twoLetterMisses', 'missCount')
    if not all(type(row.get(k)) is int and row[k] > 0 for k in counts):
        return False
    signatures = [row.get(k) for k in ('positiveSha256', 'negativeSha256')]
    if (not all(isinstance(s, str) and re.fullmatch('[a-f0-9]{64}', s) for s in signatures)
            or signatures[0] == signatures[1]):
        return False
    source = (ROOT/'app/src/main/assets/glide-english.tsv').read_bytes().splitlines()
    if (row['assetCount'] != len(source) or row['missCount'] <= len(source)
            or not len(source) < row['vocabularyCount'] <= sum(row[k] for k in counts[:3])
            or row['twoLetterHits'] + row['twoLetterMisses'] != 26**2
            or row['twoLetterHits'] < sum(line[2:3] == b'\t' for line in source)):
        return False
    expected = {'fan': ('recognize', 'fan'), 'man': ('recognize', 'man'), 'can': ('recognize', 'can'),
                'github': ('recognize', 'GitHub'), 'chatgpt': ('recognize', 'ChatGPT'),
                'nihaohello': ('mixed', '你好hello'), 'helo': ('correction', 'hello')}
    pages = row.get('productionPages')
    if not isinstance(pages, list) or len(pages) != len(expected):
        return False
    for item in pages:
        if not isinstance(item, dict) or item.get('passed') is not True:
            return False
        raw, route = item.get('input'), item.get('route')
        if not isinstance(raw, str) or expected.pop(raw, None) != (route, item.get('expected')):
            return False
        page, rank = item.get('page'), item.get('rank')
        if (not isinstance(page, list) or type(rank) is not int or not 1 <= rank <= len(page)
                or not all(isinstance(c, dict) and type(c.get('rank')) is int and c['rank'] == i
                           for i, c in enumerate(page, 1))):
            return False
        selected = page[rank-1]
        if (selected.get('word') != item['expected'] or selected.get('n') != len(raw)
                or (route == 'mixed' and rank != 1)):
            return False
        if route == 'recognize':
            if (selected.get('inputDisplay') != raw or selected.get('py')
                    or selected.get('correction') is not False):
                return False
            if raw == item['expected']:
                if rank < 4 or not all(c.get('n') == len(raw) and c.get('py') == raw
                        and c.get('correction') is False and isinstance(c.get('word'), str)
                        and any('一' <= ch <= '鿿' for ch in c['word']) for c in page[:3]):
                    return False
            elif rank != 1:
                return False
    return True


# Pin the input corpus and ordering for this paired experiment. An asset or
# fixture change needs a fresh reference run before accepting new timings.
SHARED_REFERENCE = {
    'assetCount': 21212, 'commonCount': 17, 'brandCount': 14, 'vocabularyCount': 21222,
    'twoLetterHits': 55, 'twoLetterMisses': 621, 'missCount': 97109, 'orderedCount': 21222,
    'positiveSha256': 'f78e7102e15b6224b580934764d919595959c1a8eaaafe9ab3d518a08d2a9a2a',
    'negativeSha256': '362010c43d18d0a8220321c09238ead998dbe7a67e8715bc459f9660542b61d7',
    'orderedSha256': 'd7431d113d4fddc722f83dccaa4a882cf0f2eaabb98c3237b5299a936e61f189',
    'dataBytes': 407494, 'prefixCount': 53314, 'nearbyCount': 197, 'candidateCount': 498,
    'contractionCount': 12, 'mixedCount': 10, 'recognizeCount': 41, 'mismatchCount': 0,
}
SHARED_CORRECT = ['halo', 'held', 'hell', 'helm', 'help', 'hero', 'hello', 'helo']


def check_shared_parity(row):
    if (any(type(row.get(k)) is not type(v) or row[k] != v for k, v in SHARED_REFERENCE.items())
            or row.get('mismatches') != []):
        return False
    # The seven examples arrive in different orders. The mixed case also
    # has a larger synthetic base page on the adapter side.
    ranks = []
    for key in ('productionPages', 'adapterPages'):
        pages = row.get(key)
        if not check_lookup_parity({**row, 'productionPages': pages}):
            return False
        ranks.append({item['input']: item['rank'] for item in pages})
        for item in pages:
            page = item['page']
            selected = page[item['rank'] - 1]
            if type(selected.get('n')) is not int or selected.get('correction') is not False:
                return False
            if item['input'] == 'helo' and (
                    [c.get('word') for c in page] != SHARED_CORRECT
                    or any(type(c.get('n')) is not int or c['n'] != 4 for c in page)):
                return False
    return ranks[0] == ranks[1]


def check_shared_measurement(row, mode):
    _, _, arm, seed = mode.split('-')
    raw = 'sj' if seed in ('git', 'helo', 'memory') else seed
    order = {'git': ('prefix', 'exact', 'correct'), 'helo': ('correct', 'exact', 'prefix')
             }.get(seed, ('exact', 'prefix', 'correct'))
    words = SHARED_REFERENCE['vocabularyCount']
    retained = words if arm == 'table' else 0
    expected = dict(arm=arm, seed=seed, cold=True, exactInput=raw, hit=raw in ('fan', 'github'),
                    recognition=True, correction=True, mixed=False, words=words,
                    fullAtEnd=retained, lengthAtEnd=retained,
                    arrayBytes=SHARED_REFERENCE['dataBytes'] if arm == 'index' else 0,
                    prefix=['git', 'github', 'gitlab'], correct=SHARED_CORRECT)
    phases = row.get('phases')
    memory = seed == 'memory'
    if (any(type(row.get(k)) is not type(v) or row[k] != v for k, v in expected.items())
            or not isinstance(phases, list) or len(phases) != len(order)):
        return False

    def positive(item, keys):
        return all(type(item.get(k)) is int and item[k] > 0 for k in keys)

    for phase, kind in zip(phases, order):
        if (not isinstance(phase, dict) or phase.get('kind') != kind
                or type(phase.get('tableEntries')) is not int or phase['tableEntries'] != retained):
            return False
        if memory:
            if 'wallNs' in phase or 'cpuNs' in phase:
                return False
        # A short follow-up may finish between thread CPU clock ticks. Keep
        # that raw zero as unresolved, never treat it as zero work.
        elif (not positive(phase, ('wallNs',)) or type(phase.get('cpuNs')) is not int
              or phase['cpuNs'] < 0 or (kind == order[0] and phase['cpuNs'] == 0)):
            return False
    startup = ('processToEntryNs', 'entryToReadyNs')
    if memory:
        samples = row.get('memory')
        return (not any(k in row for k in startup + ('warmOps', 'pageOps', 'warm'))
                and isinstance(samples, list) and len(samples) == 4
                and all(isinstance(s, dict) and s.get('stage') == stage
                        and positive(s, ('javaBytes', 'nativeBytes', 'pssKb'))
                        for s, stage in zip(samples, ('before', *order))))
    rounds = row.get('warm')
    return ('memory' not in row and all(type(row.get(k)) is int and row[k] >= 0 for k in startup)
            and type(row.get('warmOps')) is int and row['warmOps'] == 128
            and type(row.get('pageOps')) is int and row['pageOps'] == 4
            and isinstance(rounds, list) and len(rounds) == 7
            and all(isinstance(r, dict) and type(r.get('hits')) is int and r['hits'] == 80
                    and positive(r, ('exactNs', 'prefixNs', 'correctNs')) for r in rounds))


def check_lookup(data, mode):
    """Keep cold exact lookup, the subsequent English path and memory runs distinct."""
    rows = data.get('cases')
    if (mode not in LOOKUP_MODES or data.get('mode') != mode or type(data.get('pid')) is not int
            or data['pid'] <= 0 or data.get('statsDataPreserved') is not True
            or not isinstance(rows, list) or len(rows) != 1 or not isinstance(rows[0], dict)
            or rows[0].get('passed') is not True):
        return False
    row = rows[0]
    if mode in SHARED_LOOKUP_MODES:
        return check_shared_parity(row) if mode == 'lex-shared-verify' else check_shared_measurement(row, mode)
    if mode == 'lex-verify':
        return check_lookup_parity(row)

    _, arm, seed = mode.split('-')
    asset_bytes = (ROOT/'app/src/main/assets/glide-english.tsv').stat().st_size
    prefix = row.get('prefix')
    if (row.get('arm') != arm or row.get('seed') != seed or row.get('cold') is not True
            or row.get('recognition') is not True or row.get('mixed') is not False
            or row.get('correction') is not True or row.get('firstHit') is not (seed in ('fan', 'github'))
            or row.get('fullAfterFirst') is not (arm == 'table') or row.get('fullAtEnd') is not True
            or any(type(row.get(k)) is not int for k in ('tableWords', 'assetBytes', 'bytesAfterFirst', 'bytesAtEnd'))
            or row['tableWords'] <= 0 or row['assetBytes'] != asset_bytes or row['bytesAtEnd'] != 0
            or row['bytesAfterFirst'] != (asset_bytes if arm == 'bytes' else 0)
            or not isinstance(prefix, list) or not prefix or prefix[0] != 'git' or 'github' not in prefix
            or not all(isinstance(w, str) and w.startswith('git') for w in prefix)
            or len(set(prefix)) != len(prefix)):
        return False
    startup = ('processToEntryNs', 'entryToReadyNs')
    phases = ('firstNs', 'firstCpuNs', 'laterNs', 'laterCpuNs')
    if seed == 'memory':
        snapshots = row.get('memory')
        return (not any(k in row for k in startup + phases + ('warmNs', 'warmOps', 'warmHits'))
                and isinstance(snapshots, list) and len(snapshots) == 3
                and all(isinstance(s, dict) and s.get('stage') == stage and
                        all(type(s.get(k)) is int and s[k] > 0 for k in ('javaBytes', 'nativeBytes', 'pssKb'))
                        for s, stage in zip(snapshots, ('before', 'exact', 'english'))))
    warm = row.get('warmNs')
    return ('memory' not in row and all(type(row.get(k)) is int and row[k] >= 0 for k in startup)
            and all(type(row.get(k)) is int and row[k] > 0 for k in phases)
            and isinstance(warm, list) and len(warm) == 7 and all(type(t) is int and t > 0 for t in warm)
            and type(row.get('warmOps')) is int and row['warmOps'] == 128
            and type(row.get('warmHits')) is int and row['warmHits'] == 80)


def check_apply_windows(data):
    """Validate the first actual apply through preDraw for each completed input."""
    response = data['response']
    probe = response.get('applyProbe')
    mode = data['scenarioSet']
    enabled = mode == 'apply-sample' or (mode in LEX_MODES and mode.startswith('lex-sample-'))
    if (not isinstance(probe, dict) or probe.get('enabled') is not enabled
            or probe.get('finished') is not True or type(response.get('profilePid')) is not int
            or response.get('neutral') is not False or 'neutralFrame' in response or 'layerSpans' in response):
        return False
    version = probe.get('version')
    if type(version) is not int or version not in (1, 2):
        return False
    if version == 2 and any(type(probe.get(k)) is not bool for k in ('mixed', 'recognizeEnglish')):
        return False
    if version == 1 and ('mixed' in probe or 'recognizeEnglish' in probe):
        return False
    if mode in LEX_MODES:
        recognize = mode.endswith('-on')
        if (version != 2 or probe.get('mixed') is not False or probe.get('recognizeEnglish') is not recognize
                or response.get('englishReadyBeforeSecondKey') is not False
                or response.get('englishReadyAfterFirstWord') is not recognize
                or response.get('englishReadyAtEnd') is not recognize):
            return False
    for key, expected in (('limit', 16), ('budgetNs', 32_000_000), ('delayNs', 1_000_000)):
        if type(probe.get(key)) is not int or probe[key] != expected:
            return False
    windows = probe.get('windows')
    if not isinstance(windows, list) or len(windows) != len(data['cases']):
        return False
    contained = 0
    for case, window in zip(data['cases'], windows):
        end = response['pipelineNs'][case['end'] - 1]
        # The scheduled final frame can replace the first batch before it runs.
        stage = 'firstApply' if 'firstApply' in end else 'finalApply'
        if (not isinstance(window, dict) or window.get('stage') != stage
                or any(type(window.get(k)) is not int for k in ('revision', 'openNs', 'preDrawNs', 'cpuNs'))
                or not window['revision'] == end['revision'] > 0 or window['cpuNs'] < 0
                or not 0 < window['openNs'] == end[stage] <= window['preDrawNs'] <= end['primary'] <= end['complete']
                or not end[stage] <= end['finalApply'] <= end['complete']):
            return False
        attempts = window.get('attempts')
        if (not isinstance(attempts, list) or len(attempts) > probe['limit']
                or (attempts and (not enabled or case['pass'] != 0))):
            return False
        if version == 2:
            sites = window.get('sites')
            if (not isinstance(sites, list) or len(sites) != len(attempts)
                    or not all(valid_apply_site(site) for site in sites)):
                return False
        elif 'sites' in window:
            return False
        previous = window['openNs']
        for attempt in attempts:
            if not isinstance(attempt, list) or len(attempt) != 3:
                return False
            begin, finish, category = attempt
            if (type(begin) is not int or type(finish) is not int or not previous <= begin <= finish
                    or begin >= window['openNs'] + probe['budgetNs']
                    or not isinstance(category, str) or category not in APPLY_CATEGORIES):
                return False
            previous = finish
            # A concurrent read can straddle preDraw. Keep it for overhead accounting,
            # but never use it as evidence of what ran inside the window.
            if finish <= window['preDrawNs']:
                contained += 1
    return not enabled or contained > 0


def check_backlog(data, frames=False, reverse=False, sample=False, warm=False):
    """Keep skipped workers and cancelled callbacks in the denominator."""
    texts = ('sj yw jintian shijian' if frames else 'sj yw shyju wtkl wutangkl laos jintian jitnian tingbuchuali tingbuchulai').split()
    if data.get('scenarioSet') in LEX_MODES and '-yw-' in data['scenarioSet']:
        texts[:2] = ['yw', 'sj']
    gaps = [35]*(8 if warm else 16) if frames else [g for g in (35,16,70,0,0,70,16,35) for _ in range(2)]
    cases = data.get('cases', [])
    rows = data.get('response', {}).get('pipelineNs', [])
    if len(cases) != len(gaps)*len(texts) or len(rows) != len(gaps)*sum(map(len,texts)):
        return False
    cursor = 0
    for index, case in enumerate(cases):
        run, pos = divmod(index, len(texts))
        text = texts[pos if run < 8 else -1-pos]
        group = rows[cursor:cursor+len(text)]
        cursor += len(text)
        flags = 15 if warm or (run%2==0)==(run<8) else 0
        expected=dict(input=text,gap=gaps[run],end=cursor,flags=flags,**{'pass':run})
        if frames:expected['clock']=False if warm else ((run//2%2==0) if run<8 else (run//2%2!=0)) != reverse
        if warm:
            if not re.fullmatch('[a-f0-9]{64}',case.get('pageHash','')):return False
            expected['pageHash']=case['pageHash']
        if case != expected:
            return False
        for n, row in enumerate(group,1):
            if row['input'] != text[:n] or ('worker' in row) != ('prefix' in row):
                return False
            if 'worker' in row and not -1 <= row['prefix'] <= n:
                return False
            if 'firstReady' in row and (row.get('matched') is not True or 'worker' not in row or row.get('events',-1)<0):
                return False
        end = group[-1]
        if not (end.get('firstReady',0) > 0 and end.get('finalApply',0) > 0 and
                0 < end['primary'] <= end['complete']):
            return False
    if frames:
        clocks={row['revision']:case['clock'] for case in cases
                for row in rows[case['end']-len(case['input']):case['end']]}
        samples=data['response'].get('clockFrames',[])
        if (not samples and not warm) or any(len(v)!=4 or not clocks.get(v[2]) or v[3] not in (0,1) for v in samples):
            return False
        if any(a[0]>b[0] for a,b in zip(samples,samples[1:])):return False
        if any(not isinstance(row.get(stage+'HadPending'),bool) for row in rows
               for stage in ('firstPost','finalPost') if stage in row):return False
    if sample and (data['response'].get('samplerMs')!=4 or any(
            not isinstance(row.get('postApplySamples'),dict) or any(
                k not in {'CandidateBar','PinyinTab','measure','layout','graphics','IME','queue','other'} or not isinstance(v,int) or v<1
                for k,v in row['postApplySamples'].items()) for row in rows)):return False
    if warm:
        response=data['response']
        if not (response.get('profilePid',0)>0 and response['profileStartNs']<=response['profileEntryNs']
                <=response['beforeTypingNs']<=response['firstStrokeStartNs'] and response['neutralCostMs']>=0
                and response['neutral']==(data['scenarioSet'] in {'warm-complete','warm-neutral'}) and not samples):
            return False
    if data['scenarioSet']=='layer-record':
        spans=data['response'].get('layerSpans',[])
        if (not spans or data['response'].get('layersRestored') is not True
            or data['response'].get('layerRecording')!='test-wrapper-rerecord-v2' or any(
            len(v)!=7 or v[0] not in ('candidate','pinyin') or v[1] not in ('measure','draw')
            or v[2]<0 or v[4]<v[3] or min(v[5:])<0 for v in spans)
            or {(v[0],v[1]) for v in spans}!={('candidate','measure'),('candidate','draw'),('pinyin','measure'),('pinyin','draw')}):
            return False
        # Parent display-list reuse produced only revision-0 candidate events in
        # the first experiment. A generic nonempty list cannot prove coverage.
        base=data['response']['firstStrokeStartNs']
        for case in cases:
            end=rows[case['end']-1]
            for label in ('candidate','pinyin'):
                if not any(v[0]==label and v[1]=='draw' and v[2]==end['revision']
                           and v[3]>=base+end['startNs']+end['finalApply']
                           and min(v[5:])>0 for v in spans):
                    return False
    if data['scenarioSet']=='warm-complete':
        m=data['response'].get('neutralFrame',{})
        if not (m.get('vsyncNs',0)==data['response'].get('neutralVsyncNs',-1)>0
                and m.get('totalNs',0)>0 and m.get('callbackNs',0)<=data['response']['beforeTypingNs']):
            return False
    if data['scenarioSet'] in APPLY_MODES:
        if not (frames and warm and not sample and not reverse and check_apply_windows(data)):
            return False
    else:
        if 'applyProbe' in data['response']:
            return False
        expected_mode = (('layer-record' if response.get('layerSpans') else 'warm-complete' if response.get('neutralFrame')
                          else 'warm-neutral' if response.get('neutral') else 'warm-repeat') if warm
                         else ('live-frame-sample' if sample else 'live-frame-reverse' if reverse else 'live-frame')
                         if frames else 'live-backlog')
        if data['scenarioSet'] != expected_mode:
            return False
    return (data['physicalUiAuthorized'] is False
            and data['correctionFlagsAtStart']==15 and data['nativeBatchEnabled'] is True
            and data['statsDataPreserved'] is True and rows[0]['startNs']==0
            and all(a['revision'] < b['revision'] and a['startNs'] < b['startNs']
                    for a,b in zip(rows,rows[1:])))


def verify_system_trace(path,data):
    """Match the trace to all submitted generations and every completed case."""
    marks={}
    header=[]
    with path.open(encoding='utf8',errors='replace') as stream:
        for line in stream:
            if len(header)<12:header.append(line)
            m=re.search(r'B\|(\d+)\|KQ/(\d+)/([A-Za-z]+)',line)
            if m:
                pid,revision,stage=m.groups()
                marks.setdefault(stage,set()).add((int(pid),int(revision)))
    rows=data.get('response',{}).get('pipelineNs',[])
    expected={row['revision'] for row in rows}
    submit=marks.get('submit',set())
    pids={pid for pid,_ in submit}
    counts=re.search(r'entries-in-buffer/entries-written:\s*(\d+)/(\d+)',''.join(header))
    if (not rows or len(pids)!=1 or not counts or counts[1]!=counts[2]
            or {r for _,r in submit}!=expected):
        raise ValueError('Incomplete or mismatched system trace')
    pid=next(iter(pids))
    if data.get('response',{}).get('profilePid',pid)!=pid:
        raise ValueError('System trace process differs from warm profile')
    last={rows[case['end']-1]['revision'] for case in data['cases']}
    for stage in ('finalApply','finalDraw'):
        if not {(pid,r) for r in last} <= marks.get(stage,set()):
            raise ValueError('Trace misses completed '+stage)
    return {'pid':pid,'matchedGenerations':len(expected),'matchedFinalCases':len(last),
            'bufferEntries':int(counts[1]),'entriesWritten':int(counts[2])}


def query_stages(rows):
    """Matched timestamps only. A superseded query may never run or reach a frame."""
    result={}
    for name,start,end in (
            ('queue','submit','worker'),('firstEngine','worker','firstReady'),
            ('firstFilter','firstReady','firstPost'),('firstFrame','firstPost','firstApply'),
            ('firstUi','firstApply','primary'),('allEngine','worker','finalReady'),
            ('finalFilter','finalReady','finalPost'),('finalFrame','finalPost','finalApply'),
            ('finalUi','finalApply','complete')):
        times=sorted((r[end]-r[start])/1e6 for r in rows if start in r and r.get(end,0)>0)
        if times:
            if times[0]<0:
                raise ValueError('Out-of-order query stage: '+name)
            result[name]=dict(n=len(times),p50Ms=median(times),
                              p95Ms=times[math.ceil(len(times)*.95)-1],maxMs=times[-1])
    return result

# Learning/UI suites use isolated fixtures or restore backups, but should be run
# against a dedicated emulator rather than interrupting a person's phone.
EXTRA_MODES = {'pinyin-adversarial', 'pinyin-400', 'umlaut-display', 'fuzzy-switches', 'correction-switches', 'correction-matrix', 'learning-400', 'lexicon-daily',
               'pinyin-live-400', 'floating-layout-400', 'floating-layout-live-400',
               'layout-400', 'orientation-keyboard', 'settings-preview', 'settings-navigation', 'keyboard-panels', 'punctuation-flicks',
               'landscape-editor', 'sink-editor', 'composition', 'phone-smoke','phone-fast-typing','phone-fast-typing-warm',
               'typing-stats', 'stats-report-ui', 'input-coverage', 'candidate-pinyin-selection', 'candidate-mode', 'partial-delete', 'handwriting-touch','handwriting-punctuation','handwriting-symbols','touch-recognition','fast-typing','fast-typing-warm','clip-suggestion','live-240'}
EXTRA_MODES.add('floating-edit')
INITIAL_MODES={'initial-burst','initial-pairs','initial-order'}
EXTRA_MODES.update(INITIAL_MODES)
UPDATE_MODES = {'app-update', 'update-dialog'}
EXTRA_MODES.update(UPDATE_MODES)
EXTRA_MODES.add('split-gap')
EXTRA_MODES.update({'intent-engine','first-restore','primary-prefix'})
EXTRA_MODES.add('note-delete')
EXTRA_MODES.add('engine-startup')
EXTRA_MODES.add('candidate-latency')
EXTRA_MODES.update({'candidate-strip','short-exact','short-exact-probe','short-exact-ui','number-symbols','number-symbols-ui','syllable-first-ui','syllable-first','syllable-probe','requested-phrases-ui','daily-phrases-ui','phrase-coverage-ui','phrase-coverage','phrase-coverage-probe','daily-phrases','daily-phrases-probe'})
EXTRA_MODES.add('parallel-sentence')
EXTRA_MODES.add('repair-order')
EXTRA_MODES.add('repair-reuse')
EXTRA_MODES.add('repair-ranking')
EXTRA_MODES.add('low-frequency-repair')
EXTRA_MODES.add('repair-homophones')
EXTRA_MODES.add('secondary-ranking-probe')
EXTRA_MODES.add('fan-candidates')
EXTRA_MODES.add('reported-input')
EXTRA_MODES.add('english-priority')
EXTRA_MODES.add('swap-preview')
EXTRA_MODES.add('repair-coverage-probe')
EXTRA_MODES.update({'reported-coverage-probe','requested-phrases-probe','requested-phrases-ui'})
EXTRA_MODES.add('sentence-coverage-probe')
EXTRA_MODES.update({'guarded-swap','sentence-swap-ui','verified-swap-priority','swap-priority-ui','phone-reported-slips-ui','compound-swap','compound-swap-ui','candidate-quality-probe','candidate-quality','candidate-quality-ui','candidate-quality-profile','colloquial-probe','complete-sentence','complete-sentence-profile','complete-sentence-ui','umlaut-alias-ui','umlaut-alias','umlaut-coverage-probe','retained-exact-ui','retained-exact','retained-compound-ui','retained-compound','retained-compound-probe','first-batch-probe','repeated-slip-probe','repeated-slip','repeated-slip-ui'})
EXTRA_MODES.update({'reported-slips-ui','floating-spelling-edge','single-edit-priority'})
EXTRA_MODES.add('spelling-generation-probe')
EXTRA_MODES.add('repair-backfill')
EXTRA_MODES.add('repair-backfill-ui')
EXTRA_MODES.add('english-priority-ui')
EXTRA_MODES.add('fuzzy-switches-no-homophones')
HOMOPHONE_UI_MODES={'phone-fast-typing-warm-homophones-off-a','phone-fast-typing-warm-homophones-on-b','phone-fast-typing-warm-homophones-on-c','phone-fast-typing-warm-homophones-off-d'}
HOMOPHONE_UI_MODES.update({'phone-fast-typing-warm-homophones-short-off-a','phone-fast-typing-warm-homophones-short-on-b','phone-fast-typing-warm-homophones-short-on-c','phone-fast-typing-warm-homophones-short-off-d'})
EXTRA_MODES.update(HOMOPHONE_UI_MODES)
EXTRA_MODES.add('handwriting-rotation')
EXTRA_MODES.add('handwriting-resize')
EXTRA_MODES.add('handwriting-components')
EXTRA_MODES.add('rare-handwriting')
EXTRA_MODES.add('native-prefix')
EXTRA_MODES.add('startup-commit')
EXTRA_MODES.add('sms-priority')
EXTRA_MODES.add('sms-freshness')
SMS_SOURCE_MODES={'sms-source','sms-source-locked','sms-resume-guards'}
EXTRA_MODES.update(SMS_SOURCE_MODES)
TOUCH_PAIR_COUNTS={'touch-pairs':252,'touch-pairs-check':216,'touch-intents':216}
LIVE_TOUCH_MODES={'touch-ime'}|set(TOUCH_PAIR_COUNTS)
SHADOW_MODES={'touch-shadow'}|LIVE_TOUCH_MODES
PROBE_MODES=SHADOW_MODES|BACKLOG_MODES|DEDICATED_PROBES|{'keyboard-response','repair-response','tap-refresh','tap-prefix'}
EXTRA_MODES.update(PROBE_MODES)
EXTRA_MODES.add('bundled-batch')
EXTRA_MODES.update({'startup-readiness','startup-fallback'})
EXTRA_MODES.add('abbreviation-selection')
EXTRA_MODES.add('fast-spelling-ui')
EXTRA_MODES.add('phonetic-prefix')
EXTRA_MODES.add('fast-sequence')
EXTRA_MODES.add('composition-boundaries')
EXTRA_MODES.add('composition-lifecycle')
EXTRA_MODES.add('composition-restart')
EXTRA_MODES.add('phone-smoke-landscape')
EXTRA_MODES.update({'phone-edit','phone-edit-landscape'})
PHONE_SAFE = {'pinyin-adversarial', 'pinyin-400', 'correction-switches', 'layout-400','floating-edit','landscape-editor','note-delete'}
PHONE_SAFE.add('handwriting-resize')
PERSONAL_PROVENANCE_MODES={f'personal-provenance-{action}-{kind}' for action in ['import','clear'] for kind in ['only','fixed','override']}|{'personal-provenance-fixed-reload'}
EXTRA_MODES.update(PERSONAL_PROVENANCE_MODES)
PHONE_UI = {'phone-smoke','phone-smoke-landscape','phone-fast-typing','phone-fast-typing-warm','phone-edit','phone-edit-landscape'}
PHONE_UI.add('abbreviation-selection')
PHONE_UI.add('fast-spelling-ui')
PHONE_UI.add('phonetic-prefix')
PHONE_UI.add('fast-sequence')
PHONE_UI.add('composition-restart')
PHONE_UI.add('startup-commit')
PHONE_UI.add('sms-priority')
PHONE_UI.add('bundled-batch')
PHONE_UI.add('parallel-sentence')
PHONE_UI.add('repair-order')
PHONE_UI.add('repair-reuse')
PHONE_UI.add('repair-ranking')
PHONE_UI.add('low-frequency-repair')
PHONE_UI.add('repair-homophones')
PHONE_UI.add('reported-input')
PHONE_UI.add('english-priority')
PHONE_UI.add('swap-preview')
PHONE_UI.add('repair-backfill')
PHONE_UI.add('repair-backfill-ui')
PHONE_UI.update({'reported-slips-ui','single-edit-priority','guarded-swap','sentence-swap-ui','verified-swap-priority','swap-priority-ui','phone-reported-slips-ui','compound-swap','compound-swap-ui','candidate-quality-probe','candidate-quality','candidate-quality-ui','candidate-quality-profile','colloquial-probe','complete-sentence','complete-sentence-profile','complete-sentence-ui','umlaut-alias-ui','umlaut-alias','umlaut-coverage-probe','retained-exact-ui','retained-exact','retained-compound-ui','retained-compound','retained-compound-probe','first-batch-probe','repeated-slip-probe','repeated-slip','repeated-slip-ui'})
PHONE_UI.add('english-priority-ui')
PHONE_UI.add('sentence-coverage-probe')
PHONE_UI.update(HOMOPHONE_UI_MODES)
PHONE_UI.add('candidate-latency')
PHONE_UI.update({'candidate-strip','short-exact','syllable-first','phrase-coverage','daily-phrases','number-symbols'})
PHONE_UI.add('handwriting-rotation')
PHONE_UI.add('split-gap')
PHONE_UI.update({'intent-engine','first-restore','primary-prefix'})


def digest(p):
    with p.open('rb') as f: return hashlib.file_digest(f, 'sha256').hexdigest()


def percentile(values, q):
    if not values: return None
    ordered = sorted(values)
    return ordered[max(0, math.ceil(q*len(ordered))-1)]


def execute(args, log, timeout=360):
    with log.open('w', encoding='utf8') as f:
        process = subprocess.run([str(a) for a in args], cwd=ROOT, stdout=f, stderr=subprocess.STDOUT,
                                 encoding='utf8', errors='replace', timeout=timeout)
    return process.returncode, log.read_text(encoding='utf8', errors='replace')


def success(code, text):
    return code == 0 and 'INSTRUMENTATION_CODE: -1' in text and not re.search(
        r'(?m)^FAILED:|^FAILURES|INSTRUMENTATION_FAILED|Process crashed', text)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--serial', required=True)
    p.add_argument('--splits', nargs='*', choices=['train','validation','test'], default=['validation'])
    p.add_argument('--modes', nargs='*', choices=sorted(EXTRA_MODES), default=['pinyin-adversarial','pinyin-400'])
    p.add_argument('--build', action='store_true')
    p.add_argument('--install', action='store_true')
    p.add_argument('--record-flow', action='store_true', help='Record synthetic flow probes on the dedicated emulator')
    p.add_argument('--system-trace',action='store_true',help='Dedicated emulator frame modes only; capture atrace until cleanup')
    p.add_argument('--phone-checkpoint',action='store_true',help='Durably checkpoint current phone settings before testing or APK installation and restore after the run')
    p.add_argument('--phone-ui',action='store_true',help='Use only after explicit user authorization; enables confined phone UI tests')
    p.add_argument('--require-native-batch',action='store_true',help='Require real batch hits in fast-typing profiles')
    args = p.parse_args()
    if args.record_flow and (not args.modes or args.splits or not set(args.modes) <= FLOW_MODES or
                             len(args.modes) != len(set(args.modes))):
        p.error('Recording requires distinct flow probes only, with --splits and no corpus')
    if args.system_trace and (not re.fullmatch(r'emulator-\d+',args.serial) or args.phone_ui or args.splits
            or len(args.modes)!=1 or args.modes[0] not in {'layer-record','warm-complete','warm-neutral','warm-repeat','live-frame','live-frame-reverse'}):
        p.error('System trace requires one frame mode on the dedicated emulator, no corpus')

    if INITIAL_MODES.intersection(args.modes) and (not re.fullmatch(r'emulator-\d+', args.serial) or args.phone_ui):
        p.error('Initial replay experiment requires the dedicated emulator')
    if {'handwriting-components','rare-handwriting'}.intersection(args.modes) and (not re.fullmatch(r'emulator-\d+', args.serial) or args.phone_ui):
        p.error('Handwriting model fixtures require the dedicated emulator')
    if UPDATE_MODES.intersection(args.modes) and (not re.fullmatch(r'emulator-\d+', args.serial) or args.phone_ui):
        p.error('Updater fixtures require the dedicated emulator')
    if {'intent-engine','first-restore','primary-prefix','english-priority','swap-preview'}.intersection(args.modes) and not re.fullmatch(r'emulator-\d+',args.serial) and not (args.phone_ui and args.phone_checkpoint):
        p.error('Engine intent checks require the private physical-device checkpoint')
    if 'split-gap' in args.modes and not re.fullmatch(r'emulator-\d+',args.serial) and not (args.phone_ui and args.phone_checkpoint):
        p.error('Split geometry checks require the private physical-device checkpoint')
    if {'candidate-strip','short-exact','syllable-first','phrase-coverage','daily-phrases','number-symbols'}.intersection(args.modes) and not re.fullmatch(r'emulator-\d+',args.serial) and not (args.phone_ui and args.phone_checkpoint):
        p.error('These candidate checks require the private physical-device checkpoint')
    if {'requested-phrases-probe','requested-phrases-ui','short-exact-ui','short-exact-probe','number-symbols-ui','syllable-first-ui','syllable-probe','daily-phrases-ui','phrase-coverage-ui','phrase-coverage-probe','daily-phrases-probe'}.intersection(args.modes) and (not re.fullmatch(r'emulator-\d+',args.serial) or args.phone_ui):
        p.error('Number symbols UI, short phrase UI and diagnosis require the dedicated emulator')
    if (SMS_SOURCE_MODES|PROBE_MODES).intersection(args.modes) and (not re.fullmatch(r'emulator-\d+',args.serial) or args.phone_ui):
        p.error('Synthetic SMS and touch shadow are restricted to the dedicated emulator')
    if args.phone_checkpoint and (not args.phone_ui or args.serial.startswith('emulator-')):p.error('--phone-checkpoint requires --phone-ui and a physical device')
    if not args.splits and not args.modes: p.error('Select at least one corpus or regression mode')
    check_corpora()
    base = ROOT/'build/pinyin41'
    base.mkdir(parents=True, exist_ok=True)
    with (base/'daily.lock').open('a+b') as guard:
        guard.seek(0); guard.write(b'1'); guard.flush(); guard.seek(0)
        try: msvcrt.locking(guard.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError: raise SystemExit('Another pinyin41 run is active; do not overlap device testing')
        now = datetime.now(TZ)
        folder = base/now.strftime('%Y-%m-%d')/(now.strftime('%H%M%S')+'-'+uuid.uuid4().hex[:6])
        folder.mkdir(parents=True)
        summary = {'started':now.isoformat(), 'serial':args.serial, 'runs':[], 'status':'RUNNING','phoneUiAuthorized':args.phone_ui}
        def save():
            (folder/'summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2)+'\n',encoding='utf8')
        save()
        print('Report directory: '+str(folder), flush=True)
        system_trace_started=False
        system_trace_process=None
        system_trace_output=None
        system_trace_errors=None
        provenance_started=False
        provenance_ime=None
        checkpoint_token=uuid.uuid4().hex
        checkpoint_started=False
        def checkpoint(action):
            mode='phone-checkpoint-'+action
            code,output=execute([ADB,'-s',args.serial,'shell','am','instrument','-w','-e','mode',mode,'-e','runToken',checkpoint_token,'-e','phoneUiAuthorized','true',RUNNER],folder/(mode+'.log'))
            target=folder/(mode+'.json')
            pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/phone-checkpoint/{action}.json',target],folder/('pull-'+mode+'.log'))
            data=json.loads(target.read_text('utf8')) if pulled==0 and target.exists() else {}
            if not(success(code,output) and data.get('runToken')==checkpoint_token and data.get('complete') is True and data.get('passed') is True):
                raise RuntimeError(mode+' failed; no preservation claim made')
            return data
        try:
            if args.build:
                signing = '"-Pandroid.injected.signing.store.file=C:\\Users\\Koletis\\.android\\debug.keystore" -Pandroid.injected.signing.store.password=android -Pandroid.injected.signing.key.alias=androiddebugkey -Pandroid.injected.signing.key.password=android'
                lines = f'cd /d "{ROOT}"\ncall gradlew.bat {signing} :app:assembleRelease :app:assembleReleaseAndroidTest --offline --console=plain --max-workers=1\nexit %errorlevel%\n'
                with (folder/'build.log').open('w',encoding='utf8') as log:
                    result = subprocess.run(['cmd.exe','/d','/c','call',str(BUILD_SHELL)],input=lines,
                                            text=True,stdout=log,stderr=subprocess.STDOUT,cwd=ROOT,timeout=1200)
                text = (folder/'build.log').read_text('utf8',errors='replace')
                if result.returncode != 0 or 'BUILD SUCCESSFUL' not in text: raise RuntimeError('Build failed; see build.log')
                print('Build passed',flush=True)
            code, devices = execute([ADB,'devices','-l'],folder/'devices.log')
            if code or not re.search(r'(?m)^'+re.escape(args.serial)+r'\s+device\b',devices):
                summary['status']='DEVICE_UNAVAILABLE'
                raise RuntimeError('Requested device is not connected/authorized; no results fabricated')
            _, model = execute([ADB,'-s',args.serial,'shell','getprop','ro.product.model'],folder/'model.log')
            _, abi = execute([ADB,'-s',args.serial,'shell','getprop','ro.product.cpu.abi'],folder/'abi.log')
            summary.update(model=model.strip(), abi=abi.strip())
            metadata = json.loads((ROOT/'app/build/outputs/apk/release/output-metadata.json').read_text('utf8'))
            if metadata.get('applicationId')!=PACKAGE:
                raise RuntimeError('Refusing a non-production APK; rebuild without laboratory application properties')
            versions = {e['versionName'] for e in metadata['elements']}
            if len(versions)!=1 or not re.fullmatch(r'4\.[123]\.\d+',next(iter(versions))):
                raise RuntimeError('Expected a 4.1.x/4.2.x/4.3.x test APK, not a stale artifact')
            summary['version']=next(iter(versions))
            if not any(name in abi for name in ('x86_64','arm64-v8a')): raise RuntimeError('Unsupported test device ABI: '+abi.strip())
            arch = 'x86_64' if 'x86_64' in abi else 'arm64-v8a'
            apk = ROOT/f'app/build/outputs/apk/release/app-{arch}-release.apk'
            test_apk = ROOT/'app/build/outputs/apk/androidTest/release/app-release-androidTest.apk'
            summary['apkSha256']=digest(apk)
            summary['testApkSha256']=digest(test_apk)
            if (BACKLOG_MODES | DEDICATED_PROBES | INITIAL_MODES | LIVE_TOUCH_MODES).intersection(args.modes):
                code,hardware=execute([ADB,'-s',args.serial,'shell','getprop','ro.hardware'],folder/'touch-hardware.log')
                if code or hardware.strip()!='ranchu' or not model.strip().startswith('sdk_'):
                    raise RuntimeError('Live touch replay requires the dedicated SDK emulator')
            if args.phone_checkpoint:
                code,output=execute([ADB,'-s',args.serial,'install','-r',test_apk],folder/'install-tests-preflight.log')
                if code or 'Success' not in output:raise RuntimeError('Checkpoint test APK installation failed')
                checkpoint_started=True
                summary['phoneCheckpoint']={'capture':checkpoint('capture')}
                save()
            if args.install:
                for name,path in ([('app',apk)] if args.phone_checkpoint else [('app',apk),('tests',test_apk)]):
                    code,text=execute([ADB,'-s',args.serial,'install','-r',path],folder/f'install-{name}.log')
                    if code or 'Success' not in text: raise RuntimeError('Install failed: '+name)
            if (LIVE_TOUCH_MODES | INITIAL_MODES | BACKLOG_MODES | DEDICATED_PROBES).intersection(args.modes) or {'requested-phrases-probe','requested-phrases-ui','tap-prefix','tap-refresh','repair-response','english-priority','english-priority-ui','intent-engine','first-restore','primary-prefix','split-gap','candidate-strip','short-exact','short-exact-probe','short-exact-ui','number-symbols','number-symbols-ui','syllable-first-ui','syllable-first','syllable-probe','requested-phrases-ui','daily-phrases-ui','phrase-coverage-ui','phrase-coverage','phrase-coverage-probe','daily-phrases','daily-phrases-probe'}.intersection(args.modes):
                for package,key in [(PACKAGE,'apkSha256'),(PACKAGE+'.test','testApkSha256')]:
                    code,paths=execute([ADB,'-s',args.serial,'shell','pm','path',package],folder/f'path-{package}.log')
                    path=paths.strip().removeprefix('package:')
                    if code or not re.fullmatch(r'/data/app/[\w.~/+=-]+/base\.apk',path):
                        raise RuntimeError('Expected one installed base APK for '+package)
                    code,sha=execute([ADB,'-s',args.serial,'shell','sha256sum',path],folder/f'sha-{package}.log')
                    if code or not re.fullmatch(r'[0-9a-f]{64}',sha.split()[0] if sha.split() else ''):
                        raise RuntimeError('Could not read installed APK digest for '+package+'; inspect sha-'+package+'.log')
                    if sha.split()[0]!=summary[key]:
                        raise RuntimeError('Installed APK digest differs for '+package)
                if LIVE_TOUCH_MODES.intersection(args.modes):summary['touchImePackagesVerified']=True
                if 'candidate-strip' in args.modes:summary['stripPackagesVerified']=True
                if {'short-exact','short-exact-probe','short-exact-ui'}.intersection(args.modes):
                    summary['shortExactPackagesVerified']=True
            if any(mode in PERSONAL_PROVENANCE_MODES for mode in args.modes):
                if not args.serial.startswith('emulator-'):raise RuntimeError('Personal provenance is emulator-only')
                code,ime=execute([ADB,'-s',args.serial,'shell','settings','get','secure','default_input_method'],folder/'provenance-ime-before.log')
                if code or '/' not in ime.strip():raise RuntimeError('Cannot capture emulator IME')
                provenance_ime=ime.strip()
                code,available=execute([ADB,'-s',args.serial,'shell','ime','list','-s'],folder/'provenance-ime-list.log')
                latin=next((v.strip() for v in available.splitlines() if v.strip().endswith('.LatinIME')),None)
                if code or not latin:raise RuntimeError('No isolated alternative IME available')
                code,_=execute([ADB,'-s',args.serial,'shell','ime','set',latin],folder/'provenance-ime-isolate.log')
                if code:raise RuntimeError('Cannot isolate emulator IME')
            if args.system_trace:
                if model.strip()!='sdk_gphone64_x86_64':
                    raise RuntimeError('System trace requires dedicated SDK emulator')
                _,hardware=execute([ADB,'-s',args.serial,'shell','getprop','ro.hardware'],folder/'trace-hardware.log')
                if hardware.strip()!='ranchu':raise RuntimeError('Trace hardware check failed')
                system_trace_output=(folder/'system-trace.txt').open('wb')
                system_trace_errors=(folder/'trace-process.log').open('wb')
                system_trace_process=subprocess.Popen([str(ADB),'-s',args.serial,'exec-out','atrace',
                    '-t','45','-b','8192','-a',PACKAGE,'gfx','view','dalvik'],
                    stdout=system_trace_output,stderr=system_trace_errors)
                system_trace_started=True
                time.sleep(2)
                if system_trace_process.poll() is not None:raise RuntimeError('Bounded trace ended before test')
            for split in args.splits:
                token=uuid.uuid4().hex
                print('Running '+split,flush=True)
                code,text=execute([ADB,'-s',args.serial,'shell','am','instrument','-w','-e','mode','pinyin41','-e','split',split,'-e','runToken',token,RUNNER],folder/f'{split}.log')
                record={'name':split,'kind':'corpus','passed':success(code,text)}
                summary['runs'].append(record)
                target=folder/f'{split}.json'
                pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/pinyin41/{split}/results.json',target],folder/f'pull-{split}.log')
                if pulled==0 and target.exists():
                    data=json.loads(target.read_text('utf8'))
                    reference=json.loads((ROOT/f'app/src/androidTest/assets/pinyin41/{split}.json').read_text('utf8'))
                    fresh=(data.get('runToken')==token and data.get('complete') is True
                           and data.get('appVersion')==summary['version']
                           and data.get('datasetSha256')==digest(ROOT/f'app/src/androidTest/assets/pinyin41/{split}.json'))
                    if not fresh: record.update(passed=False,error='Stale, incomplete or mismatched report')
                    else:
                        record.update(cases=len(data['cases']),failures=len(data['failures']),
                                      reviews=sum(bool(c['review']) for c in data['cases']),
                                      settingsPreserved=data['settingsPreserved'],personalDataPreserved=data['personalDataPreserved'])
                        record['passed'] &= not data['failures'] and data['settingsPreserved'] and data['personalDataPreserved']
                        first=[c['firstBatchMs'] for c in data['cases'] if isinstance(c.get('firstBatchMs'),(int,float))]
                        total=[c['totalMs'] for c in data['cases'] if isinstance(c.get('totalMs'),(int,float))]
                        record.update(firstBatchP50Ms=percentile(first,.5),firstBatchP95Ms=percentile(first,.95),totalP95Ms=percentile(total,.95))
                        refs={c['id']:c for c in reference['cases']}
                        for c in data['cases']: c['watch']=refs[c['id']].get('watch',[])
                        (folder/f'{split}.md').write_text(format_report(data),encoding='utf8')
                else: record.update(passed=False,error='No device report; inspect instrumentation log')
                print(json.dumps(record,ensure_ascii=False),flush=True); save()
            for mode in args.modes:
                if not args.serial.startswith('emulator-') and mode not in PHONE_SAFE and not(args.phone_ui and mode in PHONE_UI):
                    summary['runs'].append({'name':mode,'kind':'regression','status':'SKIPPED','reason':'Requires dedicated emulator for learning/UI interaction'})
                    print('Skipped dedicated-emulator mode '+mode,flush=True);save();continue
                print('Running '+mode,flush=True)
                if mode in LIVE_TOUCH_MODES or mode in BACKLOG_MODES or mode in DEDICATED_PROBES or mode in {'requested-phrases-ui','daily-phrases-ui','phrase-coverage-ui','syllable-first-ui','number-symbols-ui','short-exact-ui','phonetic-prefix','composition-restart','composition-lifecycle','composition-boundaries','fast-sequence','fast-spelling-ui','abbreviation-selection','startup-commit','parallel-sentence','handwriting-rotation','repair-order','repair-reuse','repair-ranking','low-frequency-repair','repair-homophones','reported-input','english-priority-ui','repair-backfill','repair-backfill-ui','reported-slips-ui','floating-spelling-edge','single-edit-priority','guarded-swap','sentence-swap-ui','verified-swap-priority','swap-priority-ui','phone-reported-slips-ui','compound-swap','compound-swap-ui','candidate-quality-probe','candidate-quality','candidate-quality-ui','candidate-quality-profile','colloquial-probe','complete-sentence','complete-sentence-profile','complete-sentence-ui','umlaut-alias-ui','umlaut-alias','umlaut-coverage-probe','retained-exact-ui','retained-exact','retained-compound-ui','retained-compound','retained-compound-probe','first-batch-probe','repeated-slip-probe','repeated-slip','repeated-slip-ui'} or mode in HOMOPHONE_UI_MODES:
                    # The preceding instrumentation can leave its test editor
                    # focused. Close only that fixture before starting a fresh
                    # instrumentation process, so old focus callbacks cannot
                    # clear newly injected composition.
                    closed,_=execute([ADB,'-s',args.serial,'shell','am','force-stop',PACKAGE+'.test'],folder/f'close-fixture-{mode}.log')
                    if closed: raise RuntimeError('Cannot close previous independent test editor')
                if mode in PERSONAL_PROVENANCE_MODES:
                    if not args.serial.startswith('emulator-'):raise RuntimeError('Personal lifecycle fixture is emulator-only')
                    provenance_started=True
                    for package in (PACKAGE+'.test',PACKAGE):
                        closed,_=execute([ADB,'-s',args.serial,'shell','am','force-stop',package],folder/f'close-provenance-{mode}-{package}.log')
                        if closed:raise RuntimeError('Cannot enter fresh provenance process')
                token=uuid.uuid4().hex
                command=[ADB,'-s',args.serial,'shell','am','instrument','-w','-e','mode',mode,'-e','runToken',token,'-e','phoneUiAuthorized',str(args.phone_ui).lower(),RUNNER]
                if mode in {'intent-engine','first-restore','primary-prefix'} and checkpoint_started:
                    command[-1:-1]=['-e','checkpointToken',checkpoint_token]
                if mode in SMS_SOURCE_MODES:
                    from sms_source import run_source
                    code,text=run_source(command,folder/f'{mode}.log',token,mode,summary)
                elif args.record_flow and mode in FLOW_MODES:
                    from flow_record import record
                    with record(ADB,args.serial,token,folder,mode):
                        code,text=execute(command,folder/f'{mode}.log')
                else:
                    code,text=execute(command,folder/f'{mode}.log')
                record={'name':mode,'kind':'regression','passed':success(code,text)}
                if mode=='keyboard-panels':
                    target=folder/'leaf-checks.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/keyboard-panels/leaf-checks.json',target],folder/'pull-leaf-checks.log')
                    data=json.loads(target.read_text('utf8')) if pulled==0 and target.exists() else {}
                    record.update(cases=data.get('checks',0))
                    record['passed'] &= (data.get('runToken')==token and data.get('appVersion')==summary['version']
                        and data.get('complete') is True and data.get('passed') is True and data.get('checks')==117)
                if mode in INITIAL_MODES:
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/{mode}/results.json',target],folder/f'pull-{mode}.log')
                    data=json.loads(target.read_text('utf8')) if not pulled and target.exists() else {}
                    rows=data.get('cases',[])
                    groups={(v,'') for v in ('sj','yw','shyju','cp','lt','zd','wx','wtkl')}
                    groups.update({('sj','s'),('yw','y'),('shyju','sh'),('shyju','shy'),('shyju','shyj')})
                    rounds=range(7)
                    if mode=='initial-pairs':
                        initials='bpmfdtnlgkhjqxzcsryw'
                        groups={(a+b,'') for a in initials for b in initials if a!=b}
                        rounds=(0,1,6)
                    if mode=='initial-order':
                        groups={(v,'') for v in 'by bz dm lq mp ng nk nt sz wy yk yp yt'.split()}
                        rounds=range(12)
                    expected={(raw,src,mask,k) for raw,src in groups for mask in (0,15) for k in rounds}
                    observed={(r['input'],r['from'],r['flags'],r['round']) for r in rows}
                    def valid_sample(r):
                        a,b=r['baseline'],r['trial']
                        if mode=='initial-order':
                            if r['control']!=(r['round']%3==0) or not r['full']: return False
                            if not (r['sameFirstText'] and r['sameFinalText']): return False
                            if any(not (a[k]==b[k] and a[k]>0) for k in ('firstId','finalId','nativeId','nativeCount')): return False
                        elif r['control']!=(r['round'] in (0,5)) or r['full']!=(r['round']>=5): return False
                        if not (r['sameFirst'] and r['sameTop'] and r['samePreedit'] and r['sameConsumption']): return False
                        if not r['full'] and mode=='initial-burst' and not a['selectedRank']: return False
                        if r['full'] and not r['sameFinal']: return False
                        for x in (a,b):
                            if x['nativeErrors'] or not x['rawIntact'] or x['count']<1 or x['ms']<=0: return False
                            if not r['full'] and x['selectedRank'] and (x['consumed']<=0 or x['consumed']!=x['expected']): return False
                        if r['full'] and mode=='initial-burst': return True
                        suffix=len(r['input'])-len(r['from'])
                        # ng already takes the complete-syllable path on both sides.
                        existing=r['input']=='ng'
                        hit=existing or (not r['control'] and suffix>=2)
                        return (a['hits']==int(existing) and a['letters']==(suffix if existing else 0)
                                and b['hits']==int(hit) and b['letters']==(suffix if hit else 0))
                    failures=sum(not valid_sample(r) for r in rows)
                    record['nativePairsChecked']=sum(1 for r in rows if r.get('baseline',{}).get('selectedRank',0)>0
                                                     and r.get('trial',{}).get('selectedRank',0)>0)
                    record.update(cases=len(rows),failures=failures,settingsPreserved=data.get('settingsPreserved'),
                                  personalDataPreserved=data.get('personalDataPreserved'),statsDataPreserved=data.get('statsDataPreserved'))
                    record['passed'] &= (data.get('runToken')==token and data.get('appVersion')==summary['version']
                        and all(data.get(k) is True for k in ('complete','passed','policyRestored','settingsPreserved','personalDataPreserved','statsDataPreserved'))
                        and len(rows)==len(expected) and observed==expected and failures==0)
                if mode=='primary-prefix':
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/{mode}/results.json',target],folder/f'pull-{mode}.log')
                    data=json.loads(target.read_text('utf8')) if not pulled and target.exists() else {}
                    rows=data.get('cases',[])
                    groups={(r['input'],r['from']) for r in rows}
                    hits={(r['input'],r['from']) for r in rows if r.get('on',{}).get('hits',0)>r.get('off',{}).get('hits',0)}
                    record.update(cases=len(rows),acceleratedGroups=len(hits),settingsPreserved=data.get('settingsPreserved'),
                                  personalDataPreserved=data.get('personalDataPreserved'),statsDataPreserved=data.get('statsDataPreserved'))
                    record['passed'] &= (data.get('runToken')==token and data.get('appVersion')==summary['version']
                        and all(data.get(k) is True for k in ('complete','passed','settingsPreserved','personalDataPreserved','statsDataPreserved'))
                        and len(rows)==80 and len(groups)==20 and len(hits)>=8
                        and {("zhang'dan","zh"),("wenjiann","wen"),("shu'ju",""),("shuj","")}<=hits
                        and not hits.intersection({('cp',''),('sj',''),("shu'ju","shu"),('jintianw','jintian')})
                        and {(r['input'],r['from'],r['round']) for r in rows}=={(*g,k) for g in groups for k in range(4)}
                        and all(r['sameFirst'] and (r['round']!=0 or r['sameFinal']) and min(r['on']['ms'],r['off']['ms'])>0 for r in rows))
                if mode=='first-restore':
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/{mode}/results.json',target],folder/f'pull-{mode}.log')
                    data=json.loads(target.read_text('utf8')) if not pulled and target.exists() else {}
                    rows=data.get('restorePairs',[])
                    fixtures={('tingbuchuali','tingbuchulai'),('dabuchuali','dabuchulai')}
                    fixtures.update((raw,src) for raw in ('jitnia','jitnian') for src in ('','ji','jintian'))
                    expected={(raw,src,index,on) for raw,src in fixtures for index in range(6) for on in (True,False)}
                    guards=[data.get(raw+'Guard',{}) for raw in ('jitnia','jitnian')]
                    record.update(cases=len(rows),settingsPreserved=data.get('settingsPreserved'),
                                  personalDataPreserved=data.get('personalDataPreserved'),statsDataPreserved=data.get('statsDataPreserved'))
                    record['passed'] &= (data.get('runToken')==token and data.get('appVersion')==summary['version']
                        and all(data.get(k) is True for k in ('complete','passed','settingsPreserved','personalDataPreserved','statsDataPreserved'))
                        and len(rows)==len(expected) and {(r['input'],r['from'],r['round'],r['enabled']) for r in rows}==expected
                        and all(r['consumed']==len(r['input']) and not r['retried'] and r['replayed']==r['enabled']
                                and r['nativeMs']>=r['prepareMs']>=0 and (args.serial.startswith('emulator-') or 'word' not in r) for r in rows)
                        and all(g.get('retry') is True and 0<g['nativeLength']==g['partial']==g['stale']<6 for g in guards))
                if mode=='intent-engine':
                    target=folder/'intent-engine.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/intent-engine/results.json',target],folder/'pull-intent-engine.log')
                    data=json.loads(target.read_text('utf8')) if not pulled and target.exists() else {}
                    rows=data.get('cases',[])
                    trials=data.get('qun',[])
                    record.update(cases=len(rows),qunTrials=len(trials),settingsPreserved=data.get('settingsPreserved'))
                    record['passed'] &= (data.get('runToken')==token and data.get('appVersion')==summary['version']
                        and all(data.get(k) is True for k in ('complete','passed','settingsPreserved','personalDataPreserved','statsDataPreserved'))
                        and len(rows)==96 and len(trials)==72 and sum(t['observe'] for t in trials)==36
                        and all(len(r['first'])==len(r['final'])==3 for r in rows))
                if mode=='split-gap':
                    target=folder/'split-gap.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/split-gap/results.json',target],folder/'pull-split-gap.log')
                    data=json.loads(target.read_text('utf8')) if not pulled and target.exists() else {}
                    rows=data.get('cases',[])
                    record.update(cases=len(rows),settingsPreserved=data.get('settingsPreserved'),failures=sum(not r['passed'] for r in rows))
                    record['passed'] &= (data.get('runToken')==token and data.get('appVersion')==summary['version'] and
                        data.get('complete') is True and data.get('passed') is True and record['settingsPreserved'] is True and
                        len(rows)==30 and not record['failures'])
                if mode in PROBE_MODES:
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/{mode}/results.json',target],folder/f'pull-{mode}.log')
                    data=json.loads(target.read_text('utf8')) if pulled==0 and target.exists() else {}
                    record.update(cases=len(data.get('cases',[])),settingsPreserved=data.get('settingsPreserved'),
                                  personalDataPreserved=data.get('personalDataPreserved'),statsDataPreserved=data.get('statsDataPreserved'))
                    record['passed'] &= (data.get('runToken')==token and data.get('appVersion')==summary['version']
                        and all(data.get(k) is True for k in ('complete','passed','settingsPreserved','personalDataPreserved')))
                    if mode in FLOW_MODES:
                        record['passed'] &= (data.get('mode') == mode and 'FLOW PROBE PASSED '+mode in text
                            and data.get('statsDataPreserved') is True and bool(data.get('cases'))
                            and all(r.get('passed') is True for r in data['cases']))
                    elif mode in LOOKUP_MODES:
                        record['passed'] &= 'LEX LOOKUP PASSED '+mode in text and check_lookup(data, mode)
                        if record['passed'] and mode in SHARED_LOOKUP_MODES and not mode.endswith(('-verify', '-memory')):
                            record['unresolvedCpuPhases'] = [
                                p['kind'] for p in data['cases'][0]['phases'] if p['cpuNs'] == 0]
                    elif mode == 'lex-guards':
                        record['passed'] &= 'LEX GUARDS PASSED' in text and check_lex_guards(data)
                    elif mode in SHADOW_MODES:record['passed'] &= data.get('statsDataPreserved') is True
                    else:
                        record.pop('statsDataPreserved')
                        response=data.get('response',{})
                        # Keep individual timestamps in the probe report only.
                        record['response']={k:v for k,v in response.items() if k not in ('pipelineNs','applyProbe')}
                        pipeline=response.get('pipelineNs',[])
                        record['response']['stages']=query_stages(pipeline)
                        record['passed'] &= (len(pipeline)==response.get('strokeCount') and bool(pipeline)
                            and all(row.get('submit',0)>0 for row in pipeline)
                            and any(row.get('finalApply',0)>0 and row.get('complete',0)>0 for row in pipeline))
                    if mode in BACKLOG_MODES:
                        record['statsDataPreserved']=data.get('statsDataPreserved')
                        record['passed'] &= (data.get('scenarioSet') == mode and check_backlog(
                            data, frames=mode != 'live-backlog', reverse=mode == 'live-frame-reverse',
                            sample=mode == 'live-frame-sample', warm=mode in WARM_MODES))
                    if mode in APPLY_MODES:
                        if mode in LEX_MODES:
                            record['passed'] &= 'LEX WINDOW PASSED '+mode in text
                        # Archived v1 reports remain readable, but a new run must include method sites.
                        probe = response.get('applyProbe')
                        record['passed'] &= isinstance(probe, dict) and probe.get('version') == 2
                    if mode in {'tap-refresh','tap-prefix'}:
                        rows=data['cases']
                        record['statsDataPreserved']=data.get('statsDataPreserved')
                        first=[r for r in rows if r.get('slot')==1]
                        second=[r for r in rows if r.get('slot')==2]
                        record['passed'] &= (len(rows)==(72 if mode=='tap-prefix' else 76) and data.get('statsDataPreserved') is True
                            and all(r.get('passed') is True for r in rows) and data.get('physicalUiAuthorized') is False
                            and len(first)==len({(r['input'],r['gap'],r['hold']) for r in first})==72)
                        if mode=='tap-refresh':
                            record['passed'] &= (len(second)==4 and {(r['gap'],r['hold']) for r in second}==
                                {(g,h) for g in (35,70) for h in (True,False)} and all(
                                    r.get('targetOnPrimary') and r.get('pending') and r['input']=='tingbuchuali'
                                    and r.get('committed')=='听不出来' and r.get('targetRank')==2 for r in second))
                    if mode in LIVE_TOUCH_MODES:
                        record['passed'] &= (data.get('liveIme') is True and data.get('synthetic') is True
                            and bool(data.get('cases')) and all(row.get('passed') is True for row in data['cases']))
                    if mode in TOUCH_PAIR_COUNTS:
                        expected=TOUCH_PAIR_COUNTS[mode]
                        rows=data.get('cases',[])
                        record['passed'] &= (data.get('rankingChanged') is False and len(rows)==expected
                            and len({(r.get('raw'),r.get('mask'),r.get('position')) for r in rows})==expected
                            and all(r.get('observed')==r.get('raw') and r.get('fallbackChecks')==3
                                and r.get('identityPreserved') is True for r in rows))
                        if record['passed'] and mode=='touch-intents':
                            from touch_intents import analyze
                            analysis=analyze(data)
                            (folder/f'{mode}-analysis.json').write_text(json.dumps(analysis,ensure_ascii=False,indent=2),encoding='utf8')
                        elif record['passed']:
                            from touch_pairs import summarize, compare
                            evaluation=dict(summary=summarize(rows),exploratory=compare(rows))
                            (folder/f'{mode}-analysis.json').write_text(json.dumps(evaluation,ensure_ascii=False,indent=2),encoding='utf8')
                if mode in {'fast-typing','fast-typing-warm','phone-fast-typing','phone-fast-typing-warm'} or mode in HOMOPHONE_UI_MODES:
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/fast-typing/results.json',target],folder/f'pull-{mode}.log')
                    if pulled==0 and target.exists():
                        data=json.loads(target.read_text('utf8'))
                        fresh=data.get('runToken')==token and data.get('complete') is True and data.get('appVersion')==summary['version']
                        record.update(cases=len(data['cases']),settingsPreserved=data['settingsPreserved'],personalDataPreserved=data['personalDataPreserved'])

                        record['passed'] &= fresh and data.get('passed') is True and data['settingsPreserved'] and data['personalDataPreserved']
                        times=[c['lastUpToCandidateDrawStartMs'] for c in data['cases'] if 'lastUpToCandidateDrawStartMs' in c]
                        record.update(nativeBatchCalls=data.get('nativeBatchCalls',0),nativeBatchEnabled=data.get('nativeBatchEnabled',False))
                        if args.require_native_batch:record['passed'] &= data.get('nativeBatchAvailable') is True and data.get('nativeBatchEnabled') is True and data.get('nativeBatchCalls',0)>0
                        record.update(candidateDrawStartP50Ms=percentile(times,.5),candidateDrawStartP95Ms=percentile(times,.95))
                        first_draw=[c['lastUpToFirstCandidateDrawStartMs'] for c in data['cases'] if 'lastUpToFirstCandidateDrawStartMs' in c]
                        record.update(firstCandidateDrawStartP50Ms=percentile(first_draw,.5),firstCandidateDrawStartP95Ms=percentile(first_draw,.95))
                        if not fresh:record['error']='Stale or incomplete fast typing report'
                    else:record.update(passed=False,error='No fast typing report')
                if mode in {'phone-smoke','phone-smoke-landscape','phone-edit','phone-edit-landscape'}:
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/phone-smoke/results.json',target],folder/f'pull-{mode}.log')
                    if pulled==0 and target.exists():
                        data=json.loads(target.read_text('utf8'))
                        fresh=data.get('runToken')==token and data.get('complete') is True and data.get('appVersion')==summary['version']
                        record.update(cases=len(data['cases']),settingsPreserved=data['settingsPreserved'],personalDataPreserved=data['personalDataPreserved'])
                        record['passed'] &= fresh and data.get('passed') is True and data['settingsPreserved'] and data['personalDataPreserved']
                        if not fresh:record['error']='Stale or incomplete phone smoke report'
                    else:record.update(passed=False,error='No phone UI report')
                if mode in PERSONAL_PROVENANCE_MODES or mode in {'swap-preview','phonetic-prefix','composition-restart','composition-lifecycle','composition-boundaries','fast-sequence','fast-spelling-ui','abbreviation-selection','startup-readiness','startup-fallback','candidate-latency','candidate-strip','short-exact','short-exact-probe','short-exact-ui','number-symbols','number-symbols-ui','syllable-first-ui','syllable-first','syllable-probe','requested-phrases-ui','daily-phrases-ui','phrase-coverage-ui','phrase-coverage','phrase-coverage-probe','daily-phrases','daily-phrases-probe','startup-commit','native-prefix','parallel-sentence','handwriting-rotation','handwriting-resize','repair-order','repair-reuse','repair-ranking','low-frequency-repair','repair-homophones','secondary-ranking-probe','fan-candidates','reported-input','english-priority','english-priority-ui','repair-coverage-probe','reported-coverage-probe','requested-phrases-probe','sentence-coverage-probe','guarded-swap','sentence-swap-ui','verified-swap-priority','swap-priority-ui','phone-reported-slips-ui','compound-swap','compound-swap-ui','candidate-quality-probe','candidate-quality','candidate-quality-ui','candidate-quality-profile','colloquial-probe','complete-sentence','complete-sentence-profile','complete-sentence-ui','umlaut-alias-ui','umlaut-alias','umlaut-coverage-probe','retained-exact-ui','retained-exact','retained-compound-ui','retained-compound','retained-compound-probe','first-batch-probe','repeated-slip-probe','repeated-slip','repeated-slip-ui','reported-slips-ui','floating-spelling-edge','single-edit-priority','spelling-generation-probe','repair-backfill','repair-backfill-ui','bundled-batch'}:
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/{mode}/results.json',target],folder/f'pull-{mode}.log')
                    if pulled==0 and target.exists():
                        data=json.loads(target.read_text('utf8'))
                        fresh=data.get('runToken')==token and data.get('complete') is True and data.get('appVersion')==summary['version']
                        record.update(cases=len(data['cases']),settingsPreserved=data['settingsPreserved'],personalDataPreserved=data['personalDataPreserved'])
                        if mode in PERSONAL_PROVENANCE_MODES:
                            staged=mode.startswith('personal-provenance-import-')
                            phase_state=(data.get('stagedImport') is True and data.get('snapshotStored') is True) if staged else data.get('restorationVerified') is True and data['personalDataPreserved']
                            record.update(stagedImport=data.get('stagedImport'),restorationVerified=data.get('restorationVerified'),statsDataPreserved=data.get('statsDataPreserved'))
                            record['passed'] &= fresh and data.get('passed') is True and data['settingsPreserved'] and data.get('statsDataPreserved') is True and phase_state
                        else:
                            record['passed'] &= fresh and data.get('passed') is True and data['settingsPreserved'] and data['personalDataPreserved']
                        if mode in {'parallel-sentence','repair-order','repair-reuse','repair-ranking','low-frequency-repair','repair-homophones','secondary-ranking-probe'}:record['reviews']=len(data.get('reviews',[]))
                        if mode=='repair-ranking':record['nativeTailReviews']=len(data.get('nativeTailReviews',[]))
                        if mode=='swap-preview':
                            rows=data['cases']
                            record['statsDataPreserved']=data.get('statsDataPreserved')
                            record['passed'] &= (len(rows)==261 and len({(r['input'],r['profile']) for r in rows})==261
                                and all(r.get('alternativeOk') is True for r in rows)
                                and sum(r.get('derivedRepeat') is True for r in rows)==43
                                and data.get('statsDataPreserved') is True and all(r.get('passed') is True for r in rows))
                        if mode=='english-priority':
                            record['passed'] &= len(data['cases'])==144 and all(row.get('passed') is True for row in data['cases'])
                        if mode=='english-priority-ui' and args.serial.startswith('emulator-'):
                            record['passed'] &= len(data['cases'])==27 and all(row.get('passed') is True for row in data['cases'])
                        if mode=='requested-phrases-probe':
                            rows=data['cases']
                            expected={(raw,mask,abbr) for raw in REQUESTED_PHRASES
                                      for mask in (0,1,14,15) for abbr in (True,False)}
                            record['acceptedTargetRows']=sum(
                                (r['input']!='sjabuhui' or bool(r['mask']&1)) and
                                (r['input'] not in UU_SHORT_CODES or r['abbr']) for r in rows)
                            record['passed'] &= (len(rows)==len(expected)
                                and {(r['input'],r['mask'],r['abbr']) for r in rows}==expected
                                and all(check_requested_page(r,stage)
                                        for r in rows for stage in ('primary','live','expanded')))
                        if mode=='requested-phrases-ui':
                            rows=data['cases']
                            expected={(raw,mask,fuzzy,expanded) for raw in REQUESTED_PHRASES
                                      for mask in ((1,15) if raw=='sjabuhui' else (0,15))
                                      for fuzzy in (False,True) for expanded in (False,True)}
                            record['passed'] &= (len(rows)==len(expected)
                                and {(r['input'],r['mask'],r['fuzzyProfile'],r['expanded']) for r in rows}==expected
                                and data.get('statsDataPreserved') is True
                                and all(r['target']==REQUESTED_PHRASES[r['input']] and r['confirmation']=='touch'
                                        and r['visibleControlTouch'] is True and r['ordinaryRank'] in (1,2)
                                        and r['selectedRank'] in (1,2) for r in rows))
                        if mode in {'number-symbols','number-symbols-ui'}:
                            rows=data['cases']
                            codes=('dengyu','denghao')
                            equals=[r for r in rows if r['input'] in codes]
                            record['passed'] &= all(row.get('passed') is True for row in rows)
                            if mode=='number-symbols':
                                expected={(code,abbr,stage) for code in codes for abbr in (False,True)
                                          for stage in (('first','final','expanded') if abbr else ('first','final'))}
                                record['passed'] &= (len(rows)==70 and len(equals)==10 and data.get('statsDataPreserved') is True
                                    and {(r['input'],r['abbr'],r['stage']) for r in equals}==expected
                                    and all(r.get('symbol')=='＝' and r.get('consumed')==len(r['input']) and 2<=r['rank']<=8
                                            and (r['input']!='dengyu' or 1<=r['textRank']<r['rank']) for r in equals))
                            else:
                                taps=[r for r in equals if r.get('symbolsEnabled') is True]
                                expected={(code,target,expanded) for code,target in
                                          (('dengyu','＝'),('dengyu','等于'),('denghao','＝')) for expanded in (False,True)}
                                record['passed'] &= (len(rows)==58 and len(equals)==8
                                    and {r['input'] for r in equals if r.get('symbolsEnabled') is False}==set(codes)
                                    and {(r['input'],r['symbol'],r['expanded']) for r in taps}==expected
                                    and all(r.get('confirmation')=='touch' and r.get('committed')==r['symbol'] for r in taps))
                        if mode in {'daily-phrases','daily-phrases-probe'}:
                            record['statsDataPreserved']=data.get('statsDataPreserved')
                            record['diagnostic']=data.get('diagnostic')
                            record['passed'] &= (data.get('statsDataPreserved') is True and data.get('diagnostic')==(mode=='daily-phrases-probe')
                                and len(data['cases'])==360 and all(row.get('passed') is True for row in data['cases']))
                            if mode=='daily-phrases':
                                required={'shdz','shdizhi','wutangxb','smsh','shyp','richangsh','bms','sfzh'}
                                rows=[r for r in data['cases'] if r['group']!='control']
                                record.update(boundaryChecks=data.get('boundaryChecks'),extensionCases=len(data.get('extension',[])))
                                record['passed'] &= (record['boundaryChecks']==39 and record['extensionCases']==92 and
                                    all(r.get('passed') is True for r in data['extension']) and
                                    {'zwcsm','wal','xblm','dwyx','yhej','kljc','qjm','djp'}.issubset(
                                        {r['input'] for r in data['extension'] if all(1<=r[k]['rank']<=3 for k in ('first','final'))}))
                                record['passed'] &= (len(rows)==320 and required.issubset({r['input'] for r in rows
                                    if all(1<=r[stage]['rank']<=3 for stage in ('first','final'))})
                                    and all(r['final']['rank']==1 for r in rows if r['kind']=='full'))
                        if mode in {'phrase-coverage','phrase-coverage-probe'}:
                            record['statsDataPreserved']=data.get('statsDataPreserved')
                            record['diagnostic']=data.get('diagnostic')
                            record['passed'] &= (data.get('statsDataPreserved') is True and data.get('diagnostic')==(mode=='phrase-coverage-probe')
                                and len(data['cases'])==128 and (mode=='phrase-coverage-probe' or all(row.get('passed') is True for row in data['cases'])))
                        if mode in {'syllable-first','syllable-probe'}:
                            record['statsDataPreserved']=data.get('statsDataPreserved')
                            record['passed'] &= (data.get('statsDataPreserved') is True and data.get('diagnostic')==(mode=='syllable-probe')
                                and len(data['cases'])==80 and (mode=='syllable-probe' or all(row.get('passed') is True for row in data['cases'])))
                        if mode in {'requested-phrases-ui','daily-phrases-ui','phrase-coverage-ui','syllable-first-ui','short-exact-ui'}:
                            record['passed'] &= (len(data['cases'])=={'requested-phrases-ui':len(REQUESTED_PHRASES)*8,'daily-phrases-ui':48,'phrase-coverage-ui':64,'syllable-first-ui':40,'short-exact-ui':32}[mode] and all(row.get('passed') is True and
                                row.get('completeCommit') is True and row.get('rawPreserved') is True for row in data['cases']))
                        if mode in {'short-exact','short-exact-probe'}:
                            record['diagnostic']=data.get('diagnostic')
                            record['passed'] &= (data.get('statsDataPreserved') is True and data.get('diagnostic')==(mode=='short-exact-probe')
                                and len(data['cases'])==98 and (mode=='short-exact-probe' or all(row.get('passed') is True for row in data['cases'])))
                        if mode=='candidate-strip':
                            queued=next((row['queued'] for row in data['cases'] if 'queued' in row),[])
                            record['queuedPassed']=sum(case.get('passed') is True for case in queued)
                            record['passed'] &= len(queued)==record['queuedPassed']==7
                            record['statsDataPreserved']=data.get('statsDataPreserved')
                            scoring=data.get('repairScoring',{})
                            record['scoringInputs']=scoring.get('distinctInputs',0)
                            record['passed'] &= (data.get('statsDataPreserved') is True and data.get('detachedView') is True
                                and record['scoringInputs']>0 and len(scoring.get('originalNs',[]))==len(scoring.get('indexedNs',[]))==10
                                and bool(data.get('cases')) and all(row.get('passed') is True for row in data['cases']))
                        if mode=='repair-backfill':record['decoderReviews']=len(data.get('decoderReviews',[]))
                        if mode in {'composition-boundaries','composition-lifecycle','composition-restart'}:record['failures']=data.get('failures')
                        if mode=='composition-lifecycle':
                            record['diagnosticComplete']=data.get('diagnosticComplete')
                            host_reports=[]
                            for case in data['cases']:
                                if case['kind'] not in {'request-focus','touch-focus','restart'}:raise RuntimeError('Unexpected lifecycle host case')
                                filename='composition-lifecycle-host-'+case['kind']+'.json'
                                host_target=folder/filename
                                result,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}.test/files/{filename}',host_target],folder/('pull-'+filename+'.log'))
                                host_fresh=False
                                if result==0 and host_target.exists():
                                    host_data=json.loads(host_target.read_text('utf8'))
                                    host_fresh=host_data.get('runToken')==token and host_data.get('complete') is True and bool(host_data.get('events'))
                                host_reports.append({'case':case['kind'],'fresh':host_fresh,'file':filename})
                            record['hostReports']=host_reports
                            record['diagnosticComplete'] &= len(host_reports)==3 and all(h['fresh'] for h in host_reports)
                            record['passed'] &= record['diagnosticComplete']
                        if mode=='fast-sequence':
                            record.update(failures=data.get('failures'),motionCases=len(data.get('motionCases',[])),controls=len(data.get('controls',[])))
                            natural=[c for c in data['cases'] if not c['controlledLateCallback'] and c['gapMs']==0]
                            record.update(zeroGapNaturalCases=len(natural),zeroGapNaturalFailures=sum(not c['passed'] for c in natural))
                        if not fresh:record['error']='Stale or incomplete '+mode+' report'
                    else:record.update(passed=False,error='No '+mode+' report')
                if mode in SMS_SOURCE_MODES or mode in {'sms-priority','sms-freshness'}:
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/{mode}/results.json',target],folder/f'pull-{mode}.log')
                    if pulled==0 and target.exists():
                        data=json.loads(target.read_text('utf8'))
                        fresh=data.get('runToken')==token and data.get('complete') is True and data.get('appVersion')==summary['version']
                        record.update(cases=len(data['cases']),settingsPreserved=data['settingsPreserved'],personalDataPreserved=data['personalDataPreserved'],historyPreserved=data['historyPreserved'],clipboardRestored=data.get('clipboardRestored',False))
                        record['passed'] &= fresh and data.get('passed') is True and all(data[k] for k in ('settingsPreserved','personalDataPreserved','historyPreserved','clipboardRestored'))
                        if mode in SMS_SOURCE_MODES:
                            record['statsDataPreserved']=data.get('statsDataPreserved')
                            record['passed'] &= record['statsDataPreserved'] is True
                        if not fresh:record['error']='Stale or incomplete SMS priority report'
                    else:record.update(passed=False,error='No SMS priority report')
                if mode=='engine-startup':
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/{mode}/results.json',target],folder/f'pull-{mode}.log')
                    if pulled==0 and target.exists():
                        data=json.loads(target.read_text('utf8'))
                        fresh=data.get('runToken')==token and data.get('complete') is True and data.get('appVersion')==summary['version']
                        record.update(cases=len(data['cases']),failures=len(data['failures']),phases=data['phases'],
                                      settingsPreserved=data['settingsPreserved'],personalDataPreserved=data['personalDataPreserved'])
                        record['passed'] &= fresh and data.get('passed') is True and not data['failures'] and data['settingsPreserved'] and data['personalDataPreserved']
                        if not fresh:record['error']='Stale or incomplete startup-phase diagnostic'
                    else:record.update(passed=False,error='No startup-phase report')
                if mode in {'handwriting-symbols','rare-handwriting'}:
                    target=folder/f'{mode}.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/{mode}/results.json',target],folder/f'pull-{mode}.log')
                    if pulled==0 and target.exists():
                        data=json.loads(target.read_text('utf8'))
                        fresh=data.get('runToken')==token and data.get('complete') is True and data.get('appVersion')==summary['version']
                        record.update(cases=len(data['cases']),failures=len(data['failures']))
                        record['passed'] &= fresh and not data['failures']
                        if mode=='rare-handwriting':
                            rows=data['cases']
                            times=[row['totalMs'] for row in rows]
                            misses=[row['target'] for row in rows if not 1<=row['rank']<=12]
                            record.update(top12=len(rows)-len(misses),misses=misses,p50Ms=percentile(times,.5),p95Ms=percentile(times,.95))
                            record['passed'] &= (len({r['target'] for r in rows})==20 and record['top12']>=15
                                                 and all(r['reading'] for r in rows) and data.get('removed') is True)
                        if not fresh:record['error']='Stale or incomplete '+mode+' report'
                    else:record.update(passed=False,error='No '+mode+' report')
                if mode in {'fuzzy-switches','fuzzy-switches-no-homophones','correction-matrix','lexicon-daily'}:
                    target=folder/f'{mode}.json'
                    remote_mode='fuzzy-switches' if mode=='fuzzy-switches-no-homophones' else mode
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/{remote_mode}/results.json',target],folder/f'pull-{mode}.log')
                    if pulled==0 and target.exists():
                        data=json.loads(target.read_text('utf8'))
                        fresh=data.get('runToken')==token and data.get('complete') is True and data.get('appVersion')==summary['version']
                        record.update(cases=len(data['cases']),failures=len(data['failures']),reviews=len(data['reviews']),
                                      settingsPreserved=data['settingsPreserved'],personalDataPreserved=data['personalDataPreserved'])
                        first=[c['firstBatchMs'] for c in data['cases'] if isinstance(c.get('firstBatchMs'),(int,float))]
                        total=[c['totalMs'] for c in data['cases'] if isinstance(c.get('totalMs'),(int,float))]
                        record.update(firstBatchP50Ms=percentile(first,.5),firstBatchP95Ms=percentile(first,.95),totalP95Ms=percentile(total,.95))
                        record['passed'] &= fresh and not data['failures'] and data['settingsPreserved'] and data['personalDataPreserved']
                        if not fresh:record['error']='Stale, incomplete or mismatched report: '+mode
                    else:record.update(passed=False,error='No device report: '+mode)
                summary['runs'].append(record);save()
            summary['status']='PASSED' if all(r.get('passed',True) for r in summary['runs']) else 'FAILED'
            if any(r.get('status')=='SKIPPED' for r in summary['runs']) and summary['status']=='PASSED': summary['status']='PARTIAL'
        except Exception as error:
            summary.update(status=summary['status'] if summary['status']=='DEVICE_UNAVAILABLE' else 'ERROR',error=str(error))
        finally:
            if system_trace_started:
                try:
                    code=system_trace_process.wait(timeout=55)
                    system_trace_output.close();system_trace_errors.close()
                    trace=folder/'system-trace.txt'
                    with trace.open('rb') as stream:header=stream.read(1024)
                    summary['systemTrace']={'file':trace.name,'bytes':trace.stat().st_size,'sha256':digest(trace),
                        'seconds':45,'categories':['gfx','view','dalvik'],
                        'complete':code==0 and trace.stat().st_size>1000 and b'TRACE:' in header}
                    if not summary['systemTrace']['complete']:raise RuntimeError('System trace not captured')
                    captured=json.loads((folder/(args.modes[0]+'.json')).read_text('utf8'))
                    summary['systemTrace']['markers']=verify_system_trace(trace,captured)
                except Exception as error:
                    if system_trace_process and system_trace_process.poll() is None:
                        system_trace_process.kill();system_trace_process.wait(timeout=5)
                    if system_trace_output:system_trace_output.close()
                    if system_trace_errors:system_trace_errors.close()
                    summary['status']='FAILED';summary['systemTraceError']=str(error)
            if provenance_started:
                try:
                    for package in (PACKAGE+'.test',PACKAGE):
                        code,_=execute([ADB,'-s',args.serial,'shell','am','force-stop',package],folder/('provenance-final-stop-'+package+'.log'))
                        if code:raise RuntimeError('Cannot enter provenance recovery process')
                    recovery_token=uuid.uuid4().hex
                    code,output=execute([ADB,'-s',args.serial,'shell','am','instrument','-w','-e','mode','personal-provenance-restore','-e','runToken',recovery_token,RUNNER],folder/'provenance-recovery.log')
                    target=folder/'provenance-recovery.json'
                    pulled,_=execute([ADB,'-s',args.serial,'pull',f'/sdcard/Android/data/{PACKAGE}/files/personal-provenance-restore/results.json',target],folder/'pull-provenance-recovery.log')
                    recovered=json.loads(target.read_text('utf8')) if pulled==0 and target.exists() else {}
                    ok=success(code,output) and recovered.get('runToken')==recovery_token and recovered.get('complete') is True and recovered.get('passed') is True and recovered.get('restorationVerified') is True
                    summary['provenanceRecovery']={'passed':ok}
                    if not ok:raise RuntimeError('Personal provenance recovery not verified')
                except Exception as error:
                    summary['provenanceRecovery']={'passed':False,'error':str(error)};summary['status']='FAILED'
            if provenance_ime is not None:
                try:
                    for package in (PACKAGE+'.test',PACKAGE):execute([ADB,'-s',args.serial,'shell','am','force-stop',package],folder/('provenance-close-'+package+'.log'))
                    code,_=execute([ADB,'-s',args.serial,'shell','ime','set',provenance_ime],folder/'provenance-ime-restore.log')
                    checked,ime=execute([ADB,'-s',args.serial,'shell','settings','get','secure','default_input_method'],folder/'provenance-ime-readback.log')
                    ok=code==0 and checked==0 and ime.strip()==provenance_ime
                    summary['provenanceImeRestored']=ok
                    if not ok:raise RuntimeError('Original emulator IME not restored')
                except Exception as error:
                    summary['provenanceImeRestored']=False;summary['status']='FAILED';summary['provenanceImeError']=str(error)
            if checkpoint_started:
                try:
                    restored=checkpoint('restore')
                    summary.setdefault('phoneCheckpoint',{})['restore']=restored
                    summary['phoneCheckpoint']['restored']=True
                except Exception as error:
                    summary.setdefault('phoneCheckpoint',{}).update(restored=False,error=str(error))
                    summary['status']='FAILED'
            summary['finished']=datetime.now(TZ).isoformat();save()
            lines=[f"# 空叶键盘每日测试 · {now:%Y-%m-%d}","",f"版本：{summary.get('version','未确认')}；设备：{summary.get('model',args.serial)}；状态：{summary['status']}","",
                   "首批回调和完整查询耗时是引擎指标，不是按键到屏幕显示的端到端延迟。","",
                   "| 项目 | 状态 | 用例 | 规则错误 | 待评审 | 首批 p50/p95 ms | 完整查询 p95 ms |","| --- | --- | --- | --- | --- | --- | --- |"]
            for run in summary['runs']:
                state=run.get('status','PASS' if run.get('passed') else 'FAIL')
                lines.append(f"| {run['name']} | {state} | {run.get('cases','—')} | {run.get('failures','—')} | {run.get('reviews','—')} | {run.get('firstBatchP50Ms','—')}/{run.get('firstBatchP95Ms','—')} | {run.get('totalP95Ms','—')} |")
            if summary.get('error'): lines += ['', '运行异常：'+summary['error']]
            (folder/'summary.md').write_text('\n'.join(lines)+'\n',encoding='utf8')
            (base/'latest.json').write_text(json.dumps({'directory':str(folder),'status':summary['status']},ensure_ascii=False,indent=2)+'\n',encoding='utf8')
            print('FINAL '+summary['status']+' '+str(folder/'summary.md'),flush=True)
        return 0 if summary['status']=='PASSED' else 1


if __name__=='__main__':
    raise SystemExit(main())
