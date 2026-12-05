package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Controlled phase diagnostic, not a simulation of concurrent IME startup or a ranking oracle. */
object EngineStartupRegression {
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_")) {"Startup phase probes require a dedicated emulator"}
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        val oldFlags=SpellingAssist.correctionFlags;val oldFuzzy=Lexicon.fuzzyRules;val oldLearning=Lexicon.learningEnabled
        fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
        val user=File(ctx.filesDir,"user_lexicon.txt")
        fun userHash()=if(user.exists())hash(user.readBytes())else "missing"
        val personal=userHash();val rows=JSONArray();val phases=JSONArray();val failures=JSONArray()
        // New development inputs, separate from all three versioned corpus splits.
        val inputs=listOf("gongchengshizhengzaijianchashuiguan","chufanglidexiangliaoyongwanle","xiashanqianjidezhaoyizhangheying")
        val file=File(ctx.getExternalFilesDir(null),"engine-startup/results.json").apply {parentFile?.mkdirs()}
        val result=JSONObject().put("runToken",token).put("complete",false)
            .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
            .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT)
            .put("probeSha256",hash(inputs.joinToString("\n").toByteArray()))
            .put("measurement","Sequential controlled phases with query work between phases; not elapsed concurrent IME startup, draw latency or semantic accuracy")
            .put("cases",rows).put("phases",phases).put("failures",failures)
        fun save(){file.writeText(result.toString(2))}
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        fun phase(name:String,action:()->Unit) {
            val at=SystemClock.elapsedRealtime();action()
            phases.put(JSONObject().put("phase",name).put("durationMs",SystemClock.elapsedRealtime()-at)
                .put("pinyinReady",PinyinEngine.ready).put("nativeReady",FcitxEngine.ready));save()
        }
        fun query(stage:String) {
            for(raw in inputs) {
                val keys=raw.map(Char::toString);val start=SystemClock.elapsedRealtime();var primaryMs:Long?=null
                var primary=emptyList<Cand>()
                val words=PinyinEngine.candidatesLive(keys,true,{SystemClock.elapsedRealtime()-start<20000}) {
                    if(primaryMs==null){primaryMs=SystemClock.elapsedRealtime()-start;primary=it.toList()}
                }
                check(keys.joinToString("")==raw && words.all {it.n in 1..raw.length})
                fun candidates(source:List<Cand>)=JSONArray().apply {source.take(12).forEach {c->
                    put(JSONObject().put("word",c.w).put("reading",c.py ?: "").put("consumed",c.n)
                        .put("source",c.nativeChoice?.schema ?: "lexicon").put("correction",c.correction))
                }}
                rows.put(JSONObject().put("stage",stage).put("input",raw).put("pinyinReady",PinyinEngine.ready)
                    .put("nativeReady",FcitxEngine.ready).put("primaryCallbackMs",primaryMs ?: JSONObject.NULL)
                    .put("totalMs",SystemClock.elapsedRealtime()-start).put("firstBatch",candidates(primary))
                    .put("candidates",candidates(words)))
                report("$stage $raw => ${words.firstOrNull()?.w} [${words.firstOrNull()?.nativeChoice?.schema ?: "lexicon"}]");save()
            }
        }
        try {
            check(!PinyinEngine.ready && !FcitxEngine.ready) {"Requires a fresh instrumentation process without a live IME"}
            prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.CORRECTION_ENABLED,false).putBoolean(V3Prefs.FUZZY_ENABLED,false).commit()
            phase("lexicon-load"){
                val worker=Thread {Lexicon.load(ctx)}
                val samples=linkedMapOf<String,Int>()
                worker.start()
                while(worker.isAlive) {
                    val frame=worker.stackTrace.firstOrNull {it.className.startsWith("com.kongye.keyboard.")}
                    val label=frame?.let {it.className.substringAfterLast('.')+"."+it.methodName} ?: "other"
                    samples[label]=(samples[label] ?: 0)+1
                    worker.join(5)
                }
                check(Lexicon.ready)
                result.put("lexiconLoadStackSamples",JSONObject(samples as Map<*,*>))
            }
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet();SpellingAssist.correctionFlags=0
            query("lexicon-only")
            phase("fcitx-initialize"){FcitxEngine.initialize(ctx);check(FcitxEngine.ready){FcitxEngine.failure.orEmpty()}}
            query("fcitx-ready-rime-not-ready")
            phase("rime-and-readings-initialize"){PinyinEngine.initialize(ctx);check(PinyinEngine.ready){PinyinEngine.failure.orEmpty()}}
            query("both-ready")
            check(rows.length()==9)
        } catch(t:Throwable) {failures.put(t.javaClass.simpleName+": "+t.message)}
        finally {
            val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}}
            e.commit();SpellingAssist.correctionFlags=oldFlags;Lexicon.fuzzyRules=oldFuzzy;Lexicon.learningEnabled=oldLearning
            if(FcitxEngine.ready)PinyinEngine.endInput()
            result.put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",userHash()==personal).put("complete",true)
            if(prefs.all!=saved || userHash()!=personal)failures.put("Settings or personal data changed")
            result.put("passed",failures.length()==0 && rows.length()==9);save()
        }
        check(result.getBoolean("passed")){failures.toString()}
        report("ENGINE STARTUP PHASES PASSED: 3 controlled phases / 9 development queries; ranking observations only, data restored")
    }
}
