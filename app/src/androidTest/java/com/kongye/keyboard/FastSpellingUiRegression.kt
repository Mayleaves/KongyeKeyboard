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
    /** Separate process so this list cannot warm the first-key timing probes. */
    fun runLexGuards(i:Instrumentation,token:String) {
        check(android.os.Build.HARDWARE=="ranchu" && android.os.Build.MODEL.startsWith("sdk_"))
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
        val rows=JSONArray()
        var live:KongyeIME?=null
        var error=""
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
        fun waitFor(label:String,ready:()->Boolean) {
            val deadline=SystemClock.uptimeMillis()+30000
            while(SystemClock.uptimeMillis()<deadline){
                var ok=false
                ui{ok=ready()}
                if(ok)return
                SystemClock.sleep(30)
            }
            error("Timed out waiting for $label")
        }
        try {
            check(prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(Prefs.ABBR,true)
                .putBoolean(Prefs.ZH,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.VAULT,false)
                .putBoolean(Prefs.SPLIT_LAYOUT,false).putBoolean(V3Prefs.ORIENTATION_LAYOUT,false)
                .putString(Prefs.LAYOUT,"26").putBoolean(V3Prefs.STATS_ENABLED,false)
                .putBoolean(V3Prefs.RECOGNIZE_ENGLISH,true).putBoolean(V3Prefs.MIXED,false)
                .putBoolean(V3Prefs.CORRECTION_ENABLED,true).putBoolean(V3Prefs.CORRECT_NEAR,true)
                .putBoolean(V3Prefs.CORRECT_SWAP,true).putBoolean(V3Prefs.CORRECT_EXTRA,true)
                .putBoolean(V3Prefs.CORRECT_MISSING,true).putBoolean(V3Prefs.FUZZY_ENABLED,false).commit())
            Lexicon.load(ctx)
            PinyinEngine.initialize(ctx)
            Lexicon.learningEnabled=false
            Lexicon.fuzzyRules=emptySet()
            SpellingAssist.configure(ctx)
            val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(
                "am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0"
            )).use{it.readBytes()}
            waitFor("independent editor") {
                live=WindowInspector.getGlobalWindowViews().flatMap(::tree).filterIsInstance<KeyboardView>()
                    .filter{it.isShown&&!it.preview&&it.zh}.mapNotNull{it.listener as? KongyeIME}.firstOrNull(::editor)
                live!=null
            }
            i.waitForIdleSync()
            val ime=checkNotNull(live)
            fun safe(){check(editor(ime)){"Lost protected editor"}}
            fun before():String {
                safe()
                return checkNotNull(ime.currentInputConnection!!.getTextBeforeCursor(80,0)).toString()
            }
            // Keep literal field lookups so R8 can apply the release mapping.
            val seq=KongyeIME::class.java.getDeclaredField("seq").apply{isAccessible=true}
            val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply{isAccessible=true}
            val busy=KongyeIME::class.java.getDeclaredField("candidatesPending").apply{isAccessible=true}
            val candidates=KongyeIME::class.java.getDeclaredField("cands").apply{isAccessible=true}
            val choices=listOf("fan" to "饭","fan" to "fan","man" to "慢","man" to "man",
                "can" to "餐","can" to "can","github" to "GitHub","chatgpt" to "ChatGPT")
            for((raw,target) in choices) {
                val keys=raw.map(Char::toString)
                val space=raw=="github" || raw=="chatgpt"
                val row=JSONObject().put("input",raw).put("target",target).put("passed",false)
                rows.put(row)
                ui {
                    safe()
                    ime.onKey(Key(Kind.RESET))
                    check(before().isEmpty())
                    for(key in keys){safe();ime.onKey(Key(Kind.LETTER,key))}
                }
                waitFor("$raw candidates"){safe();resolved.get(ime)==keys && !busy.getBoolean(ime)}
                ui {
                    safe()
                    check(seq.get(ime)==keys && resolved.get(ime)==keys && !busy.getBoolean(ime))
                    val mixed=V3Prefs.enabled(ctx,V3Prefs.MIXED)
                    val recognize=V3Prefs.enabled(ctx,V3Prefs.RECOGNIZE_ENGLISH)
                    val mask=SpellingAssist.correctionFlags
                    check(!mixed && recognize && mask==15)
                    @Suppress("UNCHECKED_CAST") val page=candidates.get(ime) as List<Cand>
                    val english=page.indexOfFirst {it.inputDisplay==raw && it.py.isNullOrEmpty() &&
                        it.n==raw.length && it.w==(if(space)target else raw)}
                    val at=if(space || raw==target)english else page.indexOfFirst {
                        it.w==target && it.n==raw.length && it.py==raw && !it.correction
                    }
                    row.put("mask",mask).put("mixed",mixed).put("recognizeEnglish",recognize)
                        .put("rawPreserved",true).put("targetRank",at+1).put("englishRank",english+1)
                        .put("confirmation",if(space)"space" else "candidate")
                        .put("page",JSONArray(page.take(maxOf(12,at+1,english+1)).map {c->
                            JSONObject().put("word",c.w).put("n",c.n).put("py",c.py?:JSONObject.NULL)
                                .put("correction",c.correction).put("inputDisplay",c.inputDisplay?:JSONObject.NULL)
                        }))
                    check(english>=0 && at>=0){"Missing candidate $raw -> $target"}
                    if(space)check(english==0)
                    else check(page.take(english).count{c->c.n==raw.length && c.py==raw && !c.correction &&
                        c.w.any{it in '一'..'鿿'}}>=3){"English displaced Chinese: $raw"}
                    safe()
                    if(space)ime.onKey(Key(Kind.SPACE)) else ime.onCandidate(at)
                }
                waitFor("$raw commit") {
                    safe()
                    (seq.get(ime) as List<*>).isEmpty() && before()==target
                }
                ui {
                    val committed=before()
                    check(committed==target)
                    row.put("committed",committed).put("completeCommit",true)
                    repeat(target.codePointCount(0,target.length)){safe();ime.onKey(Key(Kind.DEL))}
                }
                waitFor("$raw deletion"){before().isEmpty()}
                row.put("deleted",true).put("passed",true)
                i.waitForIdleSync()
            }
        } catch(t:Throwable) {
            error=t.javaClass.simpleName+": "+t.message
        } finally {
            try {
                ui{live?.takeIf(::editor)?.let{it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}}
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
                passed=restored && kept && keptStats && error.isEmpty() && rows.length()==8 &&
                    (0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}
                File(ctx.getExternalFilesDir(null),"lex-guards/results.json").apply{parentFile?.mkdirs()}.writeText(
                    JSONObject().put("runToken",token).put("complete",true).put("passed",passed)
                        .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                        .put("settingsPreserved",restored).put("personalDataPreserved",kept).put("statsDataPreserved",keptStats)
                        .put("error",error).put("cases",rows).toString(2))
            }
        }
        check(passed){error.ifEmpty{"Lexical protection checks or restoration failed"}}
        i.sendStatus(0,Bundle().apply{putString("stream","LEX GUARDS PASSED\n")})
    }

    fun run(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false)
    fun runReported(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,true)
    fun runEnglishPriority(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,true)
    fun runBackfill(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,true)
    fun runNewSlips(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,false,true)
    fun runCompoundSwap(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,false,true,true)
    fun runCandidateQuality(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,false,false,false,true)
    fun runCompleteSentence(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,false,true,false,false,true)
    fun runRepeatedSlip(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,false,false,false,false,false,true)
    fun runFirstBatchProbe(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,false,false,false,false,false,false,true)
    fun runRetainedCompound(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,false,false,false,false,false,false,false,true)
    fun runRetainedExact(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,false,false,false,false,false,false,false,false,true,true)
    fun runSyllableFirst(i:Instrumentation,token:String)=execute(i,token,false,false,syllableOnly=true)
    fun runNumberSymbols(i:Instrumentation,token:String)=execute(i,token,false,false,numberOnly=true)
    fun runDailyPhrases(i:Instrumentation,token:String)=execute(i,token,false,false,dailyOnly=true)
    fun runPhraseCoverage(i:Instrumentation,token:String)=execute(i,token,false,false,phraseOnly=true)
    fun runRequestedPhrases(i:Instrumentation,token:String)=execute(i,token,false,false,requestedOnly=true)
    fun runShortExact(i:Instrumentation,token:String)=execute(i,token,false,false,shortOnly=true)
    fun runUmlautAlias(i:Instrumentation,token:String,authorized:Boolean)=execute(i,token,authorized,false,umlautOnly=true)
    private fun execute(i:Instrumentation,token:String,authorized:Boolean,reportedOnly:Boolean,englishOnly:Boolean=false,backfillOnly:Boolean=false,newSlipsOnly:Boolean=false,compoundOnly:Boolean=false,qualityOnly:Boolean=false,completeOnly:Boolean=false,repeatedOnly:Boolean=false,firstBatchOnly:Boolean=false,retainedOnly:Boolean=false,exactUiOnly:Boolean=false,umlautOnly:Boolean=false,shortOnly:Boolean=false,numberOnly:Boolean=false,syllableOnly:Boolean=false,phraseOnly:Boolean=false,dailyOnly:Boolean=false,requestedOnly:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_") || authorized)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val completeRules=if(completeOnly||repeatedOnly||retainedOnly||requestedOnly)Prefs.fuzzy(ctx)else emptySet<String>()
        fun statsHash():String {val f=File(ctx.filesDir,"typing-stats.json");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}else "missing"}
        val savedStats=statsHash()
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
        val pickedText=KongyeIME::class.java.getDeclaredMethod("pendingText").apply {isAccessible=true}
        fun windowPassed():Boolean {
            if(!firstBatchOnly)return true
            val observed=(0 until rows.length()).map{rows.getJSONObject(it)}.filter{it.optBoolean("windowObserved")}
            return observed.all{it.optBoolean("passed")} && listOf("space-next","space-backspace").all{kind->observed.any{it.getString("strategy")==kind&&it.optBoolean("passed")}} && listOf("space","explicit").all {strategy->
                observed.any{it.getString("strategy")==strategy&&it.getJSONObject("atPress").getInt("n")<it.getString("input").length} &&
                observed.any{it.getString("strategy")==strategy&&it.getJSONObject("atPress").getInt("n")==it.getString("input").length}
            }
        }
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
            if(syllableOnly) {
                check(android.os.Build.MODEL.startsWith("sdk_"))
                for(raw in listOf("ying","chen"))for(fuzzy in listOf(false,true))for(abbr in listOf(true,false))
                for(path in listOf("incremental","burst","immediate","expanded","seeded-prefix")) {
                    val keys=raw.map(Char::toString)
                    val row=JSONObject().put("input",raw).put("fuzzy",fuzzy).put("abbr",abbr).put("path",path)
                    rows.put(row)
                    ui {
                        safe()
                        prefs.edit().putBoolean(Prefs.ABBR,abbr).putBoolean(V3Prefs.FUZZY_ENABLED,fuzzy)
                            .putString(Prefs.FUZZY,Prefs.FUZZY_RULES.joinToString(","){it.first})
                            .putBoolean(V3Prefs.CORRECT_EXTRA,true).putBoolean(V3Prefs.CORRECT_MISSING,true).commit()
                        Lexicon.fuzzyRules=Prefs.fuzzy(ctx)
                        SpellingAssist.configure(ctx)
                        live!!.onKey(Key(Kind.RESET))
                    }
                    if(path=="incremental" || path=="expanded" || path=="seeded-prefix") {
                        val prefix=JSONArray()
                        row.put("prefix",prefix)
                        for(n in 1..keys.size) {
                            ui {
                                safe()
                                if(path=="seeded-prefix" && n==keys.size) {
                                    // Isolate phrase retention from native ranking and personal history.
                                    val previous=if(raw=="ying")Cand("应该",n-1,null,0f,py="ying gai")
                                        else Cand("抽风",n-1,null,0f,py="chou feng")
                                    candidates.set(live,listOf(previous)+words())
                                }
                                live!!.onKey(Key(Kind.LETTER,keys[n-1]))
                            }
                            waitFor("prefix"){safe();resolved.get(live)==keys.take(n) && !pending.getBoolean(live)}
                            ui {safe();prefix.put(words().first().w)}
                        }
                    } else ui {
                        safe()
                        keys.forEach {live!!.onKey(Key(Kind.LETTER,it))}
                        check(seq.get(live)==keys)
                        if(path=="immediate")live!!.onKey(Key(Kind.SPACE))
                    }
                    var ok=true
                    var target=""
                    if(path!="immediate") {
                        waitFor("settled syllable"){safe();resolved.get(live)==keys && !pending.getBoolean(live)}
                        if(path=="expanded") {
                            ui {safe();live!!.onExpand()}
                            waitFor("expanded"){safe();views().any{it is ExpandedCandidates && it.isShown} && !pending.getBoolean(live)}
                        }
                        ui {
                            safe()
                            check(seq.get(live)==keys)
                            val head=words().take(4)
                            target=head.first().w
                            val label=views().filterIsInstance<PinyinTab>().first{it.isShown}.contentDescription.toString()
                            val feedback=SpellingAssist.feedback(raw,head.first().py.orEmpty())
                            row.put("head",JSONArray(head.map{it.w})).put("label",label).put("red",feedback.errors.any{it})
                            ok=label=="拼音："+raw && feedback.errors.none{it} && feedback.swaps.isEmpty() &&
                                head.size==4 && head.all {it.py==raw && it.n==keys.size && !it.correction && !it.abbr && it.w.length==1 && it.w[0] in '一'..'鿿'}
                            if(path=="expanded")live!!.onCandidate(0) else live!!.onKey(Key(Kind.SPACE))
                        }
                    }
                    waitFor("single commit"){safe();(seq.get(live) as List<*>).isEmpty() && !live!!.currentInputConnection!!.getTextBeforeCursor(20,0).isNullOrEmpty()}
                    ui {
                        safe()
                        val text=live!!.currentInputConnection!!.getTextBeforeCursor(20,0).toString()
                        ok=ok && text.length==1 && (if(target.isNotEmpty())text==target else text in (if(raw=="ying")"应影英营赢硬" else "陈趁称沉臣晨"))
                        row.put("committed",text).put("passed",ok).put("completeCommit",ok).put("rawPreserved",true)
                        repeat(text.length){live!!.onKey(Key(Kind.DEL))}
                    }
                    waitFor("single delete"){safe();live!!.currentInputConnection!!.getTextBeforeCursor(20,0).isNullOrEmpty()}
                }
                check((0 until rows.length()).all {rows.getJSONObject(it).getBoolean("passed")}){"Single syllable ranking"}
            } else if(numberOnly) {
                prefs.edit().putBoolean(V3Prefs.RECOGNIZE_ENGLISH,true).putInt(V3Prefs.READINGS,2)
                    .putInt(V3Prefs.GLOSS,2).commit()
                fun enter(raw:String,symbols:Boolean,emoji:Boolean) {
                    val keys=raw.map(Char::toString)
                    ui {
                        safe()
                        prefs.edit().putBoolean(V3Prefs.SYMBOLS,symbols).putBoolean(V3Prefs.EMOJI,emoji).commit()
                        live!!.onKey(Key(Kind.RESET))
                        keys.forEach{live!!.onKey(Key(Kind.LETTER,it))}
                    }
                    waitFor("number settled"){safe();resolved.get(live)==keys && !pending.getBoolean(live)}
                    ui {safe();check(seq.get(live)==keys)}
                }
                fun touch(v:View,x:Float,y:Float) {
                    val now=SystemClock.uptimeMillis()
                    for(action in intArrayOf(0,1)) {
                        val event=android.view.MotionEvent.obtain(now,now,action,x,y,0)
                        try {check(v.dispatchTouchEvent(event))}finally{event.recycle()}
                    }
                }
                fun bar()=views().filterIsInstance<CandidateBar>().first{it.isShown&&it.listener===live}
                fun barCenter(v:CandidateBar,at:Int):Float? {
                    fun field(name:String)=CandidateBar::class.java.getDeclaredField(name).apply{isAccessible=true}.get(v)
                    val width=(field("widths") as FloatArray)[at]
                    if(width<=0f)return null // The strip measures off-screen items on demand.
                    return (field("starts") as FloatArray)[at]+width/2-(field("scrollPos") as Float)
                }
                fun reveal(at:Int) {
                    // Two-character words with readings can push the fifth choice off screen.
                    repeat(6) {
                        val visible=ui {
                            safe()
                            val v=bar()
                            val end=v.width-44*ctx.resources.displayMetrics.density*v.uiScale
                            val x=barCenter(v,at)
                            if(x!=null && x>0f && x<end)return@ui true
                            val t=SystemClock.uptimeMillis()
                            for((action,fraction) in listOf(android.view.MotionEvent.ACTION_DOWN to .82f,
                                android.view.MotionEvent.ACTION_MOVE to .32f,android.view.MotionEvent.ACTION_CANCEL to .32f)) {
                                val event=android.view.MotionEvent.obtain(t,t,action,end*fraction,v.height/2f,0)
                                try {check(v.dispatchTouchEvent(event))}finally{event.recycle()}
                            }
                            false
                        }
                        if(visible) {
                            // DOWN resolves the drawn page, which can still predate a scroll.
                            val frame=java.util.concurrent.CountDownLatch(1)
                            ui {safe();val v=bar();v.postOnAnimation {v.post {frame.countDown()}}}
                            check(frame.await(3,java.util.concurrent.TimeUnit.SECONDS))
                            return
                        }
                        i.waitForIdleSync()
                    }
                }
                val equalsSign=NumberSymbolRegression.equalsSign
                for((index,raw) in (NumberSymbolRegression.codes+NumberSymbolRegression.equalsCodes).withIndex()) {
                    val equality=raw in NumberSymbolRegression.equalsCodes
                    val pair=if(equality)listOf(equalsSign) else NumberSymbolRegression.pair(index)
                    enter(raw,false,true)
                    val normal=ui{safe();words().take(4).map{it.w}.also{check(words().none{c->c.w in pair})}}
                    if(raw=="dengyu")check("等于" in normal)
                    rows.put(JSONObject().put("input",raw).put("symbolsEnabled",false).put("passed",true))
                    val targets=if(raw=="dengyu")pair+"等于" else pair
                    for(expand in listOf(false,true))for((j,target) in targets.withIndex()) {
                        diagnostic=JSONObject().put("currentSyntheticCase",JSONArray(listOf(raw,target,expand.toString())))
                        enter(raw,true,!expand)
                        if(expand) {
                            ui {safe();live!!.onExpand()}
                            waitFor("expanded number"){safe();views().any{it is ExpandedCandidates && it.isShown} && !pending.getBoolean(live)}
                        }
                        i.waitForIdleSync()
                        val at=if(!equality)4+j else ui {safe();words().indexOfFirst {it.w==target && it.n==raw.length}}
                        val row=JSONObject().put("input",raw).put("symbol",target).put("expanded",expand)
                            .put("rank",at+1).put("emojiEnabled",!expand).put("symbolsEnabled",true)
                        rows.put(row)
                        check(at in 0..7){"Missing $target in $raw"}
                        if(equality && !expand)reveal(at)
                        ui {
                            safe()
                            val page=words()
                            row.put("head",JSONArray(page.take(8).map{it.w}))
                            check(page.count{it.w==target}==1 && page[at].w==target)
                            if(equality) {
                                val sign=page.indexOfFirst { it.w==equalsSign && it.n==raw.length }
                                check(sign in 1..7)
                                if(raw=="dengyu")check(page.indexOfFirst { it.w=="等于" && it.n==raw.length } in 0 until sign)
                            } else {
                                check(page.subList(4,6).map{it.w}==pair)
                                if(!expand)check(page.take(4).map{it.w}==normal)
                            }
                            check(page[at].n==raw.length && seq.get(live)==raw.map(Char::toString))
                            if(expand) {
                                val grid=views().filterIsInstance<CandFlowView>().first{it.isShown}
                                @Suppress("UNCHECKED_CAST") val items=CandFlowView::class.java.getDeclaredField("items").apply{isAccessible=true}.get(grid) as List<String>
                                @Suppress("UNCHECKED_CAST") val boxes=CandFlowView::class.java.getDeclaredField("boxes").apply{isAccessible=true}.get(grid) as List<android.graphics.RectF>
                                check(items[at]==target)
                                val box=boxes[at]
                                val visible=android.graphics.Rect()
                                check(grid.getLocalVisibleRect(visible)&&visible.contains(box.centerX().toInt(),box.centerY().toInt()))
                                touch(grid,box.centerX(),box.centerY())
                            } else {
                                val strip=bar()
                                val x=checkNotNull(barCenter(strip,at))
                                check(x>0 && x<strip.width-44*ctx.resources.displayMetrics.density*strip.uiScale)
                                touch(strip,x,strip.height/2f)
                            }
                        }
                        waitFor("number committed"){safe();(seq.get(live) as List<*>).isEmpty() && live!!.currentInputConnection!!.getTextBeforeCursor(20,0)?.toString()==target}
                        row.put("committed",target).put("confirmation","touch")
                        ui{safe();repeat(target.length){live!!.onKey(Key(Kind.DEL))}}
                        waitFor("number delete"){safe();live!!.currentInputConnection!!.getTextBeforeCursor(20,0).isNullOrEmpty()}
                        row.put("passed",true)
                    }
                }
            } else if(umlautOnly) {
                for(fuzzyVU in listOf(false,true))for(entry in listOf(listOf("nue","虐","nve"),listOf("nve","虐","nve"),listOf("lue","略","lve"),listOf("lve","略","lve")))for(mask in listOf(0,15))for(expanded in listOf(false,true)) {
                    val raw=entry[0];val target=entry[1];val reading=entry[2];val keys=raw.map(Char::toString)
                    diagnostic=JSONObject().put("currentSyntheticCase",JSONArray(listOf(raw,target,mask.toString(),expanded.toString())))
                    ui{safe();prefs.edit().putString(Prefs.FUZZY,Prefs.FUZZY_V_U).putBoolean(V3Prefs.FUZZY_ENABLED,fuzzyVU).putBoolean(V3Prefs.CORRECT_NEAR,mask==15).putBoolean(V3Prefs.CORRECT_SWAP,mask==15).putBoolean(V3Prefs.CORRECT_EXTRA,mask==15).putBoolean(V3Prefs.CORRECT_MISSING,mask==15).commit();Lexicon.fuzzyRules=Prefs.fuzzy(ctx);SpellingAssist.configure(ctx);live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                    waitFor("umlaut alias settled"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                    if(expanded){ui{safe();live!!.onExpand()};waitFor("umlaut alias expanded"){safe();views().any{it is ExpandedCandidates&&it.isShown}&&resolved.get(live)==keys&&!pending.getBoolean(live)}}
                    ui{safe();check(seq.get(live)==keys);val first=words().first();check(first.w==target&&first.n==raw.length&&first.py==reading&&!first.correction){"Umlaut first candidate metadata"}
                        val tab=views().filterIsInstance<PinyinTab>().first{it.isShown};diagnostic.put("syntheticPinyinLabel",tab.contentDescription.toString());check(tab.contentDescription.toString().contains('ü')){"Umlaut display missing ü"};check(!tab.contentDescription.toString().contains('v')){"Umlaut display leaked internal v"}
                        if(expanded){val grid=views().filterIsInstance<CandFlowView>().first{it.isShown};@Suppress("UNCHECKED_CAST")val items=CandFlowView::class.java.getDeclaredField("items").apply{isAccessible=true}.get(grid)as List<String>;check(items.first()==target);live!!.onCandidate(0)}
                        else {val bar=views().filterIsInstance<CandidateBar>().first{it.isShown&&it.listener===live};val starts=CandidateBar::class.java.getDeclaredField("starts").apply{isAccessible=true}.get(bar)as FloatArray;val widths=CandidateBar::class.java.getDeclaredField("widths").apply{isAccessible=true}.get(bar)as FloatArray;val scroll=CandidateBar::class.java.getDeclaredField("scrollPos").apply{isAccessible=true}.getFloat(bar);val x=starts[0]+widths[0]/2-scroll;check(x>0&&x<bar.width-44*ctx.resources.displayMetrics.density*bar.uiScale);val now=SystemClock.uptimeMillis()
                            for((action,t)in listOf(android.view.MotionEvent.ACTION_DOWN to now,android.view.MotionEvent.ACTION_UP to now+30)){val event=android.view.MotionEvent.obtain(now,t,action,x,bar.height/2f,0);try{check(bar.dispatchTouchEvent(event))}finally{event.recycle()}}}}
                    waitFor("umlaut alias whole commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection!!.getTextBeforeCursor(20,0)?.toString()==target}
                    ui{safe();live!!.onKey(Key(Kind.DEL))};waitFor("umlaut alias delete"){safe();live!!.currentInputConnection!!.getTextBeforeCursor(20,0).isNullOrEmpty()}
                    rows.put(JSONObject().put("input",raw).put("target",target).put("reading",reading).put("fuzzyVU",fuzzyVU).put("mask",mask).put("expanded",expanded).put("rank",1).put("visibleBarTouch",!expanded).put("expandedSelectionRequest",expanded).put("rawPreserved",true).put("fullCommit",true).put("passed",true));i.waitForIdleSync();SystemClock.sleep(150)
                }
            } else if(retainedOnly || shortOnly || phraseOnly || dailyOnly || requestedOnly) {
                val daily=mapOf("qjm" to ("取件码" to "qu jian ma"),"kelejc" to ("可乐鸡翅" to "ke le ji chi"),
                    "dwyixia" to ("等我一下" to "deng wo yi xia"),"xblm" to ("下班了吗" to "xia ban le ma"),
                    "shdz" to ("收货地址" to "shou huo di zhi"),"shdizhi" to ("收货地址" to "shou huo di zhi"),
                    "wutangxb" to ("无糖雪碧" to "wu tang xue bi"),"smsh" to ("什么时候" to "shen me shi hou"),
                    "shyp" to ("生活用品" to "sheng huo yong pin"),"richangsh" to ("日常生活" to "ri chang sheng huo"),
                    "bms" to ("冰美式" to "bing mei shi"),"s'f'z'h" to ("身份证号" to "shen fen zheng hao"))
                val configs=if(requestedOnly) {
                    listOf("bzhan","shabuhui","sjabuhui","uuyuancheng","uuyc","uuyuanc","uuycheng")
                        .flatMap {raw->listOf(raw to (if(raw=="sjabuhui")1 else 0),raw to 15)}
                } else if(dailyOnly)daily.keys.map {it to 15}
                    else if(phraseOnly)listOf("wtkl","wutangkl","wu'tang'k'l","wutangkele").flatMap {listOf(it to 0,it to 15)}
                    else if(shortOnly) listOf("nani" to 0,"nani" to 15,"na'ni" to 0,"na'ni" to 15)
                    else listOf("tingbuchulai" to 0,"tingbuchulai" to 15,"tingbuchuali" to 2,"tingbuchuali" to 3,"tingbuchuali" to 15)
                for(fuzzyProfile in listOf(false,true))for(config in configs)for(expanded in listOf(false,true))for(confirm in if(!expanded&&(phraseOnly||shortOnly||exactUiOnly&&config.first=="tingbuchulai"))listOf("touch","space","immediate")else listOf("touch")) {
                    val raw=config.first;val mask=config.second;val target=if(requestedOnly)when(raw){"bzhan"->"B站";"shabuhui","sjabuhui"->"啥不会";else->"UU远程"}else if(dailyOnly)daily.getValue(raw).first else if(phraseOnly)"无糖可乐" else if(shortOnly)"那你" else "听不出来";val keys=raw.map(Char::toString)
                    val count=keys.count{it!="'"}
                    if(shortOnly)prefs.edit().putString(Prefs.FUZZY,"n-l").commit()
                    if(phraseOnly||dailyOnly||requestedOnly)prefs.edit().putString(Prefs.FUZZY,Prefs.FUZZY_RULES.joinToString(","){it.first}).commit()
                    diagnostic=JSONObject().put("currentSyntheticCase",JSONArray(listOf(raw,mask.toString(),fuzzyProfile.toString(),expanded.toString(),confirm)))
                    ui{safe();prefs.edit().putBoolean(V3Prefs.FUZZY_ENABLED,fuzzyProfile).putBoolean(V3Prefs.CORRECT_NEAR,mask and 1!=0).putBoolean(V3Prefs.CORRECT_SWAP,mask and 2!=0).putBoolean(V3Prefs.CORRECT_EXTRA,mask and 4!=0).putBoolean(V3Prefs.CORRECT_MISSING,mask and 8!=0).commit()
                        Lexicon.fuzzyRules=if(shortOnly||phraseOnly||dailyOnly||requestedOnly)Prefs.fuzzy(ctx) else if(fuzzyProfile)completeRules else emptySet()
                        SpellingAssist.configure(ctx)
                        live!!.onKey(Key(Kind.RESET))
                    }
                    fun key(ch:Char)=if(ch.toString()=="'")Key(Kind.SEP) else Key(Kind.LETTER,ch.toString())
                    if((phraseOnly||dailyOnly) && confirm=="touch") {
                        raw.forEachIndexed {index,ch->
                            ui{safe();live!!.onKey(key(ch))}
                            waitFor("phrase prefix"){safe();resolved.get(live)==keys.take(index+1)&&!pending.getBoolean(live)}
                        }
                    } else ui {
                        safe()
                        raw.forEach{live!!.onKey(key(it))}
                        check(seq.get(live)==keys)
                        if(confirm=="immediate")live!!.onKey(Key(Kind.SPACE))
                    }
                    var ordinary:Int?=null;var rank:Int?=null
                    if(confirm!="immediate") {
                    waitFor("retained ordinary settled"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                    ordinary=ui{safe();check(seq.get(live)==keys);words().indexOfFirst{it.w==target&&it.n==count}+1};check(ordinary!!>0);if(requestedOnly)check(ordinary in 1..2);if(shortOnly||phraseOnly)check(ordinary==1);if(dailyOnly)check(ordinary in 1..3)
                    if(expanded) {ui{safe();live!!.onExpand()};waitFor("retained expanded settled"){safe();views().any{it is ExpandedCandidates&&it.isShown}&&resolved.get(live)==keys&&!pending.getBoolean(live)}}
                    rank=ui{safe();check(seq.get(live)==keys);val at=words().indexOfFirst{it.w==target&&it.n==count};check(at>=0);if(exactUiOnly)check(at==if(raw=="tingbuchulai")0 else 1)
                        val c=words()[at]
                        if(requestedOnly) {
                            check(at in 0..1 && c.n==raw.length && words().count {it.w==target}==1)
                            if(target=="UU远程") {
                                // An existing full-length Fcitx match retains its own reading and selection handle.
                                val native=c.nativeChoice
                                val literal=native==null && c.py==null && c.abbr==(raw!="uuyuancheng")
                                val original=native?.schema=="fcitx/pinyin" && native.raw==raw && native.source==raw &&
                                    c.py=="U U yuan cheng" && !c.abbr
                                check(!c.correction && (literal || original)) { "Unexpected UU metadata for $raw, rank=${at+1}" }
                            }
                            else if(raw=="bzhan")check(c.py==null && !c.correction && c.nativeChoice==null)
                            else check(c.py=="sha bu hui" && c.correction==(raw=="sjabuhui"))
                        } else if(dailyOnly) {
                            check(at in 0..2 && c.py==daily.getValue(raw).second && !c.correction && !c.fuzzy)
                            check(words().count {it.w==target}==1)
                        } else if(phraseOnly) {
                            check(at==0 && c.py=="wu tang ke le" && !c.correction && c.abbr==(count<10))
                            check(words().count {it.w==target}==1)
                            val feedback=SpellingAssist.feedback(raw,c.py.orEmpty())
                            check(feedback.errors.none{it} && feedback.swaps.isEmpty())
                        } else if(shortOnly) {
                            check(("n-l" in Lexicon.fuzzyRules)==fuzzyProfile)
                            check(at==0 && c.py=="na ni" && !c.correction && !c.abbr)
                            val feedback=SpellingAssist.feedback(raw,c.py.orEmpty())
                            check(feedback.errors.none{it} && feedback.swaps.isEmpty())
                        }
                        else {check(c.py=="ting bu chu lai"&&c.correction==(raw!="tingbuchulai"));if(!fuzzyProfile)check(c.nativeChoice==null)}
                        at+1}
                    if(confirm=="space")ui{safe();live!!.onKey(Key(Kind.SPACE))}else if(expanded) {
                        val itemsField=CandFlowView::class.java.getDeclaredField("items").apply{isAccessible=true};val boxesField=CandFlowView::class.java.getDeclaredField("boxes").apply{isAccessible=true}
                        val grid=ui{views().filterIsInstance<CandFlowView>().first{it.isShown}}
                        waitFor("retained grid layout"){safe();@Suppress("UNCHECKED_CAST")val items=itemsField.get(grid)as List<String>;@Suppress("UNCHECKED_CAST")val boxes=boxesField.get(grid)as List<android.graphics.RectF>;target in items&&boxes.size==items.size}
                        ui{safe();@Suppress("UNCHECKED_CAST")val items=itemsField.get(grid)as List<String>;@Suppress("UNCHECKED_CAST")val boxes=boxesField.get(grid)as List<android.graphics.RectF>;grid.requestRectangleOnScreen(android.graphics.Rect().apply{boxes[items.indexOf(target)].roundOut(this)},true)}
                        waitFor("retained visible grid cell"){safe();@Suppress("UNCHECKED_CAST")val items=itemsField.get(grid)as List<String>;@Suppress("UNCHECKED_CAST")val boxes=boxesField.get(grid)as List<android.graphics.RectF>;val visible=android.graphics.Rect();grid.getLocalVisibleRect(visible)&&visible.contains(boxes[items.indexOf(target)].centerX().toInt(),boxes[items.indexOf(target)].centerY().toInt())}
                        ui{safe();@Suppress("UNCHECKED_CAST")val items=itemsField.get(grid)as List<String>;@Suppress("UNCHECKED_CAST")val boxes=boxesField.get(grid)as List<android.graphics.RectF>;val box=boxes[items.indexOf(target)];val now=SystemClock.uptimeMillis()
                            for((action,t)in listOf(android.view.MotionEvent.ACTION_DOWN to now,android.view.MotionEvent.ACTION_UP to now+30)){val event=android.view.MotionEvent.obtain(now,t,action,box.centerX(),box.centerY(),0);try{check(grid.dispatchTouchEvent(event))}finally{event.recycle()}}}
                    } else {
                        ui{safe();val bar=views().filterIsInstance<CandidateBar>().first{it.isShown&&it.listener===live};val at=rank!!-1
                            val starts=CandidateBar::class.java.getDeclaredField("starts").apply{isAccessible=true}.get(bar)as FloatArray;val widths=CandidateBar::class.java.getDeclaredField("widths").apply{isAccessible=true}.get(bar)as FloatArray
                            val scroll=CandidateBar::class.java.getDeclaredField("scrollPos").apply{isAccessible=true}.getFloat(bar);val x=starts[at]+widths[at]/2-scroll
                            check(x>0&&x<bar.width-44*ctx.resources.displayMetrics.density*bar.uiScale);val now=SystemClock.uptimeMillis()
                            for((action,t)in listOf(android.view.MotionEvent.ACTION_DOWN to now,android.view.MotionEvent.ACTION_UP to now+30)){val event=android.view.MotionEvent.obtain(now,t,action,x,bar.height/2f,0);try{check(bar.dispatchTouchEvent(event))}finally{event.recycle()}}}
                    }
                    }
                    waitFor("retained whole commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection!!.getTextBeforeCursor(40,0)?.toString()==target}
                    ui{safe();repeat(target.length){live!!.onKey(Key(Kind.DEL))}};waitFor("retained delete"){safe();live!!.currentInputConnection!!.getTextBeforeCursor(40,0).isNullOrEmpty()}
                    rows.put(JSONObject().put("input",raw).put("target",target).put("mask",mask).put("fuzzyProfile",fuzzyProfile).put("expanded",expanded).put("ordinaryRank",ordinary?:JSONObject.NULL).put("selectedRank",rank?:JSONObject.NULL).put("confirmation",confirm).put("visibleControlTouch",confirm=="touch").put("rawPreserved",true).put("completeCommit",true).put("passed",true))
                    i.waitForIdleSync();SystemClock.sleep(150)
                }
            } else if(firstBatchOnly) {
                ui{safe();prefs.edit().putBoolean(V3Prefs.CORRECT_EXTRA,true).putBoolean(V3Prefs.CORRECT_MISSING,true).commit();SpellingAssist.configure(ctx)}
                val windowCases=ArrayList<List<String>>()
                for((raw,target) in listOf("yiubuyiudnakane" to "有不有点卡呢","hahhazhneshikexiao" to "哈哈哈真是可笑","jinttianqizmy" to "今天天气怎么样","wojintianyaoqushangban" to "我今天要去上班"))for(strategy in listOf("space","explicit"))windowCases.add(listOf(raw,target,strategy))
                windowCases.addAll(listOf(listOf("yiubuyiudnaman","有不有点慢","space"),listOf("yiubuyiudnare","有不有点热","space"),listOf("yiubuyiudnakane","有不有点卡呢","space-next"),listOf("yiubuyiudnakane","有不有点卡呢","space-backspace")))
                for(case in windowCases) {
                    val raw=case[0];val target=case[1];val strategy=case[2]
                    val keys=raw.map(Char::toString)
                    diagnostic=JSONObject().put("currentSyntheticCase",JSONArray(listOf(raw,target,strategy)))
                    fun clearSynthetic() {safe();live!!.onKey(Key(Kind.RESET));live!!.currentInputConnection!!.deleteSurroundingText(256,256)}
                    ui{clearSynthetic();raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                    waitFor("first-batch baseline"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                    val baseline=ui{safe();check(seq.get(live)==keys);words().first().let{JSONObject().put("word",it.w).put("n",it.n).put("py",it.py)}}
                    var sample:JSONObject?=null;var attempts=0
                    while(sample==null&&attempts<3) {
                        attempts++
                        ui{clearSynthetic();raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))};check(seq.get(live)==keys)}
                        val end=SystemClock.uptimeMillis()+10000
                        while(sample==null&&SystemClock.uptimeMillis()<end) {
                            val done=ui {
                                safe();check(seq.get(live)==keys)
                                if(resolved.get(live)==keys&&words().isNotEmpty()) {
                                    if(pending.getBoolean(live)) {
                                        val first=words().first()
                                        val row=JSONObject().put("word",first.w).put("n",first.n).put("py",first.py).put("pendingAtPress",true)
                                        if(strategy.startsWith("space"))live!!.onKey(Key(Kind.SPACE))else live!!.onCandidate(0)
                                        row.put("queuedAfterPress",KongyeIME::class.java.getDeclaredField("pendingPick").apply{isAccessible=true}.get(live)!=null)
                                        row.put("remainingImmediately",JSONArray(seq.get(live)as List<*>))
                                        if(strategy=="space-next")"nihao".forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}
                                        if(strategy=="space-backspace")live!!.onKey(Key(Kind.DEL))
                                        sample=row
                                    }
                                    !pending.getBoolean(live)||sample!=null
                                }else false
                            }
                            if(done)break
                            SystemClock.sleep(1)
                        }
                    }
                    if(sample!=null) {
                        waitFor("first-batch choice settles"){safe();(seq.get(live)as List<*>).isEmpty()||resolved.get(live)==seq.get(live)&&!pending.getBoolean(live)}
                    }
                    val row=ui {safe();JSONObject().put("input",raw).put("target",target).put("strategy",strategy).put("attempts",attempts)
                        .put("baseline",baseline).put("windowObserved",sample!=null).put("atPress",sample?:JSONObject.NULL)
                        .put("remainingKeys",JSONArray(seq.get(live)as List<*>)).put("pickedText",pickedText.invoke(live))
                        .put("syntheticTextAfter",live!!.currentInputConnection!!.getTextBeforeCursor(256,0).toString())}
                    row.put("completeTargetCommitted",sample!=null&&row.getJSONArray("remainingKeys").length()==0&&row.getString("syntheticTextAfter")==target)
                    val hit=sample
                    if(hit!=null) {
                        val partial=hit.getInt("n")<raw.length
                        val expectedSuffix=keys.drop(hit.getInt("n"))
                        val valid=if(strategy=="space-next") row.getJSONArray("remainingKeys").toString()==JSONArray("nihao".map(Char::toString)).toString()&&row.getString("syntheticTextAfter")==target
                            else if(strategy=="space-backspace")row.getJSONArray("remainingKeys").length()==0&&row.getString("syntheticTextAfter")==target.dropLast(1)
                            else if(strategy=="explicit"&&partial) row.getJSONArray("remainingKeys").toString()==JSONArray(expectedSuffix).toString()&&row.getString("pickedText")==hit.getString("word")
                            else row.getBoolean("completeTargetCommitted")
                        val timing=if(strategy.startsWith("space")&&partial)hit.getBoolean("queuedAfterPress")else !hit.getBoolean("queuedAfterPress")
                        row.put("passed",valid&&timing)
                    } else row.put("passed",JSONObject.NULL)
                    rows.put(row)
                    ui{clearSynthetic()};i.waitForIdleSync();SystemClock.sleep(150)
                }
            } else if(repeatedOnly) {
                val cases=ArrayList<List<String>>()
                for(f in listOf(false,true))for(mask in listOf(11,15))for(strategy in listOf("tap","space","immediate","immediate-pick"))cases.add(listOf("yiubuyiudnakane","有不有点卡呢",mask.toString(),f.toString(),strategy))
                for(f in listOf(false,true))for((raw,target)in listOf("yiubuyiudnaman" to "有不有点慢","yiubuyiudnare" to "有不有点热"))cases.add(listOf(raw,target,"15",f.toString(),"tap"))
                for(c in cases) {
                    diagnostic=JSONObject().put("currentSyntheticCase",JSONArray(c))
                    val raw=c[0];val target=c[1];val mask=c[2].toInt();val fuzzy=c[3].toBoolean();val strategy=c[4];val keys=raw.map(Char::toString)
                    ui{safe();prefs.edit().putBoolean(V3Prefs.FUZZY_ENABLED,fuzzy).putBoolean(V3Prefs.CORRECT_NEAR,true).putBoolean(V3Prefs.CORRECT_SWAP,true).putBoolean(V3Prefs.CORRECT_EXTRA,mask and 4!=0).putBoolean(V3Prefs.CORRECT_MISSING,true).commit()
                        Lexicon.fuzzyRules=if(fuzzy)completeRules else emptySet();SpellingAssist.configure(ctx);live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}
                        check(seq.get(live)==keys);if(strategy=="immediate")live!!.onKey(Key(Kind.SPACE))else if(strategy=="immediate-pick")live!!.onCandidate(0)}
                    var rank:Int?=null
                    if(!strategy.startsWith("immediate")) {
                        waitFor("repeated repair settled"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                        rank=ui{safe();check(seq.get(live)==keys);val cs=words();val at=cs.indexOfFirst{it.w==target&&it.n==raw.length};check(at==0);check(cs.none{CandidateQuality.rejection(raw,it)!=null})
                            if(strategy=="space")live!!.onKey(Key(Kind.SPACE))else {
                                val bar=views().filterIsInstance<CandidateBar>().first{it.isShown&&it.listener===live}
                                val starts=CandidateBar::class.java.getDeclaredField("starts").apply{isAccessible=true}.get(bar)as FloatArray
                                val widths=CandidateBar::class.java.getDeclaredField("widths").apply{isAccessible=true}.get(bar)as FloatArray
                                val scroll=CandidateBar::class.java.getDeclaredField("scrollPos").apply{isAccessible=true}.getFloat(bar)
                                val x=starts[at]+widths[at]/2-scroll;check(x>0&&x<bar.width-44*ctx.resources.displayMetrics.density*bar.uiScale)
                                val time=SystemClock.uptimeMillis();for((action,t)in listOf(android.view.MotionEvent.ACTION_DOWN to time,android.view.MotionEvent.ACTION_UP to time+30)) {
                                    val event=android.view.MotionEvent.obtain(time,t,action,x,bar.height/2f,0);try{check(bar.dispatchTouchEvent(event))}finally{event.recycle()}
                                }
                            };at+1}
                    }
                    waitFor("repeated whole commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(50,0)?.toString()==target}
                    ui{safe();repeat(target.length){live!!.onKey(Key(Kind.DEL))}};waitFor("repeated deletion"){safe();live!!.currentInputConnection?.getTextBeforeCursor(50,0).isNullOrEmpty()}
                    rows.put(JSONObject().put("input",raw).put("target",target).put("mask",mask).put("fuzzyProfile",fuzzy).put("strategy",strategy).put("settledRank",rank?:JSONObject.NULL)
                        .put("visibleBarTouch",strategy=="tap").put("rawPreservedBeforeChoice",true).put("completeCommit",true).put("passed",true))
                    i.waitForIdleSync();SystemClock.sleep(150)
                }
            } else if(qualityOnly) {
                for(mask in listOf(3,15)) {
                    val raw="yiubuyiudnakane";val keys=raw.map(Char::toString)
                    ui{safe();prefs.edit().putBoolean(V3Prefs.CORRECT_NEAR,true).putBoolean(V3Prefs.CORRECT_SWAP,true).putBoolean(V3Prefs.CORRECT_EXTRA,mask and 4!=0).putBoolean(V3Prefs.CORRECT_MISSING,mask and 8!=0).commit();SpellingAssist.configure(ctx)
                        live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                    waitFor("quality ordinary"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                    for(expand in listOf(false,true)) {
                        if(expand){ui{safe();live!!.onExpand()};waitFor("quality expanded"){safe();views().any{it is ExpandedCandidates&&it.isShown}&&resolved.get(live)==keys&&!pending.getBoolean(live)}}
                        rows.put(ui{safe();check(seq.get(live)==keys);val cs=words()
                            check(cs.none{CandidateQuality.rejection(raw,it)!=null});check(cs.any{it.n<raw.length&&it.w.any{ch->ch in '一'..'鿿'}})
                            if(expand) {
                                val grid=views().filterIsInstance<CandFlowView>().first{it.isShown}
                                @Suppress("UNCHECKED_CAST")val visibleItems=CandFlowView::class.java.getDeclaredField("items").apply{isAccessible=true}.get(grid)as List<String>
                                check(visibleItems.isNotEmpty());check(visibleItems.none{w->cs.any{it.w==w&&CandidateQuality.rejection(raw,it)!=null}})
                            }
                            JSONObject().put("input",raw).put("mask",mask).put("expanded",expand).put("first",JSONArray(cs.take(12).map{it.w})).put("rawPreserved",true).put("noUnsupportedSentences",true).put("passed",true)})
                    }
                    ui{safe();live!!.onKey(Key(Kind.DEL))};waitFor("quality backspace"){safe();seq.get(live)==keys.dropLast(1)&&resolved.get(live)==keys.dropLast(1)&&!pending.getBoolean(live)}
                    ui{safe();live!!.onKey(Key(Kind.RESET));if(views().any{it is ExpandedCandidates&&it.isShown})live!!.onExpand()}
                    val correct="wojintianyaoqushangban";val target="我今天要去上班"
                    ui{safe();correct.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                    waitFor("quality exact control"){safe();resolved.get(live)==correct.map(Char::toString)&&!pending.getBoolean(live)}
                    ui{safe();val at=words().indexOfFirst{it.w==target&&it.n==correct.length};check(at==0);live!!.onCandidate(at)}
                    waitFor("quality exact commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(50,0)?.toString()==target}
                    ui{safe();repeat(target.length){live!!.onKey(Key(Kind.DEL))}};waitFor("quality exact deletion"){safe();live!!.currentInputConnection?.getTextBeforeCursor(50,0).isNullOrEmpty()}
                    rows.put(JSONObject().put("input",correct).put("mask",mask).put("target",target).put("completeCommit",true).put("backspacePassed",true).put("passed",true))
                    i.waitForIdleSync();SystemClock.sleep(150)
                }
            } else if(newSlipsOnly) {
                val choices=if(completeOnly)listOf(false,true).flatMap{f->listOf(3,15).flatMap{mask->listOf("youbuyoudiankane" to "有不有点卡呢","youbuyoudianman" to "有不有点慢","youbuyoudianre" to "有不有点热").map{(r,w)->listOf(r,w,mask.toString(),"true",f.toString())}}}else if(compoundOnly)listOf(listOf("zhaobuchuali","找不出来","2","true"),listOf("zhaobuchuali","找不出来","3","true"),listOf("zhaobuchuali","找不出来","15","true"),listOf("zhaobuchulai","找不出来","15","true"))else listOf(listOf("nhao","你好","3","true"),listOf("nhao","你好","15","true"),listOf("dabuchuali","打不出来","3","true"),listOf("dabuchuali","打不出来","15","true"),
                    listOf("nhao","你好","8","false"),listOf("nhao","你好","15","false"),listOf("dabuchuali","打不出来","3","false"),listOf("dabuchuali","打不出来","15","false"))
                for(p in choices) {
                    val raw=p[0];val target=p[1];val mask=p[2].toInt();val abbr=p[3].toBoolean();val keys=raw.map(Char::toString)
                    ui{safe();if(completeOnly){val f=p[4].toBoolean();prefs.edit().putBoolean(V3Prefs.FUZZY_ENABLED,f).commit();Lexicon.fuzzyRules=if(f)completeRules else emptySet()}
                        prefs.edit().putBoolean(Prefs.ABBR,abbr).putBoolean(V3Prefs.CORRECT_NEAR,mask and 1!=0).putBoolean(V3Prefs.CORRECT_SWAP,mask and 2!=0)
                        .putBoolean(V3Prefs.CORRECT_EXTRA,mask and 4!=0).putBoolean(V3Prefs.CORRECT_MISSING,mask and 8!=0).commit();SpellingAssist.configure(ctx)
                        live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                    waitFor("$raw new reported candidates"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                    val rank=ui{safe();check(seq.get(live)==keys);val at=words().indexOfFirst{it.w==target&&it.n==raw.length};check(at>=0){"Missing $raw -> $target"}
                        if(compoundOnly||completeOnly) {
                            val bar=views().filterIsInstance<CandidateBar>().first{it.isShown&&it.listener===live}
                            val starts=CandidateBar::class.java.getDeclaredField("starts").apply{isAccessible=true}.get(bar)as FloatArray
                            val widths=CandidateBar::class.java.getDeclaredField("widths").apply{isAccessible=true}.get(bar)as FloatArray
                            val scroll=CandidateBar::class.java.getDeclaredField("scrollPos").apply{isAccessible=true}.getFloat(bar)
                            val x=starts[at]+widths[at]/2-scroll
                            check(at<3&&x>0&&x<bar.width-44*ctx.resources.displayMetrics.density*bar.uiScale){"Compound candidate not visible"}
                            val time=SystemClock.uptimeMillis()
                            for((action,t)in listOf(android.view.MotionEvent.ACTION_DOWN to time,android.view.MotionEvent.ACTION_UP to time+30)) {
                                val e=android.view.MotionEvent.obtain(time,t,action,x,bar.height/2f,0).apply{source=android.view.InputDevice.SOURCE_TOUCHSCREEN}
                                try{check(bar.dispatchTouchEvent(e))}finally{e.recycle()}
                            }
                        }else live!!.onCandidate(at);at+1}
                    waitFor("$raw reported commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(80,0)?.toString()==target}
                    ui{safe();repeat(target.codePointCount(0,target.length)){live!!.onKey(Key(Kind.DEL))}}
                    waitFor("$raw reported delete"){safe();live!!.currentInputConnection?.getTextBeforeCursor(80,0).isNullOrEmpty()}
                    rows.put(JSONObject().put("input",raw).put("target",target).put("mask",mask).put("abbr",abbr).put("rank",rank).put("completeCommit",true).put("visibleBarTouch",compoundOnly||completeOnly).put("fuzzyProfile",completeOnly&&p[4].toBoolean()).put("rawPreserved",true).put("passed",true))
                    i.waitForIdleSync();SystemClock.sleep(150)
                }
            } else if(backfillOnly) {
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
                    "hello" to "hello","github" to "GitHub","jia" to "+","jian" to "−","jian" to "-","cheng" to "×","chu" to "÷")+
                    (if(android.os.Build.MODEL.startsWith("sdk_"))listOf("laos" to "老师","laos" to "laos") else emptyList())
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
                        if(raw=="laos")check(cs.first().w=="老师" && cs.first().n==4 && englishAt==1)
                        val row=JSONObject().put("input",raw).put("target",target).put("targetRank",index+1).put("englishRank",englishAt+1).put("first",JSONArray(cs.take(12).map{it.w})).put("passed",true)
                        if(raw in setOf("hello","github") || target=="老师")live!!.onKey(Key(Kind.SPACE))else live!!.onCandidate(index)
                        row
                    }
                    waitFor("$raw recognition commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(30,0)?.toString()==target}
                    ui{safe();repeat(target.codePointCount(0,target.length)){live!!.onKey(Key(Kind.DEL))}}
                    waitFor("$raw recognition delete"){safe();live!!.currentInputConnection?.getTextBeforeCursor(30,0).isNullOrEmpty()}
                    rows.put(snapshot);i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
                }
                if(android.os.Build.MODEL.startsWith("sdk_")) {
                    val bar=ui {safe();views().filterIsInstance<CandidateBar>().first{it.listener===live && it.isShown}}
                    val canvas=android.graphics.Canvas(android.graphics.Bitmap.createBitmap(bar.width,bar.height,android.graphics.Bitmap.Config.ARGB_8888))
                    fun send(action:Int,now:Long=SystemClock.uptimeMillis()) {
                        safe()
                        val event=android.view.MotionEvent.obtain(now,now,action,22f*ctx.resources.displayMetrics.density,bar.height*.5f,0)
                        try{check(bar.onTouchEvent(event))}finally{event.recycle()}
                    }
                    for(kind in listOf("swap-held","swap-before-draw","new-key","first-repair",
                        "missing-held","missing-before-draw","changed-length",
                        "swap-queued","missing-queued","swap-after-draw")) {
                        val raw=if(kind=="first-repair")"jignshen" else "laos"
                        val expected=if(kind=="first-repair")"精神" else "老师"
                        val target=if(kind=="swap-after-draw")"laos" else expected
                        val keys=raw.map(Char::toString)
                        val gate=java.util.concurrent.CountDownLatch(1)
                        val row=JSONObject().put("input",raw).put("gesture",kind)
                        rows.put(row)
                        try {
                            ui {
                                safe()
                                live!!.onKey(Key(Kind.RESET))
                                if(kind=="first-repair") {
                                    prefs.edit().putBoolean(V3Prefs.CORRECT_MISSING,true).putBoolean(V3Prefs.CORRECT_EXTRA,true).commit()
                                    SpellingAssist.configure(ctx)
                                    live!!.testQueryObserver={_,stage->
                                        if(stage=="finalReady")gate.await(5,java.util.concurrent.TimeUnit.SECONDS)
                                    }
                                }
                                for(key in keys)live!!.onKey(Key(Kind.LETTER,key))
                            }
                            waitFor("current page"){safe();resolved.get(live)==keys && pending.getBoolean(live)==(kind=="first-repair")}
                            ui {
                                safe()
                                val page=words()
                                row.put("initial",page.first().w).put("pending",pending.getBoolean(live))
                                check(page.first().w==expected && page.first().n==keys.size)
                                bar.draw(canvas)
                                val timestamp=SystemClock.uptimeMillis()
                                val queued=kind.endsWith("-queued")
                                val after=kind.endsWith("after-draw")
                                if(queued)SystemClock.sleep(4)
                                if(!queued && !after && !kind.endsWith("before-draw"))send(0)
                                if(kind.startsWith("swap") || kind.startsWith("missing") || kind=="changed-length") {
                                    val changed=when {
                                        kind.startsWith("missing")->page.filterNot {it.w==expected}
                                        kind=="changed-length"->listOf(Cand(expected,2,null,0f,py="lao shi"))+page.drop(1)
                                        else->page.toMutableList().apply {java.util.Collections.swap(this,0,1)}
                                    }
                                    check(changed.isNotEmpty())
                                    candidates.set(live,changed)
                                    bar.showCandidates(changed.map{CandItem(it.w,consumed=it.n)},false)
                                    if(kind.endsWith("before-draw"))send(0)else bar.draw(canvas)
                                    if(queued)send(0,timestamp)
                                    if(after)send(0)
                                    row.put("replacedBy",changed.first().w)
                                }else if(kind=="new-key")live!!.onKey(Key(Kind.LETTER,"h"))
                                send(1)
                                if(kind=="new-key")check(seq.get(live)==keys+"h")
                            }
                        } finally {
                            gate.countDown()
                            ui{live!!.testQueryObserver=null}
                        }
                        if(kind=="new-key") {
                            waitFor("changed keys"){safe();resolved.get(live)==keys+"h" && !pending.getBoolean(live)}
                            ui {safe();check(seq.get(live)==keys+"h");live!!.onKey(Key(Kind.RESET))}
                        } else {
                            waitFor("word at touch down"){safe();(seq.get(live)as List<*>).isEmpty() && live!!.currentInputConnection?.getTextBeforeCursor(30,0)?.toString()==target}
                            ui {safe();row.put("committed",target);repeat(target.length){live!!.onKey(Key(Kind.DEL))}}
                        }
                        waitFor("empty after tap"){safe();live!!.currentInputConnection?.getTextBeforeCursor(30,0).isNullOrEmpty()}
                        row.put("passed",true)
                    }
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
            diagnostic=ui {val prior=diagnostic;JSONObject().put("case",prior.opt("currentSyntheticCase")).put("syntheticTextBeforeCursor",live?.takeIf{it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.currentInputConnection?.getTextBeforeCursor(80,0)?.toString()).put("seq",JSONArray(seq.get(live)as List<*>)).put("resolved",JSONArray(resolved.get(live)as List<*>))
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
            File(ctx.getExternalFilesDir(null),if(requestedOnly)"requested-phrases-ui/results.json"else if(dailyOnly)"daily-phrases-ui/results.json"else if(phraseOnly)"phrase-coverage-ui/results.json"else if(syllableOnly)"syllable-first-ui/results.json"else if(numberOnly)"number-symbols-ui/results.json"else if(shortOnly)"short-exact-ui/results.json"else if(umlautOnly)"umlaut-alias-ui/results.json"else if(exactUiOnly)"retained-exact-ui/results.json"else if(retainedOnly)"retained-compound-ui/results.json"else if(firstBatchOnly)"first-batch-probe/results.json"else if(repeatedOnly)"repeated-slip-ui/results.json"else if(completeOnly)"complete-sentence-ui/results.json"else if(qualityOnly)"candidate-quality-ui/results.json"else if(compoundOnly)"compound-swap-ui/results.json"else if(newSlipsOnly)"phone-reported-slips-ui/results.json"else if(backfillOnly)"repair-backfill-ui/results.json"else if(englishOnly)"english-priority-ui/results.json"else if(reportedOnly)"reported-input/results.json"else "fast-spelling-ui/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("complete",true)
                .put("passed",error.isEmpty()&&windowPassed()&&rows.length()==(if(requestedOnly)56 else if(dailyOnly)48 else if(phraseOnly)64 else if(syllableOnly)40 else if(numberOnly)58 else if(shortOnly)32 else if(umlautOnly)32 else if(exactUiOnly)28 else if(retainedOnly)20 else if(firstBatchOnly)12 else if(repeatedOnly)20 else if(completeOnly)12 else if(qualityOnly)6 else if(compoundOnly)4 else if(newSlipsOnly)8 else if(backfillOnly)5 else if(englishOnly)(if(android.os.Build.MODEL.startsWith("sdk_"))27 else 15) else if(reportedOnly)66 else 41)).put("error",error).put("cases",rows)
                .put("diagnostic",diagnostic)
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash()==personal).put("statsDataPreserved",statsHash()==savedStats).toString(2))
        }
        check(error.isEmpty()&&windowPassed()&&rows.length()==(if(requestedOnly)56 else if(dailyOnly)48 else if(phraseOnly)64 else if(syllableOnly)40 else if(numberOnly)58 else if(shortOnly)32 else if(umlautOnly)32 else if(exactUiOnly)28 else if(retainedOnly)20 else if(firstBatchOnly)12 else if(repeatedOnly)20 else if(completeOnly)12 else if(qualityOnly)6 else if(compoundOnly)4 else if(newSlipsOnly)8 else if(backfillOnly)5 else if(englishOnly)(if(android.os.Build.MODEL.startsWith("sdk_"))27 else 15) else if(reportedOnly)66 else 41)&&prefs.all==saved&&hash()==personal&&(!requestedOnly||statsHash()==savedStats)){error}
        i.sendStatus(0,Bundle().apply {putString("stream",if(requestedOnly)"REQUESTED PHRASES UI PASSED: 56 complete visible choices and deletions"else if(dailyOnly)"DAILY PHRASES UI PASSED"else if(phraseOnly)"PHRASE COVERAGE UI PASSED"else if(syllableOnly)"SYLLABLE FIRST UI PASSED"else if(numberOnly)"NUMBER SYMBOLS UI PASSED: 46 taps and 12 off controls"else if(shortOnly)"SHORT EXACT UI PASSED: 32 full commits and deletions"else if(umlautOnly)"UMLAUT ALIAS UI PASSED: 32 complete choices and deletion\n"else if(exactUiOnly)"RETAINED EXACT UI PASSED: 20 visible choices, 4 settled spaces, 4 immediate spaces\n"else if(retainedOnly)"RETAINED COMPOUND UI PASSED: 20 ordinary/expanded touches, full consumption and deletion\n"else if(firstBatchOnly)"FIRST BATCH PROBE PASSED: natural confirmation windows recorded; diagnostic only\n"else if(repeatedOnly)"REPEATED SLIP UI PASSED: tap/space/immediate commits and deletion\n"else if(completeOnly)"COMPLETE SENTENCE UI PASSED: 12 visible selections and full commits\n"else if(qualityOnly)"CANDIDATE QUALITY UI PASSED: ordinary/expanded/backspace/exact commits\n"else if(compoundOnly)"COMPOUND SWAP UI PASSED: 4 full commits and deletions\n"else if(newSlipsOnly)"NEW REPORTED SLIPS UI PASSED: 8 complete commits and deletions\n"else if(backfillOnly)"REPAIR BACKFILL UI PASSED: 5 actual visible grid selections, complete consumption, deletion and restoration\n"else if(englishOnly)"ENGLISH PRIORITY UI PASSED: verified complete Chinese/English/symbol commits and deletion\n"else if(reportedOnly)"REPORTED INPUT PASSED: 66 arithmetic/fan stages, full consumption and restoration\n"else "FAST SPELLING UI PASSED: 41 tap/space/immediate/compound commits, full consumption, raw spelling, backspace and data restoration\n")})
    }
}
