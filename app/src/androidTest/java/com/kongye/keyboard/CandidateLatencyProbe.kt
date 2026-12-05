package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Sampling profile of actual candidate queries; no ranking or latency oracle. */
object CandidateLatencyProbe {
    fun run(i:Instrumentation,token:String,authorized:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val old=SpellingAssist.correctionFlags
        val oldLearning=Lexicon.learningEnabled;val oldFuzzy=Lexicon.fuzzyRules
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val personal=hash();val prefs=Prefs.of(ctx).all.toMap();val rows=JSONArray();var failure=""
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
            check(FcitxEngine.ready && PinyinEngine.ready)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(flags in listOf(0,15))for(raw in listOf("nihao","chufanglidexiangliaoyongwanle","jintiandehuiyiyijingjieshule","woxiangxiandazheduanhuaranhouzaijixuxiegechangjuzi","zhemda")) {
                SpellingAssist.correctionFlags=flags
                val samples=linkedMapOf<String,Int>();val stacks=linkedMapOf<String,Int>();var words=emptyList<Cand>();var primary=0L;var error:Throwable?=null
                val at=SystemClock.elapsedRealtime()
                val worker=Thread({try {
                    words=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-at<30000}){primary=SystemClock.elapsedRealtime()-at}
                }catch(t:Throwable){error=t}},"Candidate latency sample")
                worker.start()
                while(worker.isAlive) {
                    val trace=worker.stackTrace
                    val threads=Thread.getAllStackTraces()
                    val sampled=if(trace.any {it.className==FcitxEngine::class.java.name})
                        threads.entries.firstOrNull {it.key.name=="Kongye Fcitx native"}?.value ?: trace else trace
                    val frame=sampled.firstOrNull {it.className.startsWith("com.kongye.keyboard.")}
                    val label=frame?.let {it.className.substringAfterLast('.')+"."+it.methodName} ?: "other"
                    samples[label]=(samples[label] ?: 0)+1;worker.join(2)
                    for((thread,frames) in threads)if(thread===worker||thread.name in listOf("Kongye Fcitx native","Kongye sentence preparation")) {
                        val stack=thread.name+" | "+frames.take(8).joinToString(" <- "){it.className+"."+it.methodName+":"+it.lineNumber}
                        stacks[stack]=(stacks[stack] ?: 0)+1
                    }
                }
                error?.let {throw it}
                check(words.isNotEmpty()&&words.all {it.n in 1..raw.length})
                rows.put(JSONObject().put("input",raw).put("flags",flags).put("primaryMs",primary)
                    .put("totalMs",SystemClock.elapsedRealtime()-at).put("stackSamples",JSONObject(samples as Map<*,*>)).put("threadStacks",JSONObject(stacks as Map<*,*>))
                    .put("head",JSONArray().apply {words.take(12).forEach {c->put(JSONObject().put("word",c.w).put("reading",c.py).put("consumed",c.n))}}))
                PinyinEngine.endInput()
            }
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.correctionFlags=old;Lexicon.learningEnabled=oldLearning;Lexicon.fuzzyRules=oldFuzzy
            File(ctx.getExternalFilesDir(null),"candidate-latency/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT)
                .put("passed",failure.isEmpty()).put("error",failure).put("cases",rows)
                .put("settingsPreserved",Prefs.of(ctx).all==prefs).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(failure.isEmpty()&&hash()==personal&&Prefs.of(ctx).all==prefs){failure}
        i.sendStatus(0,Bundle().apply {putString("stream","CANDIDATE LATENCY PROBE PASSED; measured 10 queries with sampled stacks\n")})
    }
}
