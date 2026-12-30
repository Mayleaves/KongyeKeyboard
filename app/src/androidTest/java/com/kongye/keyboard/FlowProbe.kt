package com.kongye.keyboard

import android.app.Instrumentation
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Emulator only. Snapshot the actual IME tree on draw, never inject a decoder delay.
 * A passing probe means the trace and state restoration are complete. Visual and
 * selection checks (including baseline defects) are reported separately. */
object FlowProbe {
    private val inputs=linkedMapOf(
        "zhognguo" to "中国","jeude" to "觉得","xieixe" to "谢谢","jintain" to "今天",
        "sjabuhui" to "啥不会","weihsi" to "卫视","shoyui" to "手艺",
        "zhongguo" to "中国","shijian" to "时间","juede" to "觉得","xiexie" to "谢谢","nuhao" to "你好")
    private fun now()=SystemClock.uptimeMillis()

    fun run(i:Instrumentation,token:String,mode:String) {
        check(android.os.Build.HARDWARE=="ranchu" && android.os.Build.MODEL.startsWith("sdk_"))
        check(mode in setOf("flow-35","flow-50","flow-70","flow-actions"))
        val ctx=i.targetContext
        val prefs=Prefs.of(ctx)
        val saved=prefs.all.toMap()
        val oldFlags=SpellingAssist.correctionFlags
        val oldFuzzy=Lexicon.fuzzyRules
        val oldLearning=Lexicon.learningEnabled
        fun digest(name:String):ByteArray? {
            val f=File(ctx.filesDir,name)
            return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()) else null
        }
        val personal=digest("user_lexicon.txt")
        val stats=digest("typing-stats.json")
        val cases=JSONArray()
        val result=JSONObject().put("mode",mode).put("pid",android.os.Process.myPid()).put("runToken",token)
            .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",cases)
        var live:KongyeIME?=null
        var failure=""
        var passed=false
        fun editor(ime:KongyeIME):Boolean {
            val info=ime.currentInputEditorInfo ?: return false
            return ime.isInputViewShown && ime.currentInputConnection!=null && info.fieldId==300 &&
                info.packageName==ctx.packageName+".test" &&
                info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0
        }
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))}else emptyList())
        fun ui(block:()->Unit) {
            var problem:Throwable?=null
            i.runOnMainSync{try{block()}catch(t:Throwable){problem=t}}
            problem?.let{throw it}
        }
        fun await(label:String,delay:Long=4,ready:()->Boolean) {
            val deadline=now()+15000
            while(now()<deadline) {
                var ok=false
                ui{ok=ready()}
                if(ok)return
                SystemClock.sleep(delay)
            }
            error("Timed out waiting for $label")
        }
        var observer:ViewTreeObserver?=null
        var draw:ViewTreeObserver.OnDrawListener?=null
        try {
            val fuzzy=Prefs.fuzzySelection(ctx).ifEmpty{setOf(Prefs.FUZZY_V_U)}
            check(prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(Prefs.ABBR,true)
                .putBoolean(Prefs.ZH,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.VAULT,false)
                .putBoolean(Prefs.SPLIT_LAYOUT,false).putBoolean(V3Prefs.ORIENTATION_LAYOUT,false)
                .putString(Prefs.LAYOUT,"26").putBoolean(V3Prefs.STATS_ENABLED,false)
                .putInt(V3Prefs.PINYIN_POSITION,0).putBoolean(V3Prefs.FEEDBACK,true)
                .putBoolean(V3Prefs.RECOGNIZE_ENGLISH,true).putBoolean(V3Prefs.MIXED,false)
                .putBoolean(V3Prefs.CORRECTION_ENABLED,true).putBoolean(V3Prefs.CORRECT_NEAR,true)
                .putBoolean(V3Prefs.CORRECT_SWAP,true).putBoolean(V3Prefs.CORRECT_EXTRA,false)
                .putBoolean(V3Prefs.CORRECT_MISSING,false).putBoolean(V3Prefs.FUZZY_ENABLED,true)
                .putString(Prefs.FUZZY,fuzzy.joinToString(",")).commit())
            Lexicon.load(ctx)
            PinyinEngine.initialize(ctx)
            Lexicon.learningEnabled=false
            Lexicon.fuzzyRules=Prefs.fuzzy(ctx)
            SpellingAssist.configure(ctx)
            val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(
                "am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0"
            )).use{it.readBytes()}
            lateinit var kb:KeyboardView
            await("protected editor",30L) {
                val view=WindowInspector.getGlobalWindowViews().flatMap(::tree).filterIsInstance<KeyboardView>()
                    .firstOrNull{it.isShown && !it.preview && it.zh && it.width>0 && (it.listener as? KongyeIME)?.let(::editor)==true}
                if(view!=null){kb=view;live=kb.listener as KongyeIME}
                live!=null
            }
            i.waitForIdleSync()
            val ime=checkNotNull(live)
            fun safe(){check(editor(ime) && kb.isShown && kb.listener===ime){"Lost protected keyboard or editor"}}
            lateinit var bar:CandidateBar
            lateinit var tab:PinyinTab
            ui {
                safe()
                val views=tree(kb.rootView)
                bar=views.filterIsInstance<CandidateBar>().first{it.listener===ime && it.isShown}
                tab=views.filterIsInstance<PinyinTab>().single()
                result.put("fuzzyRules",JSONArray(Lexicon.fuzzyRules.toList())).put("abbreviations",prefs.getBoolean(Prefs.ABBR,false))
                    .put("mixed",V3Prefs.enabled(ctx,V3Prefs.MIXED)).put("feedback",V3Prefs.enabled(ctx,V3Prefs.FEEDBACK))
                    .put("recognizeEnglish",V3Prefs.enabled(ctx,V3Prefs.RECOGNIZE_ENGLISH))
                check(Lexicon.fuzzyRules==fuzzy && SpellingAssist.correctionFlags==3)
            }
            fun before():String {
                safe()
                return checkNotNull(ime.currentInputConnection!!.getTextBeforeCursor(128,0)).toString()
            }
            // Literal field lookups follow the release test APK's R8 mapping.
            val rawField=KongyeIME::class.java.getDeclaredField("seq").apply{isAccessible=true}
            val revField=KongyeIME::class.java.getDeclaredField("candidateRevision").apply{isAccessible=true}
            val resolvedField=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply{isAccessible=true}
            val busy=KongyeIME::class.java.getDeclaredField("candidatesPending").apply{isAccessible=true}
            val candidates=KongyeIME::class.java.getDeclaredField("cands").apply{isAccessible=true}
            val rows=KeyboardView::class.java.getDeclaredField("rows").apply{isAccessible=true}
            val spelling=PinyinTab::class.java.getDeclaredField("text").apply{isAccessible=true}
            val errors=PinyinTab::class.java.getDeclaredField("errors").apply{isAccessible=true}
            val swaps=PinyinTab::class.java.getDeclaredField("swaps").apply{isAccessible=true}
            val shown=CandidateBar::class.java.getDeclaredField("items").apply{isAccessible=true}
            val barMode=CandidateBar::class.java.getDeclaredField("mode").apply{isAccessible=true}
            val starts=CandidateBar::class.java.getDeclaredField("starts").apply{isAccessible=true}
            val widths=CandidateBar::class.java.getDeclaredField("widths").apply{isAccessible=true}
            val scroll=CandidateBar::class.java.getDeclaredField("scrollPos").apply{isAccessible=true}
            fun raw()=(rawField.get(ime) as List<*>).joinToString("")
            fun resolved()=(resolvedField.get(ime) as List<*>).joinToString("")
            fun ready()=rawField.get(ime)==resolvedField.get(ime) && !busy.getBoolean(ime)
            @Suppress("UNCHECKED_CAST") fun words()=candidates.get(ime) as List<Cand>
            @Suppress("UNCHECKED_CAST") fun items()=shown.get(bar) as List<CandItem>
            @Suppress("UNCHECKED_CAST") fun board()=(rows.get(kb) as List<Row>).flatMap{it.keys}
            fun display()=if(tab.isShown)spelling.get(tab) as String else bar.inputSpelling
            fun point(t:Long):JSONObject {
                val text=raw()
                val resolvedText=resolved()
                val stage=when {
                    text.isEmpty()->"idle"
                    text!=resolvedText->"waiting"
                    busy.getBoolean(ime)->"primary"
                    else->"final"
                }
                val mask=errors.get(tab) as BooleanArray
                return JSONObject().put("t",t).put("raw",text).put("revision",revField.getInt(ime))
                    .put("resolved",resolvedText).put("stage",stage).put("spelling",display())
                    .put("errors",if(tab.isShown)JSONArray(mask.indices.filter{mask[it]})else JSONArray())
                    .put("swaps",if(tab.isShown)JSONArray(swaps.get(tab) as List<*>)else JSONArray())
            }
            fun choice(c:Cand)=JSONObject().put("word",c.w).put("n",c.n).put("py",c.py?:JSONObject.NULL)
                .put("correction",c.correction).put("abbr",c.abbr).put("fuzzy",c.fuzzy)
            var frames:JSONArray?=null
            var target=""
            var captureFailure:Throwable?=null
            val sync=JSONObject()
            var flash=0
            draw=ViewTreeObserver.OnDrawListener {
                val at=now()
                try {
                    if(flash==1 && !sync.has("t"))sync.put("t",at)
                    if(flash==2 && !sync.has("off"))sync.put("off",at)
                    frames?.let {output->
                        safe()
                        val frame=point(at)
                        val page=words()
                        val list=if(bar.isShown && barMode.get(bar)==CandidateBar.Mode.CANDS)items() else emptyList()
                        val top=JSONArray()
                        for(n in 0 until minOf(3,list.size)) {
                            val item=list[n]
                            val c=page.getOrNull(n)?.takeIf{it.w==item.w && it.n==item.consumed}
                            top.put((c?.let(::choice) ?: JSONObject().put("word",item.w).put("n",item.consumed)
                                .put("py",item.py?:JSONObject.NULL)).put("shownPy",item.py?:JSONObject.NULL))
                        }
                        val rank=if(frame.getString("stage") in listOf("primary","final"))
                            page.indexOfFirst{it.w==target && it.n==frame.getString("raw").length}+1 else 0
                        output.put(frame.put("top",top).put("rank",rank).put("barMode",checkNotNull(barMode.get(bar)).toString()))
                    }
                }catch(t:Throwable){captureFailure=t}
            }
            fun event(v:View,action:Int,down:Long,x:Float,y:Float) {
                safe()
                val e=MotionEvent.obtain(down,now(),action,x,y,0)
                try {check(v.onTouchEvent(e))} finally {e.recycle()}
            }
            fun tap(ch:Char):Pair<Long,Long> {
                safe()
                val k=board().first{when(ch){
                    '<'->it.kind==Kind.DEL
                    ' '->it.kind==Kind.SPACE
                    else->it.kind==Kind.LETTER && it.letters==ch.toString()
                }}
                val x=k.rect.centerX()
                val y=k.rect.centerY()
                val down=now()
                event(kb,MotionEvent.ACTION_DOWN,down,x,y)
                val up=now()
                event(kb,MotionEvent.ACTION_UP,down,x,y)
                return down to up
            }
            fun clear() {
                ui {
                    safe()
                    frames=null
                    ime.onKey(Key(Kind.RESET))
                    if(before().isNotEmpty())ime.currentInputConnection!!.deleteSurroundingText(128,0)
                }
                await("empty editor"){raw().isEmpty() && before().isEmpty()}
            }
            // Identical prelude in every process. No artificial decoder delay.
            clear()
            for(c in "nihao"){ui{tap(c)};SystemClock.sleep(45)}
            await("warm-up"){safe();raw()=="nihao" && ready()}
            clear()
            i.waitForIdleSync()
            val marker=ColorDrawable(0xffff00ff.toInt())
            ui {
                safe()
                val xy=IntArray(2)
                bar.getLocationOnScreen(xy)
                val mx=bar.width/2-48
                val my=bar.height/2-24
                marker.setBounds(mx,my,mx+96,my+48)
                sync.put("x",xy[0]+mx).put("y",xy[1]+my).put("width",96).put("height",48)
                    .put("barY",xy[1]).put("barHeight",bar.height).put("barWidth",bar.width)
                result.put("sync",sync).put("clock",JSONObject().put("uptimeMs",now())
                    .put("elapsedNs",SystemClock.elapsedRealtimeNanos()).put("elapsedMs",SystemClock.elapsedRealtime()))
                observer=bar.viewTreeObserver
                observer!!.addOnDrawListener(draw)
                flash=1
                bar.overlay.add(marker)
                bar.invalidate()
            }
            await("video sync"){sync.has("t")}
            SystemClock.sleep(240)
            ui {flash=2;bar.overlay.remove(marker);bar.invalidate()}
            await("video sync off"){sync.has("off")}
            SystemClock.sleep(180)
            fun runCase(input:String,gap:Int,action:String="target") {
                clear()
                val isEdit=action=="edit"
                val end=if(isEdit)"juede" else input
                val id=when(action){"target"->input;"edit"->"edit";else->"$action-$input"}
                val steps=if(isEdit)listOf("jeude","<<","de","<<<<","uede") else listOf(input)
                val keys=JSONArray()
                val draws=JSONArray()
                val row=JSONObject().put("id",id).put("raw",end).put("target",inputs.getValue(end))
                    .put("intervalMs",gap).put("action",action).put("passed",false)
                    .put("keys",keys).put("frames",draws)
                cases.put(row)
                ui {
                    safe()
                    row.put("mask",SpellingAssist.correctionFlags).put("position",prefs.getInt(V3Prefs.PINYIN_POSITION,0))
                    check(SpellingAssist.correctionFlags==if(action=="off")0 else 3)
                    target=inputs.getValue(end)
                    frames=draws
                }
                var expected=""
                var lastDown=0L
                for((part,letters) in steps.withIndex()) {
                    if(part>0)SystemClock.sleep(240)
                    for(ch in letters) {
                        val wait=lastDown+gap-now()
                        if(wait>0)SystemClock.sleep(wait)
                        ui {
                            val (t,up)=tap(ch)
                            val after=now()
                            lastDown=t
                            expected=if(ch=='<')expected.dropLast(1)else expected+ch
                            keys.put(point(t).put("key",ch.toString()).put("up",up).put("after",after).put("part",part))
                            check(raw()==expected){"$id: raw input diverged at $expected; got ${raw()}"}
                        }
                    }
                }
                check(expected==end)
                val quick=action=="quick" || action=="hold" || action=="space"
                if(!quick)SystemClock.sleep(500)
                fun currentFrame():Boolean {
                    captureFailure?.let{throw it}
                    val f=draws.optJSONObject(draws.length()-1) ?: return false
                    if(f.getString("raw")!=end || f.getInt("revision")!=revField.getInt(ime) ||
                        raw()!=end || resolved()!=end || words().isEmpty() ||
                        f.getJSONArray("top").optJSONObject(0)?.getString("word")!=words().first().w)return false
                    val stage=f.getString("stage")
                    if(quick)return stage=="primary" || stage=="final"
                    if(!ready())return false
                    if(stage=="final")return true
                    // The same visible page can finish without another traversal.
                    // Verify the drawn choices, without inventing a final draw timestamp.
                    val shownPage=f.getJSONArray("top")
                    if(stage!="primary" || f.getString("spelling")!=display() ||
                        shownPage.length()!=minOf(3,words().size))return false
                    for(index in 0 until shownPage.length()) {
                        val old=shownPage.getJSONObject(index)
                        val c=words()[index]
                        if(old.getString("word")!=c.w || old.getInt("n")!=c.n ||
                            (if(old.isNull("shownPy"))null else old.getString("shownPy"))!=items().getOrNull(index)?.py)return false
                    }
                    row.put("unchangedDraw",true)
                    return true
                }
                var down=0L
                var x=0f
                var selected:Cand?=null
                var pressed=false
                await("$id candidate draw",2L) {
                    safe()
                    if(!currentFrame())return@await false
                    val page=words()
                    val rank=page.indexOfFirst{it.w==target && it.n==end.length}+1
                    row.put("rank",rank).put("targetCandidate",page.getOrNull(rank-1)?.let(::choice)?:JSONObject.NULL)
                        .put("beforeSelection",point(now())).put("page",JSONArray(page.take(12).map(::choice)))
                    val index=if(quick)0 else rank-1
                    if(index<0 || action=="inline" || action=="off") {
                        row.put("method","observe")
                        return@await true
                    }
                    val c=page[index]
                    selected=c
                    row.put("selected",choice(c)).put("downPending",busy.getBoolean(ime))
                    if(action=="space") {
                        val (t,u)=tap(' ')
                        row.put("method","space").put("down",t).put("up",u)
                        return@await true
                    }
                    val left=(starts.get(bar) as FloatArray).getOrNull(index)?:0f
                    val width=(widths.get(bar) as FloatArray).getOrNull(index)?:0f
                    x=left+width/2-scroll.getFloat(bar)
                    val touchable=width>0 && x>0 && x<bar.width-44*ctx.resources.displayMetrics.density*bar.uiScale &&
                        items().getOrNull(index)?.w==c.w
                    down=now()
                    row.put("down",down)
                    if(touchable) {
                        row.put("method","touch").put("x",x.toDouble())
                        event(bar,MotionEvent.ACTION_DOWN,down,x,bar.height*.5f)
                        pressed=true
                    } else {
                        check(!quick){"First drawn candidate could not be touched"}
                        row.put("method","index").put("up",now())
                        ime.onCandidate(index)
                    }
                    true
                }
                if(pressed) {
                    if(action=="hold") {
                        await("$id refinement") {safe();ready() && currentFrame()}
                        SystemClock.sleep(24)
                    }
                    ui {
                        safe()
                        row.put("releaseTop",words().firstOrNull()?.w?:JSONObject.NULL).put("upPending",busy.getBoolean(ime))
                            .put("up",now())
                        event(bar,MotionEvent.ACTION_UP,down,x,bar.height*.5f)
                    }
                }
                if(selected!=null) {
                    SystemClock.sleep(120)
                    await("$id outcome") {safe();!busy.getBoolean(ime) && (raw().isNotEmpty() || before().isNotEmpty())}
                }
                ui {
                    captureFailure?.let{throw it}
                    val actual=before()
                    val remaining=raw()
                    val text=display()
                    row.put("end",now()).put("actual",actual).put("remaining",remaining).put("afterSpelling",text)
                    selected?.let {c->
                        val suffix=end.drop(c.n)
                        val matched=if(c.n==end.length)actual==c.w && remaining.isEmpty()
                            else actual.isEmpty() && remaining==suffix && text.startsWith(c.w)
                        row.put("matchesDown",matched).put("expectedRemaining",suffix)
                            .put("consumed",end.length-remaining.length)
                    }
                    frames=null
                    row.put("passed",true)
                }
            }
            if(mode=="flow-actions") {
                // Verify explicit separators and partial syllables independently
                // of whether this particular decoder puts the correction first.
                val head=Cand("中国",8,null,0f,py="zhong guo",correction=true)
                val prefix=Cand("中",5,null,0f,py="zhong",correction=true)
                for(part in listOf("zh","zho","zhon")) {
                    val display=SpellingAssist.resolvedDisplay(part,Cand("中",part.length,null,0f,py="zhong"),null)
                    check(display.text==part && display.marks.errors.none{it} && display.marks.swaps.isEmpty())
                }
                val start=SpellingAssist.resolvedDisplay("zhogn",prefix,null)
                check(start.marks.swaps==listOf(3))
                val mid=SpellingAssist.manualDisplay("zhogn'",null,false,start)
                check(mid.text=="zhogn'" && mid.marks.swaps==listOf(3))
                val end=SpellingAssist.manualDisplay("zhogn''guo",head,true,mid)
                check(end.text=="zhogn''guo" && end.marks.swaps==listOf(3))
                check(SpellingAssist.manualDisplay("zhog'nguo",head,true,null).marks.swaps.isEmpty())
                val literal=SpellingAssist.pendingDisplay("xie",null)
                val open=SpellingAssist.pendingDisplay("xiei",literal)
                val guess=SpellingAssist.resolvedDisplay("xiei",Cand("昔日",4,null,0f,py="xi ri",correction=true),open)
                check(guess.text=="xie'i" && guess.marks.errors.none{it})
                val cross=SpellingAssist.resolvedDisplay("shoyui",Cand("收益",6,null,0f,py="shou yi",correction=true),null)
                check(cross.marks.swaps==listOf(3) && cross.marks.errors.none{it})
                for(typed in listOf("zhogn","jeu","tain","ixe","hsi")) {
                    val joined=SpellingAssist.pendingDisplay(typed,null)
                    check(joined.text==typed && joined.marks.swaps.isEmpty()) { "Interim split of $typed" }
                }
                result.put("partialAndExplicitSeparators",true)
                val gaps=intArrayOf(35,50,70)
                for((idx,text) in inputs.keys.take(7).withIndex()) {
                    for((n,act) in listOf("quick","hold","space").withIndex()) runCase(text,gaps[(idx+n)%3],act)
                }
                clear()
                ui {safe();check(prefs.edit().putInt(V3Prefs.PINYIN_POSITION,1).commit())}
                i.waitForIdleSync()
                for(text in listOf("zhognguo","zhongguo"))runCase(text,50,"inline")
                clear()
                ui {
                    safe()
                    check(prefs.edit().putInt(V3Prefs.PINYIN_POSITION,0).putBoolean(V3Prefs.CORRECTION_ENABLED,false).commit())
                    SpellingAssist.configure(ctx)
                }
                i.waitForIdleSync()
                for(text in listOf("zhognguo","zhongguo"))runCase(text,50,"off")
            } else {
                val gap=mode.substringAfter('-').toInt()
                for(text in inputs.keys)runCase(text,gap)
                runCase("jeude",gap,"edit")
            }
            clear()
        } catch(t:Throwable) {
            failure=t.javaClass.simpleName+": "+t.message+" at "+t.stackTrace.take(5).joinToString()
        } finally {
            try {
                ui {
                    draw?.let {listener->observer?.takeIf{it.isAlive}?.removeOnDrawListener(listener)}
                    live?.takeIf(::editor)?.let {it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}
                }
            } finally {
                val edit=prefs.edit().clear()
                for((k,v) in saved)when(v) {
                    is String->edit.putString(k,v)
                    is Boolean->edit.putBoolean(k,v)
                    is Int->edit.putInt(k,v)
                    is Long->edit.putLong(k,v)
                    is Float->edit.putFloat(k,v)
                    is Set<*> -> @Suppress("UNCHECKED_CAST") edit.putStringSet(k,v as Set<String>)
                }
                val restored=edit.commit() && prefs.all==saved
                SpellingAssist.correctionFlags=oldFlags
                Lexicon.fuzzyRules=oldFuzzy
                Lexicon.learningEnabled=oldLearning
                val kept=personal.contentEquals(digest("user_lexicon.txt"))
                val keptStats=stats.contentEquals(digest("typing-stats.json"))
                passed=restored && kept && keptStats && failure.isEmpty() &&
                    cases.length()==(if(mode=="flow-actions")25 else 13) &&
                    (0 until cases.length()).all{cases.getJSONObject(it).getBoolean("passed")}
                File(ctx.getExternalFilesDir(null),"$mode/results.json").apply{parentFile?.mkdirs()}.writeText(
                    result.put("complete",true).put("passed",passed).put("settingsPreserved",restored)
                        .put("personalDataPreserved",kept).put("statsDataPreserved",keptStats).put("error",failure).toString())
            }
        }
        check(passed){failure.ifEmpty{"Flow capture or restoration failed"}}
    }
}
