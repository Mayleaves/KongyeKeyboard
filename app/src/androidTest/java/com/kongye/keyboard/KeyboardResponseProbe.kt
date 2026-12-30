package com.kongye.keyboard

import android.app.Instrumentation
import android.os.SystemClock
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Dedicated synthetic editor. Capture the same UI turn as each switch, before
 * a transient cover or offset could disappear. Timings end at tree draw start. */
object KeyboardResponseProbe {
    private class Stroke(val input:String,val start:Long) {
        var dispatch=0L
        var spelling=0L
        var primary=0L
        var complete=0L
        var firstWord=""
        var head=emptyList<Cand>()
        var finalWord=""
        var targetDraw=0L
        var revision=-1
    }
    fun run(i:Instrumentation,ime:KongyeIME,kb:KeyboardView,bar:CandidateBar,rows:JSONArray,data:JSONObject,repair:Boolean,tapRefresh:Boolean,prefix:Boolean,backlog:Boolean,frame:Boolean,reverseFrames:Boolean,sampleFrames:Boolean,warmProfile:Int,lexMode:String?) {
        val profileEntry=System.nanoTime()
        fun ui(f:()->Unit) {
            var failure:Throwable?=null
            i.runOnMainSync {
                try {
                    val info=checkNotNull(ime.currentInputEditorInfo)
                    check(ime.isInputViewShown && info.packageName==i.targetContext.packageName+".test" &&
                        info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)
                    f()
                } catch(t:Throwable) { failure=t }
            }
            failure?.let { throw it }
        }
        val col=KongyeIME::class.java.getDeclaredField("col").apply { isAccessible=true }.get(ime) as View
        val keys=KeyboardView::class.java.getDeclaredField("rows").apply { isAccessible=true }
        val swaps=NativeMotion::class.java.getDeclaredField("swaps").apply { isAccessible=true }.get(NativeMotion) as Map<*,*>
        val bases=NativeMotion::class.java.getDeclaredField("bases").apply { isAccessible=true }.get(NativeMotion) as Map<*,*>
        val raw=KongyeIME::class.java.getDeclaredField("seq").apply { isAccessible=true }
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply { isAccessible=true }
        val busy=KongyeIME::class.java.getDeclaredField("candidatesPending").apply { isAccessible=true }
        val words=KongyeIME::class.java.getDeclaredField("cands").apply { isAccessible=true }
        val shown=CandidateBar::class.java.getDeclaredField("items").apply { isAccessible=true }
        val spelling=PinyinTab::class.java.getDeclaredField("text").apply { isAccessible=true }
        fun tree(v:View):List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))} else emptyList()
        @Suppress("UNCHECKED_CAST") fun board()=(keys.get(kb) as List<Row>).flatMap{it.keys}
        fun tap(k:Key) {
            val now=SystemClock.uptimeMillis()
            for(action in intArrayOf(0,1)) {
                val e=MotionEvent.obtain(now,now,action,k.rect.centerX(),k.rect.centerY(),0)
                try { check(kb.onTouchEvent(e)) } finally { e.recycle() }
            }
        }
        fun current()=(raw.get(ime) as List<*>).joinToString("")
        val strokes=mutableListOf<Stroke>()
        val slips=if(prefix)mapOf(
            "jintian" to "今天","mingtian" to "明天","zuotian" to "昨天","meitian" to "每天",
            "baitian" to "白天","chuntian" to "春天","liaotian" to "聊天","tiantian" to "天天",
            "shijian" to "时间","zaijian" to "再见","shouji" to "手机","xiexie" to "谢谢")
        else if(tapRefresh)mapOf(
            "jignshen" to "精神","weihsi" to "卫视","shoyui" to "手艺","yiubuyiudnakane" to "有不有点卡呢",
            "tingbuchuali" to "听不出来","dabuchuali" to "打不出来","laos" to "老师","laoshi" to "老师",
            "xiexie" to "谢谢","jintian" to "今天","zenmeban" to "怎么办","wenti" to "问题",
            "xieixe" to "谢谢","jitnian" to "今天","zenmeabn" to "怎么办","wetni" to "问题",
            "mingtianjian" to "明天见","mingtianjain" to "明天见")
        else mapOf("tingbuchuali" to "听不出来","dabuchuali" to "打不出来","yiubuyiudnakane" to "有不有点卡呢",
            "weihsi" to "卫视","jignshen" to "精神","nihao" to "你好","laos" to "老师","shoyui" to "手艺")
        val timeline=ConcurrentHashMap<Int,ConcurrentHashMap<String,Long>>()
        // Read the engine mirror at the serial worker boundary, before candidatesLive.
        // A cancelled repair can leave a different spelling. Never count it as a prefix.
        val mirror=if(backlog)FcitxEngine::class.java.getDeclaredField("input").apply {isAccessible=true} else null
        val sent=if(backlog)FcitxEngine::class.java.getDeclaredField("sentEvents").apply {isAccessible=true} else null
        val eventBase=ConcurrentHashMap<Int,Int>()
        val eventCount=ConcurrentHashMap<Int,Int>()
        val before=ConcurrentHashMap<Int,String>()
        val atFirst=ConcurrentHashMap<Int,String>()
        val bursts=if(lexMode?.contains("-yw-")==true)listOf("yw","sj","jintian","shijian")
            else if(frame)listOf("sj","yw","jintian","shijian") else listOf("sj","yw","shyju","wtkl","wutangkl","laos","jintian","jitnian","tingbuchuali","tingbuchulai")
        // Observe only whether the volatile English index is populated. Never invoke
        // load, clear the index, or inspect it during a measured apply/draw interval.
        val indexField=if(lexMode!=null)EnglishInput::class.java.getDeclaredField("vocabulary").apply { isAccessible=true } else null
        fun indexReady()=(indexField!!.get(null) as Map<*,*>).isNotEmpty()
        val gaps=if(warmProfile>0)List(8){35L} else if(frame)List(16){35L} else listOf(35L,16L,70L,0L,0L,70L,16L,35L).flatMap {listOf(it,it)}
        val currentSample=java.util.concurrent.atomic.AtomicReference<Stroke?>(null)
        val drew=ConcurrentHashMap.newKeySet<Int>()
        val stacks=ConcurrentHashMap<Int,ConcurrentHashMap<String,java.util.concurrent.atomic.AtomicInteger>>()
        var active:Stroke?=null
        @Suppress("UNCHECKED_CAST")
        val pendingFrame=if(frame)KongyeIME::class.java.getDeclaredField("candidateFrame").apply {isAccessible=true}.get(ime)
            as java.util.concurrent.atomic.AtomicReference<*> else null
        val pendingAtPost=ConcurrentHashMap<Int,ConcurrentHashMap<String,Boolean>>()
        val frameTimes=mutableListOf<LongArray>()
        var collectFrames=false
        var clock:Choreographer?=null
        val frameCallback=object:Choreographer.FrameCallback {
            override fun doFrame(at:Long) {
                if(!collectFrames)return
                active?.let {frameTimes.add(longArrayOf(System.nanoTime(),at,it.revision.toLong(),if(pendingFrame?.get()!=null)1L else 0L))}
                clock?.postFrameCallback(this)
            }
        }
        fun trace(revision:Int,stage:String) {
            if(frame && android.os.Trace.isEnabled()) {
                android.os.Trace.beginSection("KQ/"+revision+"/"+stage)
                android.os.Trace.endSection()
            }
        }
        val applyProbe = if (warmProfile in 5..6) ApplyWindowProbe(warmProfile == 6) else null
        val layerHosts=mutableListOf<View>()
        val preDraw=ViewTreeObserver.OnPreDrawListener {
            active?.let {
                applyProbe?.onPreDraw(it.revision)
                trace(it.revision,"preDraw")
                // Hardware display lists can skip an unchanged parent while recording
                // a dirty child. Force ONLY the test wrappers to record this traversal.
                // These inclusive intervals are not pure child onDraw CPU timings.
                layerHosts.forEach {host->host.invalidate()}
            }
            true
        }
        val layerSpans=mutableListOf<List<Any>>()
        val restoreLayers=mutableListOf<()->Unit>()
        fun wrapLayer(view:View,label:String,full:Boolean=false) {
            val parent=view.parent as android.view.ViewGroup
            val index=parent.indexOfChild(view)
            val original=view.layoutParams
            val host=object:android.widget.FrameLayout(view.context) {
                fun measured(phase:String,block:()->Unit) {
                    val rev=active?.revision ?: 0
                    val start=System.nanoTime()
                    val traceOn=android.os.Trace.isEnabled()
                    if(traceOn)android.os.Trace.beginSection("KL/"+rev+"/"+label+"/"+phase)
                    try {block()} finally {
                        if(traceOn)android.os.Trace.endSection()
                        layerSpans.add(listOf(label,phase,rev,start,System.nanoTime(),view.measuredWidth,view.measuredHeight))
                    }
                }
                override fun onMeasure(w:Int,h:Int)=measured("measure"){super.onMeasure(w,h)}
                override fun dispatchDraw(canvas:android.graphics.Canvas)=measured("draw"){super.dispatchDraw(canvas)}
            }.apply {clipChildren=false;clipToPadding=false}
            parent.removeView(view)
            parent.addView(host,index,if(full)android.widget.FrameLayout.LayoutParams(-1,-1) else original)
            host.addView(view,original)
            layerHosts.add(host)
            restoreLayers.add {
                check(view.parent===host && host.parent===parent)
                host.removeView(view);parent.removeView(host)
                parent.addView(view,index,original)
                check(view.parent===parent && parent.indexOfChild(view)==index && view.layoutParams===original)
            }
        }
        lateinit var tab:PinyinTab
        val listener=ViewTreeObserver.OnDrawListener {
            val s=active ?: return@OnDrawListener
            val now=System.nanoTime()-s.start
            if(s.complete!=0L || current()!=s.input)return@OnDrawListener
            if(s.spelling==0L && tab.isShown &&
                (spelling.get(tab) as String).replace("'","").replace('ü','v')==s.input) s.spelling=now
            if(!bar.isShown || resolved.get(ime)!=raw.get(ime))return@OnDrawListener
            val first=(words.get(ime) as List<*>).firstOrNull() as? Cand ?: return@OnDrawListener
            if(((shown.get(bar) as List<*>).firstOrNull() as? CandItem)?.w!=first.w)return@OnDrawListener
            trace(s.revision,if(!busy.getBoolean(ime))"finalDraw" else "firstDraw")
            if(s.primary==0L){drew.add(s.revision);s.primary=now;s.firstWord=first.w;if(repair && !backlog && s.input in slips)s.head=(words.get(ime) as List<*>).take(3).filterIsInstance<Cand>()}
            val target=slips[s.input]
            if(target!=null && s.targetDraw==0L && (shown.get(bar) as List<*>).take(3).any{(it as CandItem).w==target})s.targetDraw=now
            if(!busy.getBoolean(ime)){s.complete=now;s.finalWord=first.w}
        }
        ui {
            check(android.animation.ValueAnimator.areAnimatorsEnabled() && kb.zh)
            tab=tree(col.rootView).filterIsInstance<PinyinTab>().single()
            if(warmProfile==4) {
                wrapLayer(bar,"candidate")
                wrapLayer(tab,"pinyin",true)
            }
            kb.viewTreeObserver.addOnDrawListener(listener)
            if(frame)kb.viewTreeObserver.addOnPreDrawListener(preDraw)
            ime.testQueryObserver={revision,stage->
                val now=System.nanoTime()
                if (applyProbe != null && (stage == "firstApply" || stage == "finalApply"))
                    applyProbe.onApply(revision, stage, now)
                // Only submit runs synchronously inside the key dispatch.
                if(stage=="submit")active?.let {
                    if(it.dispatch==0L) {
                        it.revision=revision
                        timeline[revision]=ConcurrentHashMap()
                    }
                }
                if(mirror!=null && revision in timeline.keys) {
                    if(stage=="worker") {
                        before[revision]=mirror.get(FcitxEngine) as String
                        eventBase[revision]=sent!!.getInt(FcitxEngine)
                    }
                    if(stage=="firstReady") {
                        atFirst[revision]=mirror.get(FcitxEngine) as String
                        eventCount[revision]=sent!!.getInt(FcitxEngine)-eventBase.getValue(revision)
                    }
                }
                if(frame && (stage=="firstPost" || stage=="finalPost"))
                    pendingAtPost.getOrPut(revision){ConcurrentHashMap()}[stage]=pendingFrame!!.get()!=null
                timeline[revision]?.put(stage,now)
                trace(revision,stage)
            }
        }
        val texts=listOf("nihaojintian","tingbuchulai","jintiandehuiyiyijingjieshule","woxiangxiandazheduanhuaranhouzaijixuxiegechangjuzi")
        // Sample only the dedicated emulator's synthetic quick-tap handler.
        // Keep a category, never the stack or any editor contents.
        val sampler=if(tapRefresh && !prefix && android.os.Build.HARDWARE=="ranchu")
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor() else null
        val frameSampler=if(sampleFrames)java.util.concurrent.Executors.newSingleThreadScheduledExecutor() else null
        val mainThread=android.os.Looper.getMainLooper().thread
        frameSampler?.scheduleAtFixedRate({
            val s=currentSample.get()
            val applied=s?.let {timeline[it.revision]?.get("firstApply")}
            if(s!=null && applied!=null && s.revision !in drew && System.nanoTime()-applied>=16_000_000L) {
                val frames=mainThread.stackTrace
                val category=when {
                    frames.any {it.className==CandidateBar::class.java.name} -> "CandidateBar"
                    frames.any {it.className==PinyinTab::class.java.name} -> "PinyinTab"
                    frames.any {it.className=="android.view.View" && it.methodName.startsWith("measure")} -> "measure"
                    frames.any {it.className=="android.view.View" && it.methodName=="layout"} -> "layout"
                    frames.any {it.className.startsWith("android.graphics.") || it.className.startsWith("android.view.ThreadedRenderer")} -> "graphics"
                    frames.any {it.className==KongyeIME::class.java.name} -> "IME"
                    frames.any {it.className=="android.os.MessageQueue"} -> "queue"
                    else -> "other"
                }
                stacks.getOrPut(s.revision){ConcurrentHashMap()}.getOrPut(category){java.util.concurrent.atomic.AtomicInteger()}.incrementAndGet()
            }
        },4,4,java.util.concurrent.TimeUnit.MILLISECONDS)
        try {
            applyProbe?.start()
            repeat(if(backlog)gaps.size else if(prefix)6 else if(tapRefresh)8 else 2) { pass->
                val tapSecond=tapRefresh && !prefix && pass>=4
                val gap=if(backlog)gaps[pass] else if(prefix)listOf(0L,35L,70L,0L,35L,70L)[pass] else if(tapRefresh && pass%4 in 1..2)70L else 35L
                val hold=pass%2==0
                val corpus=if(backlog)bursts else if(tapSecond)listOf("tingbuchuali") else if(repair)slips.keys.toList() else texts
                if(backlog && (warmProfile==0 || pass==0)) {
                    // Switch only between blocks. Reverse both flag and word order
                    // in the second half. Move native reconfiguration outside timing.
                    val enabled=warmProfile>0 || (pass%2==0)==(pass<8)
                    ui {
                        active=null
                        ime.onKey(Key(Kind.RESET))
                        check(Prefs.of(ime).edit().putBoolean(V3Prefs.CORRECTION_ENABLED,enabled).commit())
                        SpellingAssist.configure(ime)
                        check(SpellingAssist.correctionFlags==if(enabled)15 else 0)
                    }
                    FcitxEngine.primaryCandidates(listOf("a")) {true}
                    if(frame)ui {
                        clock=Choreographer.getInstance()
                        collectFrames=warmProfile==0 && ((if(pass<8)pass/2%2==0 else pass/2%2!=0) xor reverseFrames)
                        clock!!.removeFrameCallback(frameCallback)
                        if(collectFrames)clock!!.postFrameCallback(frameCallback)
                    }
                }
                if(warmProfile>0 && pass==0) {
                    data.put("profilePid",android.os.Process.myPid())
                        .put("neutral",warmProfile in 2..3).put("profileEntryNs",profileEntry)
                    val start=System.nanoTime()
                    val drawn=java.util.concurrent.CountDownLatch(1)
                    val completed=java.util.concurrent.CountDownLatch(1)
                    val targetVsync=java.util.concurrent.atomic.AtomicLong(0)
                    val completion=java.util.concurrent.atomic.AtomicReference<JSONObject?>(null)
                    val metricsThread=if(warmProfile==3)android.os.HandlerThread("Neutral frame metrics").apply {start()} else null
                    val window=checkNotNull(ime.window.window)
                    val metrics=Window.OnFrameMetricsAvailableListener {_,m,dropped->
                        val vsync=m.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
                        if(vsync==targetVsync.get() && vsync>0) {
                            completion.set(JSONObject().put("vsyncNs",vsync).put("callbackNs",System.nanoTime())
                                .put("totalNs",m.getMetric(FrameMetrics.TOTAL_DURATION))
                                .put("drawNs",m.getMetric(FrameMetrics.DRAW_DURATION))
                                .put("syncNs",m.getMetric(FrameMetrics.SYNC_DURATION))
                                .put("gpuNs",m.getMetric(FrameMetrics.GPU_DURATION)).put("dropped",dropped))
                            completed.countDown()
                        }
                    }
                    var neutralClock:Choreographer?=null
                    val neutralFrame=Choreographer.FrameCallback {at ->
                        targetVsync.set(at);kb.invalidate();bar.invalidate()
                    }
                    val emptyFrame=ViewTreeObserver.OnDrawListener {
                        if(warmProfile==2 || targetVsync.get()>0) {trace(0,"neutralDraw");drawn.countDown()}
                    }
                    try {
                        if(warmProfile in 2..3) {
                            ui {
                                check(current().isEmpty())
                                if(metricsThread!=null)window.addOnFrameMetricsAvailableListener(metrics,android.os.Handler(metricsThread.looper))
                                kb.viewTreeObserver.addOnDrawListener(emptyFrame)
                                if(warmProfile==3) {
                                    neutralClock=Choreographer.getInstance();neutralClock!!.postFrameCallback(neutralFrame)
                                } else {kb.invalidate();bar.invalidate()}
                            }
                            check(drawn.await(10,java.util.concurrent.TimeUnit.SECONDS)) {"Neutral frame not drawn"}
                            if(warmProfile==3) {
                                check(completed.await(10,java.util.concurrent.TimeUnit.SECONDS)) {"Neutral frame completion missing"}
                                data.put("neutralFrame",completion.get()).put("neutralVsyncNs",targetVsync.get())
                            }
                        }
                    } finally {
                        ui {
                            if(warmProfile in 2..3)kb.viewTreeObserver.removeOnDrawListener(emptyFrame)
                            neutralClock?.removeFrameCallback(neutralFrame)
                            if(metricsThread!=null)window.removeOnFrameMetricsAvailableListener(metrics)
                        }
                        metricsThread?.quitSafely();metricsThread?.join(3000)
                    }
                    data.put("neutralCostMs",(System.nanoTime()-start)/1e6)
                        .put("beforeTypingNs",System.nanoTime())
                }
                for(text in if((backlog && pass>=8) || (tapRefresh && pass>=2))corpus.reversed() else corpus) {
                    ui { active=null;ime.onKey(Key(Kind.RESET)) }
                    // RESET only clears the IME composition. Start each independent
                    // spelling empty, without touching the engine between its letters.
                    if(backlog)FcitxEngine.clear()
                    fun typeAt(index:Int) {
                            if(lexMode!=null && strokes.size==1) {
                                data.put("englishReadyBeforeSecondKey",indexReady())
                            }
                            val k=board().first {it.kind==Kind.LETTER && it.letters==text[index].toString()}
                            val s=Stroke(text.take(index+1),System.nanoTime())
                            active=s
                            tap(k)
                            s.dispatch=System.nanoTime()-s.start
                            check(current()==s.input)
                            if (index == text.lastIndex) applyProbe?.arm(s.revision, s.start, pass)
                            strokes.add(s)
                            if(sampleFrames)currentSample.set(s)
                    }
                    if(gap==0L)ui { for(index in text.indices)typeAt(index) }
                    else for(index in text.indices) {
                        ui { typeAt(index) }
                        if(!repair)SystemClock.sleep(45)else if(index!=text.lastIndex)SystemClock.sleep(gap)
                    }
                    if(tapRefresh) {
                        val row=JSONObject().put("input",text).put("gap",gap).put("hold",hold).put("slot",if(tapSecond)2 else 1)
                        rows.put(row)
                        fun page()=(words.get(ime) as List<*>).filterIsInstance<Cand>()
                        fun waitUi(condition:()->Boolean) {
                            val until=SystemClock.uptimeMillis()+10000
                            var done=false
                            while(!done && SystemClock.uptimeMillis()<until) {
                                ui {done=condition()}
                                if(!done)SystemClock.sleep(3)
                            }
                            check(done){"Timeout during synthetic press: $text"}
                        }
                        fun editor()=checkNotNull(ime.currentInputConnection?.getTextBeforeCursor(60,0)).toString()
                        val pending=KongyeIME::class.java.getDeclaredMethod("pendingText").apply {isAccessible=true}
                        val stroke=active!!
                        var down=0L
                        var touchX=22f*ime.resources.displayMetrics.density
                        fun event(action:Int) {
                            val time=SystemClock.uptimeMillis()
                            if(action==0)down=time
                            val e=MotionEvent.obtain(down,time,action,touchX,bar.height*.5f,0)
                            try {check(bar.onTouchEvent(e))}finally{e.recycle()}
                        }
                        lateinit var selected:Cand
                        waitUi {
                            if(stroke.primary==0L || current()!=text || resolved.get(ime)!=raw.get(ime) ||
                                tapSecond && stroke.targetDraw==0L && stroke.complete==0L) false
                            else {
                                selected=page()[if(tapSecond)1 else 0]
                                if(tapSecond) {
                                    fun metric(name:String)=CandidateBar::class.java.getDeclaredField(name)
                                        .apply{isAccessible=true}.get(bar) as FloatArray
                                    touchX=metric("starts")[1]+metric("widths")[1]*.5f
                                    check(touchX>0 && touchX<bar.width-44*ime.resources.displayMetrics.density*bar.uiScale)
                                    row.put("targetOnPrimary",stroke.targetDraw==stroke.primary &&
                                        stroke.head.getOrNull(1)?.w==slips[text] && stroke.head[1].n==text.length)
                                }
                                row.put("pressed",selected.w).put("consume",selected.n)
                                    .put("pending",busy.getBoolean(ime)).put("downMs",(System.nanoTime()-stroke.start)/1e6)
                                event(0)
                                true
                            }
                        }
                        if(hold)waitUi {stroke.complete!=0L}
                        ui {
                            check(current()==text)
                            val list=page()
                            val rank=list.indexOfFirst { it.w==selected.w && it.n==selected.n }+1
                            row.put("releaseConsume",list.firstOrNull {it.w==selected.w}?.n ?: 0)
                            row.put("atRelease",list.first().w).put("rank",rank).put("upPending",busy.getBoolean(ime))
                                .put("target",slips[text]).put("targetRank",list.indexOfFirst{it.w==slips[text] && it.n==text.length}+1)
                            if(hold && !prefix) {
                                // Inspect the completed page only, outside the measured press.
                                val first=list.first()
                                row.put("swapPages",JSONArray(SpellingAssist.transpositions(text).map { spelling ->
                                    listOf(spelling,Lexicon.spellingFrequency(spelling),FcitxEngine.lastRepairSpellings.indexOf(spelling))
                                })).put("finalReading",first.py).put("finalSource",first.nativeChoice?.raw)
                                    .put("fixedScore",Lexicon.spellingWordFrequency(first.py.orEmpty().replace(" ",""),first.w))
                                    .put("finalHead",JSONArray(list.take(5).map {listOf(it.w,it.n,it.py)}))
                            }
                            val main=Thread.currentThread()
                            val category=java.util.concurrent.atomic.AtomicReference("notSampled")
                            val sample=if(hold)null else sampler?.schedule({
                                val frames=main.stackTrace
                                val waiting=frames.any {it.className=="java.util.concurrent.FutureTask" && it.methodName=="get"}
                                val consuming=frames.any {it.className==FcitxEngine::class.java.name && it.methodName=="consume"}
                                category.set(if(waiting && consuming)"nativeConsumeWait" else if(waiting)"futureWait" else "other")
                            },50,java.util.concurrent.TimeUnit.MILLISECONDS)
                            val start=System.nanoTime()
                            try {event(1)} finally {
                                val elapsed=System.nanoTime()-start
                                sample?.cancel(false)
                                row.put("upCostMs",elapsed/1e6).put("upSample50ms",category.get())
                            }
                            row.put("remaining",current())
                            active=null
                        }
                        i.waitForIdleSync()
                        // A partial choice is not yet committed to the editor.
                        // Verify feedback in a draw of the actual composition tab.
                        val partial=selected.n<text.length
                        var feedbackOk=!partial
                        if(partial && row.optString("remaining")==text.drop(selected.n)) {
                            val frame=java.util.concurrent.CountDownLatch(1)
                            val onDraw=ViewTreeObserver.OnDrawListener {
                                val label=spelling.get(tab) as String
                                if(tab.isShown && label.startsWith(selected.w) && label.length>selected.w.length)
                                    frame.countDown()
                            }
                            ui {tab.viewTreeObserver.addOnDrawListener(onDraw);tab.invalidate()}
                            try {feedbackOk=frame.await(2,java.util.concurrent.TimeUnit.SECONDS)}
                            finally {ui {tab.viewTreeObserver.removeOnDrawListener(onDraw)}}
                        }
                        ui {
                            val remaining=current()
                            val picked=pending.invoke(ime) as String
                            val actual=editor()
                            val ok=if(partial)remaining==text.drop(selected.n) && picked==selected.w && actual.isEmpty()
                                else remaining.isEmpty() && picked.isEmpty() && actual==selected.w
                            val undoOk=if(partial && ok) {
                                ime.onKey(Key(Kind.DEL))
                                current()==text && (pending.invoke(ime) as String).isEmpty() && editor().isEmpty()
                            } else !partial
                            val requireTarget=tapSecond || prefix || text in setOf("wetni","zenmeabn","wenti","zenmeban","xieixe","xiexie")
                            val targetOk=!requireTarget || (actual==slips[text] && remaining.isEmpty() &&
                                selected.w==slips[text] && row.getInt("targetRank")==row.getInt("slot") &&
                                (!tapSecond || row.getBoolean("targetOnPrimary") && row.getBoolean("pending")))
                            row.put("picked",picked).put("committed",actual).put("after",remaining)
                                .put("selectionOk",ok).put("targetOk",targetOk).put("undoOk",undoOk)
                                .put("feedbackOk",feedbackOk).put("passed",ok && targetOk && undoOk && feedbackOk)
                            ime.onKey(Key(Kind.RESET))
                            if(actual.isNotEmpty())check(ime.currentInputConnection.deleteSurroundingText(actual.length,0))
                        }
                        waitUi {current().isEmpty() && editor().isEmpty()}
                        continue
                    }
                    val end=SystemClock.elapsedRealtime()+10000
                    var ready=false
                    while(!ready && SystemClock.elapsedRealtime()<end) {
                        ui {ready=active!!.complete!=0L && (repair || active!!.spelling!=0L)}
                        if(!ready)SystemClock.sleep(8)
                    }
                    check(ready){"Matching spelling/candidate draw timed out"}
                    var pageHash=""
                    if(warmProfile>0)ui {
                        if(lexMode!=null && pass==0 && text==bursts.first())
                            data.put("englishReadyAfterFirstWord",indexReady())
                        val page=(words.get(ime) as List<*>).filterIsInstance<Cand>().take(12)
                        val bytes=JSONArray(page.map {listOf(it.w,it.n,it.py,it.nativeChoice?.raw)}).toString().toByteArray()
                        pageHash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
                    }
                    if(backlog)rows.put(JSONObject().put("flags",SpellingAssist.correctionFlags).put("input",text).put("pass",pass).put("gap",gap)
                        .put("end",strokes.size).apply {if(frame)put("clock",collectFrames);if(warmProfile>0)put("pageHash",pageHash)})
                    else rows.put(JSONObject().put("length",text.length).put("finalFirstMs",active!!.primary/1e6)
                        .put("finalCompleteMs",active!!.complete/1e6))
                }
            }
        } finally {
            sampler?.shutdownNow()
            currentSample.set(null);frameSampler?.shutdownNow()
            frameSampler?.awaitTermination(3,java.util.concurrent.TimeUnit.SECONDS)
            try {
                i.runOnMainSync {
                    collectFrames=false;clock?.removeFrameCallback(frameCallback)
                    ime.testQueryObserver=null
                    kb.viewTreeObserver.removeOnDrawListener(listener)
                    if(frame)kb.viewTreeObserver.removeOnPreDrawListener(preDraw)
                    restoreLayers.asReversed().forEach {it()}
                }
            } finally {
                applyProbe?.finish()
            }
        }
        if (applyProbe != null) data.put("applyProbe", applyProbe.report(ime))
        if(lexMode!=null) {
            data.put("englishReadyAtEnd",indexReady())
            check(!data.getBoolean("englishReadyBeforeSecondKey") &&
                data.getBoolean("englishReadyAfterFirstWord")==lexMode.endsWith("-on") &&
                data.getBoolean("englishReadyAtEnd")==lexMode.endsWith("-on"))
        }
        val pipeline=JSONArray()
        for(s in strokes) {
            val row=JSONObject().put("length",s.input.length).put("dispatch",s.dispatch)
                .put("spelling",s.spelling).put("primary",s.primary).put("complete",s.complete)
                .put("input",s.input)
                .put("targetDraw",s.targetDraw)
            if(!backlog)row.put("firstWord",s.firstWord).put("finalWord",s.finalWord)
            else {
                row.put("revision",s.revision).put("startNs",s.start-strokes.first().start)
                before[s.revision]?.let { prior ->
                    row.put("prefix",if(s.input.startsWith(prior))prior.length else -1)
                }
                if(sampleFrames)row.put("postApplySamples",JSONObject().apply {
                    stacks[s.revision]?.forEach {(kind,count)->put(kind,count.get())}
                })
                pendingAtPost[s.revision]?.forEach {(stage,pending)->row.put(stage+"HadPending",pending)}
                atFirst[s.revision]?.let { row.put("matched",s.input==it).put("events",eventCount.getValue(s.revision)) }
            }
            if(s.head.isNotEmpty())row.put("head",JSONArray(s.head.map{listOf(it.w,it.n,it.py,it.correction,it.abbr,it.nativeChoice?.raw)}))
            checkNotNull(timeline[s.revision]){"Missing query submission"}.forEach { (stage,time) ->
                row.put(stage,time-s.start)
            }
            pipeline.put(row)
        }
        data.put("pipelineNs",pipeline)
        if(warmProfile>0)data.put("firstStrokeStartNs",strokes.first().start)
        if(warmProfile==4)data.put("layerSpans",JSONArray(layerSpans)).put("layersRestored",restoreLayers.size==2).put("layerRecording","test-wrapper-rerecord-v2")

        if(backlog) {
            data.put("strokeCount",strokes.size).put("gapsMs",JSONArray(gaps))
                .put("fuzzyCount",Lexicon.fuzzyRules.size).put("vu",Prefs.FUZZY_V_U in Lexicon.fuzzyRules)
            if(sampleFrames)data.put("samplerMs",4)
            if(frame)data.put("clockFrames",JSONArray(frameTimes.map {v->v.toMutableList().apply {
                this[0]-=strokes.first().start;this[1]-=strokes.first().start
            }}))
            check(FcitxEngine.ready && FcitxEngine.nativeBatchEnabled && FcitxEngine.batchPrimaryPrefix)
            ui {ime.onKey(Key(Kind.RESET));check(current().isEmpty())}
            return
        }
        if(tapRefresh) {
            data.put("strokeCount",strokes.size).put("gapsMs",JSONArray(if(prefix)listOf(0,35,70) else listOf(35,70)))
            if(!prefix) {
                ui {check(current().isEmpty())}
                compareFirstRestore(data)
            }
            check(rows.length()==(if(prefix)72 else 76) && (0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
            return
        }
        fun metric(label:String,values:List<Long>) {
            val v=values.filter { it>0 }.sorted()
            check(v.isNotEmpty())
            data.put(label,JSONObject().put("n",v.size).put("p50Ms",v[(v.size-1)/2]/1e6)
                .put("p95Ms",v[(v.size*95-1)/100]/1e6).put("maxMs",v.last()/1e6))
        }
        metric("dispatch",strokes.map{it.dispatch})
        metric("spellingDraw",strokes.map{it.spelling})
        metric("candidateDraw",strokes.map{it.primary})
        metric("finalDraw",strokes.map{it.complete})
        data.put("delayAfterKeyMs",if(repair)35 else 45).put("strokeCount",strokes.size)
        var animated=0
        ui {
            ime.onKey(Key(Kind.RESET))
            // The physical symbol shortcut is on the nine-key board, not QWERTY.
            Prefs.of(ime).edit().putString(Prefs.LAYOUT,"9")
                .putString(Prefs.TOOLS,"emoji,layout,edit,translate,handwrite,voice").commit()
        }
        SystemClock.sleep(250)
        ui {
            val alpha=col.alpha
            fun verify(id:String,kind:Kind?) {
                if(kind==null)check(!kb.isShown && tree(col).any {it.contentDescription=="返回" && it.isShown})
                else check(kb.isShown && board().any { it.kind==kind })
                val cover=swaps.containsKey(col)
                val pulse=bases.containsKey(kb) || kb.translationY!=0f
                if(cover || pulse || col.alpha!=alpha)animated++
                rows.put(JSONObject().put("switch",id).put("cover",cover).put("pulse",pulse).put("sameAlpha",col.alpha==alpha))
            }
            fun key(k:Kind)=tap(board().first {it.kind==k})
            fun symbol(number:Boolean) {
                val button=tree(col).first {it.isShown && if(number) it is TextView && it.text=="123" else it.contentDescription=="返回"}
                check(button.performClick())
            }
            key(Kind.NUM);verify("letters-num",Kind.ABC)
            key(Kind.SYM);verify("num-symbol",null)
            symbol(false);verify("symbol-letters",Kind.NUM)
            key(Kind.SYM);verify("letters-symbol",null)
            symbol(true);verify("symbol-num",Kind.ABC)
            key(Kind.ABC);verify("num-letters",Kind.NUM)
            val activeTool=CandidateBar::class.java.getDeclaredField("activeTool").apply { isAccessible=true }
            fun tool(id:String,expected:String?) {
                ime.onTool(id)
                check(activeTool.get(bar)==expected) { "Wrong active tool after "+id }
                check(kb.isShown==(expected==null || expected=="translate"))
                val strip=tree(col).filterIsInstance<SinkStrip>().firstOrNull { it.isShown }
                val moving=swaps.containsKey(col) || bases.containsKey(kb) || col.alpha!=alpha ||
                    strip?.let {it.translationY!=0f || it.alpha!=1f}==true
                if(moving)animated++
                rows.put(JSONObject().put("tool",id).put("moving",moving))
            }
            tool("more","more")
            tool("emoji","emoji")
            tool("edit","edit")
            tool("edit",null)
            tool("translate","translate")
            tool("layout","layout")
            tool("layout",null)
        }
        data.put("animatedSwitches",animated)
        // Isolate the two synchronous spelling operations from native decoder time.
        val displays=mutableListOf<Long>()
        val feedback=mutableListOf<Long>()
        val signature=MessageDigest.getInstance("SHA-256")
        val reading="wo xiang xian da zhe duan hua ran hou zai ji xu xie ge chang ju zi"
        repeat(4) { round ->
            for(rawText in listOf(texts.last(),texts.last().replace("xiang","xianh"),"ni'hao","nue","tingbuchuali")) {
                for(n in 1..rawText.length) {
                    val part=rawText.take(n)
                    val input=part.map(Char::toString)
                    val t=System.nanoTime()
                    val display=Lexicon.streamingDisplay(input)
                    val u=System.nanoTime()
                    val target=if(rawText.length>20)reading else if(rawText=="nue")"nve" else if(rawText=="ni'hao")"ni hao" else "ting bu chu lai"
                    val result=SpellingAssist.feedback(part,target)
                    val v=System.nanoTime()
                    if(round>0) { displays.add(u-t);feedback.add(v-u) }
                    signature.update((display+"|"+result.errors.joinToString("")+"|"+result.swaps.joinToString(",")+"\n").toByteArray())
                }
            }
        }
        metric("streamingDisplay",displays)
        metric("feedback",feedback)
        data.put("outputDigest",signature.digest().joinToString(""){"%02x".format(it.toInt() and 255)})
        ui {
            val offset=PinyinTab::class.java.getDeclaredField("offsetX").apply { isAccessible=true }
            val bubble=PinyinTab(ime) {}
            val spec=View.MeasureSpec.makeMeasureSpec(ime.resources.displayMetrics.widthPixels,View.MeasureSpec.AT_MOST)
            fun measure(v:PinyinTab) {
                v.measure(spec,spec)
                v.layout(0,0,v.measuredWidth,v.measuredHeight)
            }
            var reused=0
            var checked=0
            for(limit in listOf(0,220,340)) {
                bubble.widthLimit=limit
                for(n in listOf(2,24,38,50,32,8,1)) {
                    val sample=texts.last().take(n)
                    bubble.set(sample,-1)
                    if(bubble.isLayoutRequested || bubble.width==0) measure(bubble) else reused++
                    val reference=PinyinTab(ime) {}
                    reference.widthLimit=limit
                    reference.set(sample,-1)
                    measure(reference)
                    check(bubble.width==reference.width && bubble.height==reference.height &&
                        offset.getFloat(bubble)==offset.getFloat(reference)) { "Compact spelling geometry diverged" }
                    checked++
                }
            }
            data.put("geometryChecks",checked).put("compactLayoutReused",reused)
            check(reused>0)
        }
        check(animated==0){"Keyboard switches still animate: "+animated}
    }

    /** Replay the same synthetic native state before each selection. Alternate
     * old/new order to distinguish restore work from live scheduling jitter. */
    internal fun compareFirstRestore(data:JSONObject,host:Instrumentation?=null,authorized:Boolean=false,checkpoint:String="") {
        val emulator=android.os.Build.HARDWARE=="ranchu"
        check(emulator || host!=null && authorized && checkpoint.matches(Regex("[a-f0-9]{32}")) &&
            java.io.File(host.targetContext.filesDir,"qa-phone-checkpoint-$checkpoint.bin").isFile)
        val rows=JSONArray()
        data.put("restorePairs",rows)
        fun stage(raw:String):List<Cand> {
            var page=emptyList<Cand>()
            try {
                FcitxEngine.candidatesLive(raw.map(Char::toString),{true}) {
                    page=it
                    throw java.util.concurrent.CancellationException()
                }
            }catch(_:java.util.concurrent.CancellationException) {check(page.isNotEmpty())}
            return page
        }
        try {
            val fixtures=listOf("tingbuchuali" to "tingbuchulai","dabuchuali" to "dabuchulai")+
                listOf("jitnia","jitnian").flatMap { raw -> listOf("jintian","ji","").map {raw to it} }
            for((raw,variant) in fixtures) {
                FcitxEngine.clear()
                val page=stage(raw)
                val first=page.first()
                check(first.nativeChoice?.raw==raw && first.n==raw.length)
                repeat(6) {round->
                    for(on in listOf(round%2==1,round%2==0)) {
                        FcitxEngine.clear()
                        if(variant.isNotEmpty())stage(variant)
                        val steps=linkedMapOf<String,Long>()
                        val counters=FcitxEngine.batchCounters()
                        val n=FcitxEngine.consume(first,false,on){steps[it]=System.nanoTime()}
                        val hits=FcitxEngine.batchCounters()[1]-counters[1]
                        val start=steps.getValue("consumeStart")
                        val mixed="consumeMixedRestore" in steps
                        rows.put(JSONObject().put("input",raw).put("round",round).put("enabled",on)
                            .put("mixed",mixed).put("word",if(emulator)first.w else null).put("from",variant)
                            .put("consumed",n).put("batchHits",hits).put("replayed","consumeBatchRestore" in steps)
                            .put("retried","consumeRetry" in steps)
                            .put("prepareMs",(steps.getValue("consumePrepared")-start)/1e6)
                            .put("nativeMs",(steps.getValue("consumeEnd")-start)/1e6))
                        check(n==raw.length && "consumeInputDiffers" in steps && "consumeRetry" !in steps)
                        if(raw.startsWith("jit") && FcitxEngine.nativeBatchEnabled)check(mixed==on && (!on || hits==1L))
                    }
                }
                if(variant=="jintian") {
                    // A native prefix within this page must still use its own
                    // actual boundary. Compare with the ordinary selection.
                    val partial=page.first { it.nativeChoice?.raw==raw && it.n<raw.length }
                    fun select(c:Cand,on:Boolean):Pair<Int,List<String>> {
                        FcitxEngine.clear()
                        stage(variant)
                        val events=mutableListOf<String>()
                        return FcitxEngine.consume(c,false,on){events.add(it)} to events
                    }
                    val baseline=select(partial,false).first
                    val (n,events)=select(partial,true)
                    check(n==baseline && n in 1 until raw.length && "consumeBatchRestore" !in events)
                    // Simulate an overestimated boundary on the same spelling.
                    val stale=Cand(partial.w,raw.length,null,0f,py=first.py,nativeChoice=first.nativeChoice)
                    val (actual,trace)=select(stale,true)
                    data.put(raw+"Guard",JSONObject().put("nativeLength",baseline).put("partial",n)
                        .put("stale",actual).put("retry","consumeRetry" in trace))
                    check(actual==baseline && (!FcitxEngine.nativeBatchEnabled || "consumeRetry" in trace))
                }
            }
        } finally {FcitxEngine.clear()}
    }
}
