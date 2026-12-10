package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Corrected whole-input first choices commit through the actual protected IME. */
object FastSpellingUiRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false)
    fun runReported(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,true)
    fun runEnglishPriority(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,true)
    fun runBackfill(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,true)
    private fun execute(i:Instrumentation,token:String,authorized:Boolean,reportedOnly:Boolean,englishOnly:Boolean=false,backfillOnly:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_") || authorized)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val personal=hash();val rows=JSONArray();var error="";var live:KongyeIME?=null;var diagnostic=JSONObject()
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var r:Any?=null;var e:Throwable?=null;i.runOnMainSync {try{r=f()}catch(t:Throwable){e=t}};e?.let {throw it};return r as T}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {tree(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::tree)
        fun safe() {val info=checkNotNull(live).currentInputEditorInfo;check(info?.packageName==ctx.packageName+".test" && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)}
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+30000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(30)};error("Timed out: $label")}
        val seq=KongyeIME::class.java.getDeclaredField("seq").apply {isAccessible=true}
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply {isAccessible=true}
        val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply {isAccessible=true}
        val candidates=KongyeIME::class.java.getDeclaredField("cands").apply {isAccessible=true}
        @Suppress("UNCHECKED_CAST") fun words()=candidates.get(live) as List<Cand>
        try {
            prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(Prefs.ABBR,true).putBoolean(Prefs.ZH,true).putBoolean(Prefs.FLOAT,false)
                .putString(Prefs.LAYOUT,"26").putBoolean(Prefs.VAULT,false).putBoolean(V3Prefs.STATS_ENABLED,false)
                .putBoolean(V3Prefs.CORRECTION_ENABLED,true).putBoolean(V3Prefs.CORRECT_NEAR,true).putBoolean(V3Prefs.CORRECT_SWAP,true).putBoolean(V3Prefs.CORRECT_EXTRA,false).putBoolean(V3Prefs.CORRECT_MISSING,false).putBoolean(V3Prefs.FUZZY_ENABLED,false).commit()
            Lexicon.load(ctx);PinyinEngine.initialize(ctx)
            val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            // Request the keyboard before typing; the form's ordinary 600ms
            // delayed show can otherwise restart input after the first letters.
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0")).use {it.readBytes()}
            waitFor("independent IME"){views().filterIsInstance<KeyboardView>().any {it.isShown&&!it.preview&&(it.listener as? KongyeIME)?.let {v->v.isInputViewShown&&v.currentInputConnection!=null&&v.currentInputEditorInfo?.packageName==ctx.packageName+".test"}==true}}
            i.waitForIdleSync()
            live=ui {views().filterIsInstance<KeyboardView>().first {it.isShown&&!it.preview}.listener as KongyeIME}
            SpellingAssist.configure(ctx)
            if(backfillOnly) {
                val choices=listOf(listOf("shoyui","手艺","3"),listOf("shoyui","手艺","15"),listOf("qianiy","歉意","3"),listOf("qianiy","歉意","15"),listOf("shlili","示例","15"))
                val itemField=CandFlowView::class.java.getDeclaredField("items").apply{isAccessible=true}
                val boxesField=CandFlowView::class.java.getDeclaredField("boxes").apply{isAccessible=true}
                for(p in choices) {
                    val raw=p[0];val target=p[1];val mask=p[2].toInt();val keys=raw.map(Char::toString)
                    ui{safe();if(views().any{it is ExpandedCandidates&&it.isShown})live!!.onExpand()
                        prefs.edit().putBoolean(V3Prefs.CORRECT_NEAR,mask and 1!=0).putBoolean(V3Prefs.CORRECT_SWAP,mask and 2!=0).putBoolean(V3Prefs.CORRECT_EXTRA,mask and 4!=0).putBoolean(V3Prefs.CORRECT_MISSING,mask and 8!=0).commit();SpellingAssist.configure(ctx)
                        live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                    waitFor("$raw backfilled candidate"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                    val ordinary=ui{safe();check(seq.get(live)==keys);words().indexOfFirst{it.w==target&&it.n==raw.length}+1}
                    check(ordinary>0){"Backfilled word absent from ordinary candidates: $raw"}
                    ui{safe();live!!.onExpand()};waitFor("$raw expanded backfill"){safe();views().any{it is ExpandedCandidates&&it.isShown}&&resolved.get(live)==keys&&!pending.getBoolean(live)}
                    val rank=ui{safe();check(seq.get(live)==keys);words().indexOfFirst{it.w==target&&it.n==raw.length}+1};check(rank>0)
                    @Suppress("UNCHECKED_CAST") val grid=ui{views().filterIsInstance<CandFlowView>().first{it.isShown&&target in (itemField.get(it)as List<String>)}}
                    waitFor("$target grid layout"){safe();@Suppress("UNCHECKED_CAST")val items=itemField.get(grid)as List<String>;@Suppress("UNCHECKED_CAST")val boxes=boxesField.get(grid)as List<android.graphics.RectF>;boxes.size==items.size&&target in items}
                    ui{safe();@Suppress("UNCHECKED_CAST")val items=itemField.get(grid)as List<String>;@Suppress("UNCHECKED_CAST")val boxes=boxesField.get(grid)as List<android.graphics.RectF>;grid.requestRectangleOnScreen(android.graphics.Rect().apply{boxes[items.indexOf(target)].roundOut(this)},true)}
                    waitFor("$target visible grid cell"){safe();@Suppress("UNCHECKED_CAST")val items=itemField.get(grid)as List<String>;@Suppress("UNCHECKED_CAST")val boxes=boxesField.get(grid)as List<android.graphics.RectF>;val rect=android.graphics.Rect();grid.getLocalVisibleRect(rect)&&rect.contains(boxes[items.indexOf(target)].centerX().toInt(),boxes[items.indexOf(target)].centerY().toInt())}
                    ui{safe();@Suppress("UNCHECKED_CAST")val items=itemField.get(grid)as List<String>;@Suppress("UNCHECKED_CAST")val boxes=boxesField.get(grid)as List<android.graphics.RectF>;val box=boxes[items.indexOf(target)];val time=SystemClock.uptimeMillis()
                        for((action,at)in listOf(android.view.MotionEvent.ACTION_DOWN to time,android.view.MotionEvent.ACTION_UP to time+30)){val event=android.view.MotionEvent.obtain(time,at,action,box.centerX(),box.centerY(),0).apply{source=android.view.InputDevice.SOURCE_TOUCHSCREEN};try{check(grid.dispatchTouchEvent(event))}finally{event.recycle()}}}
                    waitFor("$raw backfill complete commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(30,0)?.toString()==target}
                    ui{safe();repeat(target.codePointCount(0,target.length)){live!!.onKey(Key(Kind.DEL))}};waitFor("$raw backfill delete"){safe();live!!.currentInputConnection?.getTextBeforeCursor(30,0).isNullOrEmpty()}
                    rows.put(JSONObject().put("input",raw).put("target",target).put("mask",mask).put("ordinaryRank",ordinary).put("expandedRank",rank).put("selectedVisibleGridCell",true).put("rawPreserved",true).put("passed",true))
                    i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
                }
            } else if(englishOnly) {
                ui{safe();prefs.edit().putBoolean(V3Prefs.RECOGNIZE_ENGLISH,true).putBoolean(V3Prefs.MIXED,false).putBoolean(V3Prefs.SYMBOLS,true).commit()}
                val choices=listOf("fan" to "饭","fan" to "fan","man" to "慢","man" to "man","can" to "餐","can" to "can","pan" to "盘","pan" to "pan",
                    "hello" to "hello","github" to "GitHub","jia" to "+","jian" to "−","jian" to "-","cheng" to "×","chu" to "÷")
                for((raw,target)in choices) {
                    val keys=raw.map(Char::toString)
                    ui{safe();live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                    waitFor("$raw English/Chinese ordering"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                    val snapshot=ui {safe();check(seq.get(live)==keys){"Recognition changed raw input"};val cs=words();val index=cs.indexOfFirst{it.w==target&&it.n==raw.length};check(index>=0){"Missing $raw → $target"}
                        val englishAt=cs.indexOfFirst{it.inputDisplay==raw&&it.py.isNullOrEmpty()&&it.w.equals(raw,true)}
                        val chinese=cs.filter{it.n==raw.length&&!it.correction&&it.py.orEmpty().replace(" ","")==raw&&it.w.codePoints().anyMatch{cp->Character.UnicodeScript.of(cp)==Character.UnicodeScript.HAN}}.take(3)
                        val overlap=raw in setOf("fan","man","can","pan")
                        check(!overlap||chinese.size==3&&englishAt>=0&&chinese.all{cs.indexOf(it)<englishAt}){"Recognized English displaced top Chinese: $raw"}
                        check(raw !in setOf("hello","github")||index==0){"Real English lost first position"}
                        val row=JSONObject().put("input",raw).put("target",target).put("targetRank",index+1).put("englishRank",englishAt+1).put("first",JSONArray(cs.take(12).map{it.w})).put("passed",true)
                        if(raw in setOf("hello","github"))live!!.onKey(Key(Kind.SPACE))else live!!.onCandidate(index)
                        row
                    }
                    waitFor("$raw recognition commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(30,0)?.toString()==target}
                    ui{safe();repeat(target.codePointCount(0,target.length)){live!!.onKey(Key(Kind.DEL))}}
                    waitFor("$raw recognition delete"){safe();live!!.currentInputConnection?.getTextBeforeCursor(30,0).isNullOrEmpty()}
                    rows.put(snapshot);i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
                }
            } else if(reportedOnly) {
                fun snapshot(raw:String,target:String,phase:String,stage:String) {ui{safe();check(live!!.isInputViewShown){"IME hidden during reported choice"};val cs=words();val rank=cs.indexOfFirst{it.w==target&&it.n==raw.length}+1
                    val valid=stage=="committed"||rank>0&&(stage!="settled"||rank<=10)
                    rows.put(JSONObject().put("input",raw).put("target",target).put("phase",phase).put("stage",stage).put("rank",rank).put("abbreviation",prefs.getBoolean(Prefs.ABBR,true))
                        .put("correctionFlags",SpellingAssist.correctionFlags).put("fuzzy",JSONArray(Lexicon.fuzzyRules.toList())).put("first",JSONArray(cs.take(16).map{it.w}))
                        .put("details",JSONArray().apply{cs.take(60).forEach{c->put(JSONObject().put("word",c.w).put("consumed",c.n).put("reading",c.py).put("correction",c.correction).put("schema",c.nativeChoice?.schema).put("raw",c.nativeChoice?.raw).put("source",c.nativeChoice?.source))}}).put("passed",valid))
                    check(valid){"Missing complete/on-page $raw → $target in $phase/$stage"}
                    if(stage!="committed")check(seq.get(live)==raw.map(Char::toString)){"Raw input changed"}
                }}
                for(phase in listOf("current","abbr-on-fuzzy-off","abbr-off-fuzzy-off")) {
                    ui{safe();val edit=prefs.edit();for((key,fallback)in listOf(V3Prefs.CORRECTION_ENABLED to true,V3Prefs.CORRECT_NEAR to true,V3Prefs.CORRECT_SWAP to true,V3Prefs.CORRECT_EXTRA to false,V3Prefs.CORRECT_MISSING to false))edit.putBoolean(key,saved[key]as?Boolean?:fallback)
                        val fuzzy=saved[Prefs.FUZZY]as?String?:"";edit.putString(Prefs.FUZZY,fuzzy).putBoolean(V3Prefs.FUZZY_ENABLED,phase=="current"&&(saved[V3Prefs.FUZZY_ENABLED]as?Boolean?:fuzzy.isNotEmpty()))
                            .putBoolean(Prefs.ABBR,if(phase=="current")saved[Prefs.ABBR]as?Boolean?:true else phase=="abbr-on-fuzzy-off").commit()
                        SpellingAssist.configure(ctx);Lexicon.fuzzyRules=Prefs.fuzzy(ctx)}
                    for((raw,target)in listOf("jia" to "+","jiahao" to "+","jian" to "−","jianhao" to "−","jian" to "-","cheng" to "×","chenghao" to "×","chu" to "÷","chuhao" to "÷","fan" to "饭")) {
                        val keys=raw.map(Char::toString)
                        ui{safe();if(views().any{it is ExpandedCandidates&&it.isShown})live!!.onExpand();live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                        waitFor("$phase/$raw settled"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)};snapshot(raw,target,phase,"settled")
                        if(raw=="fan") {
                            ui{safe();live!!.onExpand()};waitFor("fan expanded"){safe();views().any{it is ExpandedCandidates&&it.isShown}&&resolved.get(live)==keys&&!pending.getBoolean(live)};snapshot(raw,target,phase,"expanded")
                            ui{safe();val page=views().filterIsInstance<ExpandedCandidates>().first{it.isShown};check(tree(page).filterIsInstance<android.widget.TextView>().first{it.contentDescription=="选择拼音 fan"}.performClick())};snapshot(raw,target,phase,"selected-fan")
                        }
                        ui{safe();live!!.onCandidate(words().indexOfFirst{it.w==target&&it.n==raw.length})}
                        waitFor("$raw complete commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(30,0)?.toString()==target};snapshot(raw,target,phase,"committed")
                        ui{safe();live!!.onKey(Key(Kind.DEL))};waitFor("$raw delete"){safe();live!!.currentInputConnection?.getTextBeforeCursor(30,0).isNullOrEmpty()}
                        i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
                    }
                }
            } else {
            for(strategy in listOf("space","tap","immediate-space"))for((raw,target) in listOf("hahhazhneshikexiao" to "哈哈哈真是可笑","jinttianqizmy" to "今天天气怎么样","shyru" to "输入","jintain" to "今天")) {
                if(strategy=="immediate-space"&&raw !in listOf("hahhazhneshikexiao","jinttianqizmy"))continue
                val immediate=strategy=="immediate-space"
                val keys=raw.map(Char::toString)
                ui {safe();live!!.onKey(Key(Kind.RESET));raw.forEach {live!!.onKey(Key(Kind.LETTER,it.toString()))};if(immediate)live!!.onKey(Key(Kind.SPACE))}
                var before="queued confirmation"
                if(!immediate) {
                    waitFor("$raw live settled"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                    before=ui {words().first().w}
                    ui {
                        safe();check(words().first().let{it.w==target&&it.n==raw.length}){"Incorrect first or consumption"}
                        if(strategy=="tap")live!!.onCandidate(0)else live!!.onKey(Key(Kind.SPACE))
                    }
                }
                waitFor("$raw committed without suffix"){safe();(seq.get(live) as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(80,0)?.toString()==target}
                ui {safe();repeat(target.codePointCount(0,target.length)){live!!.onKey(Key(Kind.DEL))}}
                waitFor("$raw backspace"){safe();live!!.currentInputConnection?.getTextBeforeCursor(80,0).isNullOrEmpty()}
                // These are independent editors' commit/delete scenarios. Drain
                // asynchronous selection callbacks from the previous commit;
                // no delay is added within typing or before immediate SPACE.
                i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
                rows.put(JSONObject().put("input",raw).put("target",target).put("originalFirst",before).put("strategy",strategy).put("betweenScenarioQuiescenceMs",150).put("passed",true))
            }

            // Additional single-slip families use explicit target taps: an
            // ambiguous valid spelling must keep its original first choice.
            for((raw,target) in listOf("shijan" to "时间","xiexe" to "谢谢","bainji" to "编辑",
                "cehsi" to "测试","pengyiu" to "朋友","kuaule" to "快乐",
                "zhongwn" to "中文","xianzia" to "现在","jianpqn" to "键盘")) {
                // Factory near+swap, adding only the missing-letter switch for
                // the three missing-letter cases; extra-letter repair stays off.
                val missing=raw in listOf("shijan","xiexe","zhongwn")
                ui {prefs.edit().putBoolean(V3Prefs.CORRECT_EXTRA,false).putBoolean(V3Prefs.CORRECT_MISSING,missing).commit();SpellingAssist.configure(ctx)}
                val keys=raw.map(Char::toString)
                ui {safe();live!!.onKey(Key(Kind.RESET));raw.forEach {live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                waitFor("$raw corrected alternatives"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                val rank=ui {
                    safe();check((seq.get(live) as List<*>)==keys){"Correction rewrote raw input"}
                    val index=words().indexOfFirst{it.w==target&&it.n==raw.length}
                    check(index>=0){"Missing whole-input alternative: $raw -> $target"}
                    live!!.onCandidate(index);index+1
                }
                waitFor("$raw selected without suffix"){safe();(seq.get(live) as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(80,0)?.toString()==target}
                ui {safe();repeat(target.codePointCount(0,target.length)){live!!.onKey(Key(Kind.DEL))}}
                waitFor("$raw selected backspace"){safe();live!!.currentInputConnection?.getTextBeforeCursor(80,0).isNullOrEmpty()}
                i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
                rows.put(JSONObject().put("input",raw).put("target",target).put("strategy","tap-alternative").put("mask",if(missing)11 else 3).put("targetRank",rank).put("betweenScenarioQuiescenceMs",150).put("passed",true))
            }

            for(f in listOf(
                listOf("boafg","播放","10"),listOf("vofag","播放","9"),
                listOf("dkia","打开","10"),listOf("skai","打开","9"),
                listOf("xoixi","消息","10"),listOf("cioxi","消息","9"),
                listOf("sijei","世界","10"),listOf("sihie","世界","9"),
                listOf("shihei","世界","3"),listOf("piazao","拍照","10"),
                listOf("oaizao","拍照","9"),listOf("voafng","播放","3"),
                listOf("weuren","确认","15"),listOf("kianjei","连接","3"),listOf("diqnnoa","电脑","15"),
                listOf("kaisih","开水","10"),listOf("feioz","肥皂","10"),listOf("hupign","花瓶","10"),
                listOf("shoiz","勺子","10"),listOf("shuieb","水杯","10"),
                listOf("tuoix","拖鞋","15"),listOf("bianij","边际","15"))) {
                val raw=f[0];val target=f[1];val mask=f[2].toInt();val keys=raw.map(Char::toString)
                ui{safe();prefs.edit().putBoolean(V3Prefs.CORRECT_NEAR,mask and 1!=0).putBoolean(V3Prefs.CORRECT_SWAP,mask and 2!=0)
                    .putBoolean(V3Prefs.CORRECT_EXTRA,mask and 4!=0).putBoolean(V3Prefs.CORRECT_MISSING,mask and 8!=0).commit();SpellingAssist.configure(ctx)
                    live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                waitFor("$raw compound alternatives"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                val rank=ui{safe();check((seq.get(live)as List<*>)==keys){"Compound repair changed raw keys"}
                    val index=words().indexOfFirst{it.w==target&&it.n==raw.length};check(index>=0){"Missing compound alternative: $raw -> $target"}
                    live!!.onCandidate(index);index+1}
                waitFor("$raw compound commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(80,0)?.toString()==target}
                ui{safe();repeat(target.codePointCount(0,target.length)){live!!.onKey(Key(Kind.DEL))}}
                waitFor("$raw compound delete"){safe();live!!.currentInputConnection?.getTextBeforeCursor(80,0).isNullOrEmpty()}
                i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
                rows.put(JSONObject().put("input",raw).put("target",target).put("strategy","compound-tap").put("mask",mask).put("targetRank",rank).put("betweenScenarioQuiescenceMs",150).put("passed",true))
            }
            }
        } catch(t:Throwable){
            error=t.javaClass.simpleName+": "+t.message
            diagnostic=ui {JSONObject().put("seq",seq.get(live)).put("resolved",resolved.get(live))
                .put("pending",pending.get(live)).put("first",words().firstOrNull()?.w)
                .put("nativeReady",FcitxEngine.ready).put("pinyinReady",PinyinEngine.ready)}
            val stacks=JSONObject()
            Thread.getAllStackTraces().filterKeys {it.name.contains("Kongye")||it.name=="main"}.forEach {(thread,frames)->stacks.put(thread.name,frames.joinToString("\n"))}
            diagnostic.put("stacks",stacks)
            if(live!=null)for(name in listOf("pendingPick","pendingSymbol","glidePending","deferFollowingActions","followingActions"))runCatching{
                val f=KongyeIME::class.java.getDeclaredField(name).apply{isAccessible=true};diagnostic.put(name,f.get(live).toString())
            }
        }
        finally {
            ui {
                live?.takeIf {it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let {it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}
                val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()
            }
            File(ctx.getExternalFilesDir(null),if(backfillOnly)"repair-backfill-ui/results.json"else if(englishOnly)"english-priority-ui/results.json"else if(reportedOnly)"reported-input/results.json"else "fast-spelling-ui/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("complete",true)
                .put("passed",error.isEmpty()&&rows.length()==(if(backfillOnly)5 else if(englishOnly)15 else if(reportedOnly)66 else 41)).put("error",error).put("cases",rows)
                .put("diagnostic",diagnostic)
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(error.isEmpty()&&rows.length()==(if(backfillOnly)5 else if(englishOnly)15 else if(reportedOnly)66 else 41)&&prefs.all==saved&&hash()==personal){error}
        i.sendStatus(0,Bundle().apply {putString("stream",if(backfillOnly)"REPAIR BACKFILL UI PASSED: 5 actual visible grid selections, complete consumption, deletion and restoration\n"else if(englishOnly)"ENGLISH PRIORITY UI PASSED: 15 complete Chinese/English/symbol commits and deletion\n"else if(reportedOnly)"REPORTED INPUT PASSED: 66 arithmetic/fan stages, full consumption and restoration\n"else "FAST SPELLING UI PASSED: 41 tap/space/immediate/compound commits, full consumption, raw spelling, backspace and data restoration\n")})
    }
}
