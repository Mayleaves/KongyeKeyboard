"""快打逐帧对照。仅使用已有的合成输入框结果，不连接设备。

示例
python -X utf8 tools/pinyin41/compare_flow.py --before <旧版目录或逐项 JSON> --after <新版目录> --out build/pinyin41/flow-comparison
"""
import argparse
from collections import Counter, defaultdict
import json
import math
from pathlib import Path
from statistics import median

BASE = Path(__file__).resolve().parents[2] / 'build' / 'pinyin41'
RIGHT = {'zhongguo', 'shijian', 'juede', 'xiexie'}
WRONG = {'zhognguo', 'jeude', 'xieixe', 'jintain', 'sjabuhui', 'weihsi', 'shoyui'}
PREFIX = {'zhognguo': ('zhogn', 3), 'jeude': ('jeu', 1), 'edit': ('jeu', 1)}
# 在错拼样本中，也查验尚未进入错位字母的有效音节前缀。
VALID = {'zhognguo': 'zho', 'jeude': 'j', 'xieixe': 'xie', 'jintain': 'jintai',
         'weihsi': 'wei', 'shoyui': 'sho', 'sjabuhui': 'sj', 'nuhao': 'nuhao'}
EXPECTED = RIGHT | WRONG | {'nuhao', 'edit'}


def stat(values):
    data = sorted(x for x in values if x is not None)
    if not data:
        return {'n': 0, 'median': None, 'p95': None, 'min': None, 'max': None}
    return dict(n=len(data), median=median(data), p95=data[math.ceil(.95 * len(data))-1],
                min=data[0], max=data[-1])


def name(f):
    return f['top'][0]['word'] if f and f.get('top') else ''


def item(f):
    return f.get('top', [{}])[0] if f.get('top') else {}


def current(f):
    return f['stage'] in ('primary', 'final') and f['resolved'] == f['raw'] and bool(name(f))


def info(f):
    return {key:f[key] for key in ('t', 'raw', 'revision', 'stage', 'spelling', 'errors', 'swaps')} | {
        'first': name(f), 'n': item(f).get('n'), 'py': item(f).get('py')}


def boundaries(f):
    # 分隔位置按原键下标计算，不把分词符当成字母。
    return tuple(n - idx for idx,n in enumerate(i for i, ch in enumerate(f['spelling']) if ch == "'"))


def marker_checks(frames):
    """记录同一原始片段下标记/内部边界的消失再现，以及等待时的暂时消失。

    只考察重复出现的同一标记中间确有缺失的帧。原键一旦删入该音节，证据即失效。
    若候选的纠错解释变化但没有恢复，则不能把该变化统计为反复闪烁。
    """
    active = {}
    reappeared, transient = [], []
    for f in frames:
        raw = f['raw']
        for k in list(active):
            if not raw.startswith(k[2]):
                del active[k]
        shown = set()
        cuts = boundaries(f)
        for typ, end in (('swaps', 2), ('errors', 1)):
            for offset in f[typ]:
                through = next((cut for cut in cuts if cut >= offset + end), len(raw))
                # 不把某个后续音节的新增位当作消失。旧锚点按原按键与字母下标匹配。
                k = next((a for a in active if a[:2] == (typ,offset)), (typ,offset,raw[:through]))
                shown.add(k)
        for k, saved in list(active.items()):
            if k in shown:
                if saved['lost']:
                    reappeared.append(dict(kind=k[0], offset=k[1], anchor=k[2],
                        before=saved['last'], missing=saved['lost'], restored=info(f)))
                saved.update(last=info(f), lost=None)
            elif not saved['lost']:
                saved['lost'] = info(f)
                if f['stage'] == 'waiting':
                    transient.append(dict(kind=k[0], offset=k[1], anchor=k[2],
                        before=saved['last'], missing=info(f)))
        for k in shown:
            if current(f):
                active.setdefault(k, dict(last=info(f),lost=None))
    return reappeared, transient


def case(c, folder, mode, version):
    keys = c['keys']
    last = keys[-1]
    start = last['up']
    stop = c['beforeSelection']['t']
    action = c['action']
    short = action in ('quick','hold','space')
    kindex = {k['revision']:k for k in keys}
    if len(kindex) != len(keys):
        raise ValueError('按键代次重复 ' + c['id'])
    frames = [f for f in c['frames'] if f['revision'] in kindex and f['t']<=stop
              and f['raw'] == kindex[f['revision']]['raw'] and f['raw']]
    by_rev = defaultdict(list)
    for f in frames:
        by_rev[f['revision']].append(f)
    if not by_rev[last['revision']]:
        raise ValueError('末键没有绘制 ' + c['id'])
    gaps = [b['t']-a['t'] for a,b in zip(keys, keys[1:]) if a['part']==b['part']]
    draw = []
    key_candidate = []
    spelling_changes, reversals, lost = [], [], []
    for k in keys:
        rows = by_rev[k['revision']]
        if not rows:
            lost.append(k['raw'])
            continue
        draw.append(rows[0]['t']-k['up'])
        matched = next((f for f in rows if current(f)), None)
        if matched:
            key_candidate.append(matched['t']-k['up'])
        history = []
        for f in rows:
            if history and f['spelling'] == history[-1]['spelling']:
                continue
            if history:
                spelling_changes.append([info(history[-1]),info(f)])
            if any(r['spelling']==f['spelling'] for r in history):
                reversals.append([info(history[-2]),info(history[-1]),info(f)])
            history.append(f)
    # 逐次更新逻辑中必须始终保留原键。上屏后的帧在独立的选词校验中检查。
    raw_errors = [info(f) for f in frames if f['raw']!=f['spelling'].replace("'","")]
    key_errors = [dict(raw=k['raw'], spelling=k['spelling'], t=k['t']) for k in keys
                  if k['raw']!=k['spelling'].replace("'","")]
    # 正确组全串，编辑组修改成功后以及错拼组尚未错位的明确合法部分。
    def valid(f):
        if action=='edit':
            return kindex[f['revision']]['part'] == 4 or f['raw']=='j'
        if action=='off':
            return True
        return c['raw'] in RIGHT or VALID.get(c['raw'],'').startswith(f['raw'])
    unexpected = [info(f) for f in frames if valid(f) and (f['errors'] or f['swaps'])]
    flicker, lost_pending = marker_checks(frames)
    prefix_bad, split_bad, edit_bad = [], [], []
    prefix_seen = prefix_checked = prefix_windows = 0
    if c['id'] in PREFIX:
        frag, offset = PREFIX[c['id']]
        observed = False
        for f in frames:
            if not f['raw'].startswith(frag):
                observed = False
                if action=='edit' and kindex[f['revision']]['part']>=3 and f['swaps']:
                    edit_bad.append(info(f))
                continue
            if offset in f['swaps']:
                if not observed:
                    prefix_windows+=1
                observed = True
                prefix_seen += 1
            if observed:
                prefix_checked+=1
                if offset not in f['swaps']:
                    prefix_bad.append(info(f))
                if f['spelling'].split("'")[0]!=frag:
                    split_bad.append(info(f))
    tail = by_rev[last['revision']]
    good = [f for f in tail if current(f)]
    final = [f for f in good if f['stage']=='final']
    if not good or (not short and not final and not (c.get('unchangedDraw') and c['beforeSelection']['stage']=='final')):
        raise ValueError('缺少当前代候选 ' + c['id'])
    stable = good[-1]
    for f in reversed(good):
        if name(f)!=name(good[-1]):
            break
        stable=f
    old = [f for f in tail if f['stage']=='waiting' and name(f)]
    def changes(seq):
        return [dict(atMs=b['t']-start, before=name(a), after=name(b),
                     stages=[a['stage'], b['stage']], fromN=item(a).get('n'), toN=item(b).get('n'))
                for a,b in zip(seq, seq[1:]) if name(a)!=name(b)]
    visible = changes([f for f in tail if name(f)])
    switches = changes(good)
    switch500 = [z for z in switches if z['atMs']<=500]
    visible500 = [z for z in visible if z['atMs']<=500]
    pending_count = sum(f['stage']=='waiting' and bool(name(f)) for f in frames)
    sel=c.get('selected')
    matches=None
    if sel:
        suffix = c['raw'][sel['n']:]
        matches = (c['actual']==sel['word'] and c['remaining']=='') if not suffix else (
            c['actual']=='' and c['remaining']==suffix and c['afterSpelling'].startswith(sel['word']))
        if matches!=c['matchesDown']:
            raise ValueError('点击消费证据不一致 ' + c['id'])
    return dict(folder=folder, version=version, mode=mode, id=c['id'], action=action, raw=c['raw'],
        target=c['target'], interval=c['intervalMs'], group=('正确' if c['raw'] in RIGHT else
        '指定错拼' if c['raw'] in WRONG else '邻键补充') if action=='target' else action,
        keyCount=len(keys),gaps=gaps,keyToDrawMs=draw,keyToCandidateMs=key_candidate,
        overwritten=lost, keyWorkMs=[k['after']-k['up'] for k in keys], frameCount=len(frames),
        unexpectedMarks=unexpected, rawErrors=raw_errors,keyErrors=key_errors,
        spellingChanges=spelling_changes, spellingReturns=reversals,
        markerReturns=flicker, markerLostWhileWaiting=lost_pending, pendingOldFrames=pending_count,
        prefixWindows=prefix_windows, prefixCheckedFrames=prefix_checked, prefixMarkFrames=prefix_seen,
        prefixMissing=prefix_bad, prefixSplit=split_bad, editStale=edit_bad,
        lastToDrawMs=tail[0]['t']-start, lastToCandidateMs=good[0]['t']-start,
        lastToStableMs=stable['t']-start if final else None,
        lastToFinalMs=final[0]['t']-start if final else None, observedThroughMs=stop-start,
        lastWaitingOldFrames=len(old), oldHead=name(old[0]) if old else '', firstStage=good[0]['stage'],
        firstWord=name(good[0]), finalWord=name(final[0]) if final else None, firstRank=good[0].get('rank'),
        switches=switches, visibleSwitches=visible, switches500=switch500, visibleSwitches500=visible500,
        rank=c.get('rank'), chosen=sel, actual=c['actual'], consumed=c.get('consumed'),remaining=c['remaining'],
        matchesDown=matches, releaseTop=c.get('releaseTop'), downPending=c.get('downPending'),
        upPending=c.get('upPending'), method=c['method'], afterSpelling=c['afterSpelling'],
        targetCommitted=c['actual']==c['target'] and not c['remaining'] if action in ('target','edit') else None,
        targetCandidate=c.get('targetCandidate'), selectionMs=c.get('down',stop)-start,
        crossesRefresh=c.get('downPending') is True and c.get('upPending') is False,
        changesUnderFinger=bool(sel and c.get('releaseTop') and sel['word']!=c['releaseTop']))


def summary(records):
    counts = {key:sum(len(r[key]) for r in records) for key in (
        'unexpectedMarks','rawErrors','keyErrors','overwritten','spellingChanges','spellingReturns',
        'markerReturns','markerLostWhileWaiting','prefixMissing','prefixSplit','editStale',
        'switches500','visibleSwitches500','switches','visibleSwitches')}
    counts.update({key:sum(r[key] for r in records) for key in (
        'frameCount','keyCount','prefixCheckedFrames','prefixMarkFrames','pendingOldFrames',
        'lastWaitingOldFrames','crossesRefresh','changesUnderFinger')})
    counts.update(markedCases=sum(bool(r['unexpectedMarks']) for r in records),
                  oldLastCases=sum(bool(r['lastWaitingOldFrames']) for r in records),
                  firstPrimary=sum(r['firstStage']=='primary' for r in records),
                  hit=sum(bool(r['rank']) for r in records), firstHit=sum(bool(r['firstRank']) for r in records),
                  onTarget=sum(r['targetCommitted'] is True for r in records),
                  clicked=sum(r['matchesDown'] is not None for r in records),
                  committedAsDown=sum(r['matchesDown'] is True for r in records),
                  methods=dict(Counter(r['method'] for r in records)),
                  swapsReappeared=sum(s['kind']=='swaps' for r in records for s in r['markerReturns']),
                  redsReappeared=sum(s['kind']=='errors' for r in records for s in r['markerReturns']))
    times = {key:stat(t for r in records for t in r[key]) for key in
             ('gaps','keyWorkMs','keyToDrawMs','keyToCandidateMs')}
    times.update({key:stat(r[key] for r in records) for key in (
        'lastToDrawMs','lastToCandidateMs','lastToStableMs','lastToFinalMs','selectionMs')})
    return dict(cases=len(records),**counts,**times)


def collect(paths):
    rows=[]
    sources=[]
    tokens=set()
    labels=Counter()
    for arg in paths:
        p=Path(arg)
        files=sorted(p.glob('flow-*.json')) if p.is_dir() else [p]
        if not files:
            raise FileNotFoundError(str(p))
        for f in files:
            s=json.loads(f.read_text(encoding='utf-8-sig'))
            folder=f.parent.name
            mode=s['mode']
            if not all(s.get(k) is True for k in ('complete','passed','settingsPreserved','personalDataPreserved','statsDataPreserved')):
                raise ValueError('未通过采集完整性与恢复检查 '+str(f))
            if s['runToken'] in tokens:
                raise ValueError('重复的运行标识 '+str(f))
            tokens.add(s['runToken'])
            if s['mixed'] or not s['abbreviations'] or not s['feedback'] or not s['fuzzyRules']:
                raise ValueError('纠错环境与预设不符 '+str(f))
            if mode!='flow-actions' and {x['id'] for x in s['cases']}!=EXPECTED:
                raise ValueError('缺少输入案例 '+str(f))
            hostfile=f.parent/'summary.json'
            host=json.loads(hostfile.read_text('utf-8-sig')) if hostfile.exists() else {}
            rec=next((r for r in host.get('runs',[]) if r.get('name')==mode),{})
            source=dict(folder=folder,mode=mode,version=s['appVersion'],process=s['pid'],
                        token=s['runToken'],hostGroupStatus=host.get('status'),
                        hostModePassed=rec.get('passed'),appSha256=host.get('apkSha256'),
                        testSha256=host.get('testApkSha256'),fuzzyRules=s['fuzzyRules'],
                        geometry={k:s['sync'][k] for k in ('barWidth','barHeight','barY')})
            sources.append(source)
            for c in s['cases']:
                if not c['passed'] or c['mask']!=(0 if c['action']=='off' else 3):
                    raise ValueError('用例失败或开关不符 '+str(f)+' '+c['id'])
                r=case(c, folder,mode,s['appVersion'])
                r['label']=mode+'@'+r['id']
                labels[r['label']]+=1
                r['repeat']=labels[r['label']]
                rows.append(r)
    groups=defaultdict(list)
    for r in rows:
        if r['action']=='target':
            groups['常规'].append(r)
            groups[str(r['interval'])+' ms'].append(r)
        groups[r['group']].append(r)
    return dict(sources=sources,summary={k:summary(v) for k,v in groups.items()},records=rows)


def pairs(before, after):
    def label(r):
        return (r['label'],r['repeat'],r['interval'])
    b={label(r):r for r in before['records']}
    a={label(r):r for r in after['records']}
    matched=[]
    for k in sorted(a.keys() & b.keys()):
        x,y=b[k],a[k]
        matched.append(dict(label=k[0],repeat=k[1],interval=k[2],group=y['group'],action=y['action'],
            rank=[x['rank'],y['rank']], finalWord=[x['finalWord'],y['finalWord']],
            target=[x['targetCommitted'],y['targetCommitted']], matchesDown=[x['matchesDown'],y['matchesDown']],
            firstStage=[x['firstStage'],y['firstStage']],
            changedRank=x['rank']!=y['rank'],changedFirst=x['finalWord']!=y['finalWord'],
            **{key:(y[key]-x[key]) if None not in (x[key],y[key]) else None for key in
               ['lastToDrawMs','lastToCandidateMs','lastToStableMs','lastToFinalMs']}))
    agg=defaultdict(list)
    for r in matched:
        if r['action']=='target':
            for key in ['常规', r['group'],str(r['interval'])+' ms']:
                agg[key].append(r)
    return dict(beforeOnly=sorted(b.keys()-a.keys()),afterOnly=sorted(a.keys()-b.keys()),
        records=matched,pairedDifferences={k:{m:stat(r[m] for r in rs) for m in
            ['lastToDrawMs','lastToCandidateMs','lastToStableMs','lastToFinalMs']} for k,rs in agg.items()})


def md(data):
    lines=['# 快打逐帧核对','',
           '全部用时均为毫秒。表内成对数字按中位数 / P95 排列，P95 取升序第 ⌈0.95×样本数⌉ 项。'
           '用抬键到输入法视图开始绘制的时间衡量响应。该时间不含系统合成和屏幕扫描。','',
           '每档常规组有七条指定错拼、四条正确全拼和一条邻键补充。编辑、快点、按住、空格及设置对照另列。'
           '单键按实际抬键时间与相同输入代次的第一帧配对。待绘制时已被下一键覆盖的项目单列。'
           '键距按相邻按下时刻计算，主动停顿的编辑分段之间不计入。','']
    def val(x):
        return '—' if x is None else f'{x:g}'
    def metric(s):
        return val(s['median'])+' / '+val(s['p95']) if s['n'] else '—'
    labels={'before':'修改前','after':'修改后'}
    groups=['常规','35 ms','50 ms','70 ms','指定错拼','正确','邻键补充','edit']
    for key,title in labels.items():
        if key not in data:
            continue
        section=data[key]
        lines+=['## '+title, '']
        for s in section['sources']:
            note='通过' if s['hostModePassed'] else '主机汇总未确认'
            more='，整组状态 '+str(s['hostGroupStatus']) if s['hostGroupStatus']!='PASSED' else ''
            lines+=[f"- {s['version']} · {s['folder']} · {s['mode']} · 采集{note}{more}"]
        lines+=['','| 分组 | 条数 | 实际键距 | 按键处理 | 单键至拼音帧 | 被覆盖键数 | 末键至首批可选 | 末键至首选稳定 | 末键至精排 |',
                '|---|---:|---:|---:|---:|---:|---:|---:|---:|']
        for g in groups:
            s=section['summary'].get(g)
            if not s:
                continue
            lines+=[f"| {g} | {s['cases']} | {metric(s['gaps'])} | {metric(s['keyWorkMs'])} | {metric(s['keyToDrawMs'])} | "
                    f"{s['overwritten']} / {s['keyCount']} | {metric(s['lastToCandidateMs'])} | "
                    f"{metric(s['lastToStableMs'])} | {metric(s['lastToFinalMs'])} |"]
        lines+=['','| 分组 | 误标帧 | 箭头 / 波浪线闪回 | 已确认箭头缺失 / 检查帧 | 前段重拆帧 | 同串换分音 / 回跳 | 末键旧候选帧 | 500 ms 换首选（含旧 / 同代） | 命中 / 上屏 / 总数 |',
                '|---|---:|---:|---:|---:|---:|---:|---:|---:|']
        for g in groups:
            s=section['summary'].get(g)
            if not s:
                continue
            lines+=[f"| {g} | {s['unexpectedMarks']} | {s['swapsReappeared']} / {s['redsReappeared']} | "
                    f"{s['prefixMissing']} / {s['prefixCheckedFrames']} | {s['prefixSplit']} | "
                    f"{s['spellingChanges']} / {s['spellingReturns']} | {s['lastWaitingOldFrames']} | "
                    f"{s['visibleSwitches500']} / {s['switches500']} | {s['hit']} / {s['onTarget']} / {s['cases']} |"]
        lines+=['','| 输入 | 档位 | 首选轨迹（仅变化时列出） | 首批 | 稳定 | 精排 | 目标名次 | 上屏 | 方式 |',
                '|---|---:|---|---:|---:|---:|---:|---|---|']
        for r in section['records']:
            if r['action'] not in ('target','edit'):
                continue
            head=(r['oldHead']+'（旧）') if r['oldHead'] else r['firstWord']
            chain=' → '.join([head]+[str(x['after'])+'（+'+str(x['atMs'])+'）' for x in r['visibleSwitches']])
            lines+=[f"| {r['id']} | {r['interval']} | {chain} | {r['lastToCandidateMs']} | {r['lastToStableMs']} | "
                    f"{r['lastToFinalMs']} | {r['rank']} | {r['actual']} | {r['method']} |"]
        actions=[r for r in section['records'] if r['action'] not in ('target','edit')]
        if actions:
            lines+=['','| 动作 | 档位 | 按下所选 / 消费 | 松手时首词 | 跨精排 | 实际上屏 | 余键 | 符合按下 |',
                    '|---|---:|---|---|---|---|---|---|']
            for r in actions:
                selected=r['chosen'] or {}
                lines+=[f"| {r['id']} | {r['interval']} | {selected.get('word','')} / {selected.get('n','')} | "
                        f"{r['releaseTop'] or ''} | {'是' if r['crossesRefresh'] else '—'} | "
                        f"{r['actual']} | {r['remaining']} | "+{True:'是',False:'否',None:'—'}[r['matchesDown']]+' |']
        lines+=['']
    if 'pairs' in data:
        p=data['pairs']
        lines+=['## 配对差','',
                '各项目先以同一档位、同一输入、同一次序的修改后减修改前，再统计差值。负数表示修改后耗时较短。','',
                '| 分组 | 对数 | 末键至拼音帧 | 首批可选 | 首选稳定 | 精排 |',
                '|---|---:|---:|---:|---:|---:|']
        for g in groups:
            if g in p['pairedDifferences']:
                row=p['pairedDifferences'][g]
                lines+=[f"| {g} | {row['lastToDrawMs']['n']} | "+' | '.join(metric(s) for s in row.values())+' |']
        lines+=['',f"仅修改前有 {len(p['beforeOnly'])} 条，仅修改后有 {len(p['afterOnly'])} 条。",'']
    lines+=['## 判定范围','',
            '- 首批可选取当前原键和当前代次首个有内容的候选帧，精排先出现时直接采用精排。稳定时间取最后一次变成最终首词的时刻，观察截止选词前。首选轨迹含所有观察到的换词，包括超过 500 毫秒的换词。',
            '- 500 毫秒内的换首选分别统计包含等待阶段旧页和只看同代候选的结果。按首词文字比较。同一串内从旧词到新词只统计末键后确有旧词绘制的项目。',
            '- 误标统计正确全拼、编辑改正后和错拼尚未错位的已知合法片段。闪回要求相同原键前段同一位置的标记消失后再次出现。只消失未恢复的项目另存 markerLostWhileWaiting，不直接认定为闪回。',
            '- 前段另对 zhogn 与 jeu 检查。首次在画面出现正确箭头后，直到删入错位音节才解除检查。此前还没显示过箭头的帧不计入缺失。没有观察到对应标记时分母为零。',
            '- 同一原键换分音统计单次代次内分隔变化，回跳另要求恢复为此前出现过的分音。帧数受实际绘制次数影响，不能推算每帧实际显示时长。',
            '- touch 表示候选栏触摸，index 表示列表外使用选词接口。动作的按下匹配按当时的词、消费长度和余键检查。空格在首批仅匹配前缀时可能等待最终结果，须单独核对。']
    return '\n'.join(lines)+'\n'


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--before', nargs='+',required=True)
    parser.add_argument('--after', nargs='+')
    parser.add_argument('--out',type=Path,default=BASE/'flow-comparison')
    args=parser.parse_args()
    out=args.out
    data={'before':collect(args.before)}
    if args.after:
        data['after']=collect(args.after)
        sources=data['before']['sources']+data['after']['sources']
        if any(s['geometry']!=sources[0]['geometry'] or s['fuzzyRules']!=sources[0]['fuzzyRules'] for s in sources):
            raise ValueError('候选栏尺寸、位置或模糊音设置不同，无法逐帧对照')
        data['pairs']=pairs(data['before'],data['after'])
    report=md(data)
    out.parent.mkdir(parents=True,exist_ok=True)
    out.with_suffix('.json').write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n',encoding='utf8')
    out.with_suffix('.md').write_text(report,encoding='utf8')
    for key in ('before','after'):
        if key in data:
            for g,q in data[key]['summary'].items():
                print(key,g,q['cases'],'误标',q['unexpectedMarks'],'箭头/红线闪回',q['swapsReappeared'],q['redsReappeared'],
                      '失箭头',q['prefixMissing'],'/',q['prefixCheckedFrames'],'重拆',q['prefixSplit'],'上屏匹配',
                      q['committedAsDown'],'/',q['clicked'],'绘制/首批/稳定',q['keyToDrawMs']['median'],
                      q['lastToCandidateMs']['median'],q['lastToStableMs']['median'])
    print(out.with_suffix('.md'))


if __name__ == '__main__':
    main()
