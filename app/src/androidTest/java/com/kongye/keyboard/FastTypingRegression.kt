package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.*
import android.view.inspector.WindowInspector
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Synthetic MotionEvents on the production keyboard + real editor + draw callbacks.
 * Draw-start timing does not measure hardware presentation or human accuracy. */
object FastTypingRegression {
    @JvmOverloads
    fun run(i:Instrumentation,token:String,warm:Boolean=false,phoneAuthorized:Boolean=false,homophoneInputs:Boolean=false,response:Boolean=false,slips:Boolean=false,tapRefresh:Boolean=false,prefix:Boolean=false,backlog:Boolean=false,frame:Boolean=false,reverseFrames:Boolean=false,sampleFrames:Boolean=false,warmProfile:Int=0,lexMode:String?=null) {
        if(warmProfile!=0)check(frame && !reverseFrames && !sampleFrames && warmProfile in 1..6)
        if(lexMode!=null)check(warmProfile in 5..6 && lexMode.matches(Regex("lex-(control|sample)-(sj|yw)-(on|off)")) &&
            (warmProfile==6)==lexMode.startsWith("lex-sample-"))
        val profileName = lexMode ?: when (warmProfile) {
            1 -> "warm-repeat"
            2 -> "warm-neutral"
            3 -> "warm-complete"
            4 -> "layer-record"
            5 -> "apply-control"
            6 -> "apply-sample"
            else -> null
        }
        if(sampleFrames)check(frame)
        if(reverseFrames)check(frame)
        if(frame)check(backlog)
        if(backlog)check(slips && response && !tapRefresh && warm && android.os.Build.HARDWARE=="ranchu")
        if(prefix)check(tapRefresh)
        if(tapRefresh)check(slips && response && android.os.Build.HARDWARE=="ranchu")
        if(response) check(android.os.Build.MODEL.startsWith("sdk_") && !phoneAuthorized)
        check(android.os.Build.MODEL.startsWith("sdk_") || phoneAuthorized) {"Physical UI testing requires explicit authorization"}
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun digest():String? {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}else null}
        fun statsHash():List<Byte>? {
            val file=File(ctx.filesDir,"typing-stats.json")
            return if((tapRefresh || backlog) && file.exists())MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toList() else null
        }
        val stats=statsHash()
        val personal=digest();val output=JSONArray();val frames=JSONArray()
        val responseData=JSONObject()
        fun safeEditor(live:KongyeIME) {
            val info=live.currentInputEditorInfo
            check(info?.packageName==ctx.packageName+".test" &&
                (info.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)!=0) {"Test editor lost focus; no input sent"}
        }
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var v:Any?=null;var e:Throwable?=null;i.runOnMainSync {try{v=f()}catch(t:Throwable){e=t}};e?.let {throw it};return v as T}
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+30000;while(SystemClock.uptimeMillis()<end){if(f())return;SystemClock.sleep(10)};error("Timed out: $label")}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {tree(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::tree)
        // Direct class/literal lookups let the release test shrinker adapt names
        // using the product mapping; an indirect string helper cannot be adapted.
        val seq=KongyeIME::class.java.getDeclaredField("seq").apply {isAccessible=true}
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply {isAccessible=true}
        val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply {isAccessible=true}
        val candidates=KongyeIME::class.java.getDeclaredField("cands").apply {isAccessible=true}
        val rows=KeyboardView::class.java.getDeclaredField("rows").apply {isAccessible=true}
        val items=CandidateBar::class.java.getDeclaredField("items").apply {isAccessible=true}
        var ime:KongyeIME?=null;var observed:ViewTreeObserver?=null;var draw:ViewTreeObserver.OnDrawListener?=null
        var choreographer:Choreographer?=null;var sampling=false;var lastFrame=0L
        val frameCallback=object:Choreographer.FrameCallback {
            override fun doFrame(at:Long) {if(!sampling)return;if(lastFrame!=0L)frames.put((at-lastFrame)/1e6);lastFrame=at;choreographer?.postFrameCallback(this)}
        }
        var passed=false;var failure="";var prewarmMs=0L;var batchBefore=LongArray(7);var testedFlags=-1
        try {
            if(warmProfile>0)responseData.put("profileStartNs",System.nanoTime())
            if(lexMode!=null)ui {
                check(prefs.edit().putBoolean(V3Prefs.MIXED,false)
                    .putBoolean(V3Prefs.RECOGNIZE_ENGLISH,lexMode.endsWith("-on")).commit())
            }
            if(homophoneInputs || slips)ui {
                prefs.edit().putBoolean(V3Prefs.CORRECTION_ENABLED,true).putBoolean(V3Prefs.CORRECT_NEAR,true)
                    .putBoolean(V3Prefs.CORRECT_SWAP,true).putBoolean(V3Prefs.CORRECT_EXTRA,true).putBoolean(V3Prefs.CORRECT_MISSING,true).commit()
                SpellingAssist.configure(ctx)
            }
            if(warm) {val start=SystemClock.uptimeMillis();Lexicon.load(ctx);PinyinEngine.initialize(ctx);prewarmMs=SystemClock.uptimeMillis()-start}
            batchBefore=FcitxEngine.batchCounters()
            ui {prefs.edit().putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.ZH,true).putString(Prefs.LAYOUT,"26")
                .putBoolean(Prefs.VAULT,false).putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.STATS_ENABLED,false).commit()}
            if(response) ui {prefs.edit().putInt(V3Prefs.PINYIN_POSITION,0).putBoolean(Prefs.ABBR,true)
                .apply {if(tapRefresh)putBoolean(V3Prefs.COMPOSE_RESTORE,true)}.commit()}
            val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand("am start -W -f 0x10008000 -n "+ctx.packageName+".test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true")).use {it.readBytes()}
            SystemClock.sleep(1200);i.waitForIdleSync()
            val alreadyShown=ui {views().filterIsInstance<KeyboardView>().any {it.isShown&&!it.preview&&
                (it.listener as? KongyeIME)?.let {v->v.isInputViewShown&&v.currentInputConnection!=null&&v.currentInputEditorInfo?.packageName==ctx.packageName+".test"}==true}}
            if(!alreadyShown) {
                // Some Android versions ignore the form's timed show request
                // before its editor is served. Click only the explicit fixture
                // node; never use a screen coordinate or another application's field.
                val window=auto.rootInActiveWindow
                fun editor(node:android.view.accessibility.AccessibilityNodeInfo):android.view.accessibility.AccessibilityNodeInfo? {
                    if(node.packageName?.toString()==ctx.packageName+".test"&&node.contentDescription?.toString()=="独立输入测试框"&&!node.isPassword)return node
                    for(index in 0 until node.childCount){val child=node.getChild(index) ?: continue;editor(child)?.let {return it}}
                    return null
                }
                check(window?.packageName?.toString()==ctx.packageName+".test"){"Independent test window not focused"}
                val field=checkNotNull(editor(window)){"Independent editor not found"}
                check(field.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)){"Independent editor did not accept click"}
            }
            waitFor("real editor and keyboard"){ui {views().filterIsInstance<KeyboardView>().any {it.isShown&&!it.preview &&
                (it.listener as? KongyeIME)?.let {v->v.isInputViewShown && v.currentInputConnection!=null && v.currentInputEditorInfo?.packageName==ctx.packageName+".test"}==true}}}
            val keyboard=ui {views().filterIsInstance<KeyboardView>().first {it.isShown&&!it.preview}}
            val live=ui {keyboard.listener as KongyeIME};ime=live
            val bar=ui {views().filterIsInstance<CandidateBar>().first {it.isShown && it.listener===live}}
            if(response) {
                testedFlags=SpellingAssist.correctionFlags
                KeyboardResponseProbe.run(i,live,keyboard,bar,output,responseData,slips,tapRefresh,prefix,backlog,frame,reverseFrames,sampleFrames,warmProfile,lexMode)
                passed=true
                return
            }
            var expected="";var lastUp=Long.MAX_VALUE;var drawn=0L;var drawnWord="";var firstDraw=0L;var firstDrawWord="";var firstDrawSource=""
            @Suppress("UNCHECKED_CAST") fun raw()=(seq.get(live) as List<String>).joinToString("")
            @Suppress("UNCHECKED_CAST") fun settled()=resolved.get(live)==expected.map(Char::toString) && !pending.getBoolean(live)
            @Suppress("UNCHECKED_CAST") fun firstWord()=(candidates.get(live) as List<Cand>).firstOrNull()?.w
            ui {
                observed=bar.viewTreeObserver
                draw=ViewTreeObserver.OnDrawListener {
                    if(lastUp!=Long.MAX_VALUE && resolved.get(live)==expected.map(Char::toString) && raw()==expected && bar.isShown) {
                        val first=firstWord()
                        @Suppress("UNCHECKED_CAST") val shown=(items.get(bar) as List<CandItem>).firstOrNull()?.w
                        if(first!=null && first==shown) {
                            if(firstDraw==0L){
                                firstDraw=SystemClock.uptimeMillis();firstDrawWord=first
                                @Suppress("UNCHECKED_CAST") val candidate=(candidates.get(live) as List<Cand>).first()
                                firstDrawSource=candidate.nativeChoice?.schema ?: "lexicon"
                            }
                            if(drawn==0L && settled()){drawn=SystemClock.uptimeMillis();drawnWord=first}
                        }
                    }
                }
                observed!!.addOnDrawListener(draw)
                sampling=true;choreographer=Choreographer.getInstance();choreographer!!.postFrameCallback(frameCallback)
            }
            fun send(action:Int,letters:List<Char>) {
                safeEditor(live)
                @Suppress("UNCHECKED_CAST") val centers=(rows.get(keyboard) as List<Row>).flatMap {it.keys}.filter {it.kind==Kind.LETTER}.associateBy {it.letters}
                val now=SystemClock.uptimeMillis()
                val properties=letters.mapIndexed {n,_->MotionEvent.PointerProperties().apply {id=if(n==0)7 else 11;toolType=MotionEvent.TOOL_TYPE_FINGER}}.toTypedArray()
                val coords=letters.map {c->val key=centers.getValue(c.toString());MotionEvent.PointerCoords().apply {x=key.rect.centerX();y=key.rect.centerY();pressure=1f;size=.1f}}.toTypedArray()
                val event=MotionEvent.obtain(now,now,action,letters.size,properties,coords,0,0,1f,1f,0,0,InputDevice.SOURCE_TOUCHSCREEN,0)
                try {check(keyboard.onTouchEvent(event))}finally {event.recycle()}
            }
            fun type(text:String,overlap:Boolean,delay:Long) {
                for((number,group) in text.chunked(if(overlap)3 else 1).withIndex()) {
                    ui {
                        send(MotionEvent.ACTION_DOWN,listOf(group[0]))
                        for(c in group.drop(1)) {send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),listOf(group[0],c));send(MotionEvent.ACTION_POINTER_UP or (1 shl 8),listOf(group[0],c))}
                        if(number==text.chunked(if(overlap)3 else 1).lastIndex)lastUp=SystemClock.uptimeMillis()
                        send(MotionEvent.ACTION_UP,listOf(group[0]))
                    }
                    if(delay>0)SystemClock.sleep(delay)
                }
            }
            testedFlags=SpellingAssist.correctionFlags
            val texts=if(homophoneInputs)listOf("bianij","jianjei","shihsi")else listOf("jintiandehuiyiyijingjieshule","mingtianwomenyiqiqugongyuanwan",
                "woxiangxiandazheduanhuaranhouzaijixuxiegechangjuzi")
            for(overlap in listOf(false,true))for((n,text) in texts.withIndex()) {
                ui {safeEditor(live);live.onKey(Key(Kind.RESET));expected=text;drawn=0;drawnWord="";firstDraw=0;firstDrawWord="";lastUp=Long.MAX_VALUE}
                val delay=if(n==1)8L else 0L
                val readyAtStart=PinyinEngine.ready;val nativeAtStart=FcitxEngine.ready
                val start=SystemClock.uptimeMillis();type(text,overlap,delay)
                val inputEnd=SystemClock.uptimeMillis()
                val readyAtEnd=PinyinEngine.ready;val nativeAtEnd=FcitxEngine.ready
                check(ui {raw()==text}){"Raw letters lost or reordered"}
                waitFor("candidate settled"){ui {settled() && firstWord()!=null}}
                val settledAt=SystemClock.uptimeMillis()
                waitFor("matching candidate draw"){ui {drawn>0}}
                SystemClock.sleep(200)
                check(ui {raw()==text && settled() && firstWord()==drawnWord}){"Stale result overwrote the final candidate"}
                if(!warm && !overlap && n==0)check(firstDrawSource.startsWith("fcitx/")) {
                    "Cold first batch used provisional fallback: $firstDrawSource"
                }
                output.put(JSONObject().put("input",text).put("overlappingFingers",overlap).put("groupDelayMs",delay)
                    .put("inputDispatchBurstMs",inputEnd-start).put("inputAndSettleObservedMs",settledAt-start)
                    .put("pinyinReadyAtFirstDown",readyAtStart).put("nativeReadyAtFirstDown",nativeAtStart)
                    .put("pinyinReadyAtLastUp",readyAtEnd).put("nativeReadyAtLastUp",nativeAtEnd)
                    .put("lastUpToSettledObservedMs",settledAt-lastUp).put("lastUpToCandidateDrawStartMs",drawn-lastUp)
                    .put("lastUpToFirstCandidateDrawStartMs",firstDraw-lastUp).put("firstCandidateAtFirstDraw",firstDrawWord).put("firstCandidateSource",firstDrawSource)
                    .put("firstCandidate",drawnWord).put("rawPreserved",true).put("stableAfter200ms",true)
                    .put("homophoneExtraWords",FcitxEngine.lastSecondaryRepairCount))
                ui {safeEditor(live);repeat(text.length){live.onKey(Key(Kind.DEL))};check(raw().isEmpty())}
                SystemClock.sleep(150);check(ui {raw().isEmpty()}){"Deleted letters reappeared"}
                report("${if(overlap)"Overlapping" else "Single"} $text preserved; first-draw=${firstDraw-lastUp}ms; final-draw=${drawn-lastUp}ms; continuous delete clean")
            }
            val replacement="mingtianjian"
            ui {safeEditor(live);live.onKey(Key(Kind.RESET))};type("wozhenbuzhidaonijiaoshenme",false,0)
            ui {safeEditor(live);live.onKey(Key(Kind.RESET));expected=replacement;drawn=0;firstDraw=0;lastUp=Long.MAX_VALUE}
            type(replacement,false,0);waitFor("replacement after cancel"){ui {raw()==replacement && settled() && drawn>0}}
            SystemClock.sleep(300);check(ui {raw()==replacement && settled()}){"Cancelled query overwrote replacement"}
            output.put(JSONObject().put("kind","cancel-and-replace").put("input",replacement).put("passed",true))
            passed=true
        } catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message;throw t}
        finally {
            ui {
                runCatching {
                    sampling=false;choreographer?.removeFrameCallback(frameCallback)
                    if(observed?.isAlive==true && draw!=null)observed!!.removeOnDrawListener(draw)
                    ime?.takeIf {it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.onKey(Key(Kind.RESET))
                }.onFailure {passed=false;failure+="; cleanup: "+it.javaClass.simpleName+": "+it.message}
                val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()
                if(homophoneInputs || slips)SpellingAssist.configure(ctx)
            }
            File(ctx.getExternalFilesDir(null),profileName ?: if(frame)(if(sampleFrames)"live-frame-sample" else if(reverseFrames)"live-frame-reverse" else "live-frame") else if(backlog)"live-backlog" else if(prefix)"tap-prefix" else if(tapRefresh)"tap-refresh" else if(slips)"repair-response" else if(response)"keyboard-response" else "fast-typing").apply {mkdirs()}.resolve("results.json").writeText(JSONObject()
                .put("response",if(response) responseData else null).put("statsDataPreserved",if(tapRefresh || backlog)statsHash()==stats else null)
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT).put("passed",passed).put("failure",failure)
                .put("physicalUiAuthorized",phoneAuthorized)
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",digest()==personal)
                .put("learningEnabledAfter",prefs.getBoolean(Prefs.LEARN,true)).put("typingStatsEnabledAfter",prefs.getBoolean(V3Prefs.STATS_ENABLED,true))
                .put("enginePrewarmed",warm).put("prewarmMs",prewarmMs)
                .put("repairHomophonesEnabled",FcitxEngine.expandRepairHomophones)
                .put("correctionFlagsAtStart",if(backlog)testedFlags else null)
                .put("scenarioSet",profileName ?: if(frame)(if(sampleFrames)"live-frame-sample" else if(reverseFrames)"live-frame-reverse" else "live-frame") else if(backlog)"live-backlog" else if(prefix)"tap-prefix" else if(tapRefresh)"tap-refresh" else if(slips)"repair-response" else if(response)"keyboard-response" else if(homophoneInputs)"homophone-slips"else "long-sentences").put("correctionFlagsDuringInput",if(backlog)null else testedFlags)
                .put("nativeBatchAvailable",FcitxEngine.nativeBatchAvailable).put("nativeBatchEnabled",FcitxEngine.nativeBatchEnabled)
                .put("nativeBatchCalls",FcitxEngine.batchCounters()[1]-batchBefore[1])
                .put("measurement","synthetic dispatch to first and final matching candidate draw-start; not display presentation or human touch latency")
                .put("cases",output).put("frameIntervalsMs",frames).toString(2))
        }
        check(passed&&prefs.all==saved && digest()==personal){failure}
        report("FAST TYPING PASSED: single/overlapping input, repeated pointer IDs, raw preservation, stable final draw, delete and cancellation; data restored")
    }
}
