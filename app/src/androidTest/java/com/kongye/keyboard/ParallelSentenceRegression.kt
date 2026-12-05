package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/** Same-process A/B, full-candidate equivalence, cancellation and model reload. */
object ParallelSentenceRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val personal=hash();val oldFlags=SpellingAssist.correctionFlags;val oldLearning=Lexicon.learningEnabled;val oldFuzzy=Lexicon.fuzzyRules
        val oldParallel=PinyinEngine.parallelSentenceQueries;val rows=JSONArray();val reviews=JSONArray();var failure="";var mismatch=JSONObject()
        val pool=Executors.newSingleThreadExecutor()
        data class Measured(val words:List<Cand>,val primary:Long,val total:Long)
        fun fingerprint(words:List<Cand>)=words.map {c->listOf(c.w,c.n,c.py,c.score,c.abbr,c.correction,c.fuzzy,
            c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source,c.e?.syl?.toList())}
        fun byWord(words:List<Cand>):Map<String,List<Any?>> {
            val values=fingerprint(words)
            return words.indices.associate {words[it].w to values[it]}
        }
        fun measure(raw:String,parallel:Boolean):Measured {
            PinyinEngine.endInput();PinyinEngine.parallelSentenceQueries=parallel
            val at=SystemClock.elapsedRealtime();var first=0L
            val words=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-at<30000}){first=SystemClock.elapsedRealtime()-at}
            check(words.isNotEmpty()&&words.all {it.n in 1..raw.length})
            return Measured(words,first,SystemClock.elapsedRealtime()-at)
        }
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
            check(FcitxEngine.ready&&PinyinEngine.ready)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val inputs=listOf("chufanglidexiangliaoyongwanle","jintiandehuiyiyijingjieshule","zhemda","bjdenianqingren",
                "nihao","xi'an","woxiangxiandazheduanhuaranhouzaijixuxiegechangjuzi")
            for(round in 0..2)for(flags in listOf(0,15))for(raw in inputs) {
                SpellingAssist.correctionFlags=flags
                val order=if(round%2==0)listOf(false,true)else listOf(true,false)
                val values=order.associateWith {measure(raw,it)}
                val serial=values.getValue(false);val parallel=values.getValue(true)
                val varied=fingerprint(serial.words)!=fingerprint(parallel.words)
                if(varied) {
                    // A native partial-prefix tie can also swap in serial runs.
                    // Take a fixed control population, not retries until pass.
                    val controls=listOf(serial)+List(6) {measure(raw,false)}
                    val letters=raw.count {it!='\''}
                    val content=byWord(serial.words)
                    val top=fingerprint(serial.words.take(3))
                    val full=fingerprint(serial.words.filter {it.n==letters})
                    val stable=controls.all {byWord(it.words)==content&&fingerprint(it.words.take(3))==top&&fingerprint(it.words.filter {c->c.n==letters})==full}
                    val matchesControl=controls.any {fingerprint(it.words)==fingerprint(parallel.words)}
                    val equivalent=byWord(parallel.words)==content&&fingerprint(parallel.words.take(3))==top&&fingerprint(parallel.words.filter {it.n==letters})==full
                    mismatch=JSONObject().put("input",raw).put("flags",flags).put("actualFlags",SpellingAssist.correctionFlags)
                        .put("serial",JSONArray(fingerprint(serial.words))).put("parallel",JSONArray(fingerprint(parallel.words)))
                        .put("baselineOrders",JSONArray().apply {controls.forEach {put(JSONArray(it.words.map {c->c.w}))}})
                    check(stable&&matchesControl&&equivalent){"Candidate mismatch outside serial controls: $raw / $flags / $round"}
                    reviews.put(JSONObject().put("input",raw).put("flags",flags).put("round",round)
                        .put("kind","partial-prefix-order-varies-in-serial-baseline").put("baselineOrders",mismatch.getJSONArray("baselineOrders"))
                        .put("parallelOrder",JSONArray(parallel.words.map {it.w})))
                    mismatch=JSONObject()
                }
                rows.put(JSONObject().put("input",raw).put("round",round).put("flags",flags)
                    .put("serialMs",serial.total).put("parallelMs",parallel.total)
                    .put("serialPrimaryMs",serial.primary).put("parallelPrimaryMs",parallel.primary)
                    .put("candidateCount",parallel.words.size).put("baselineOrderVariance",varied).put("passed",true))
            }
            PinyinEngine.parallelSentenceQueries=true;SpellingAssist.correctionFlags=0
            PinyinEngine.endInput()
            val active=AtomicBoolean(true)
            val cancelled=pool.submit<Boolean> {
                try {PinyinEngine.candidatesLive("chufanglidexiangliaoyongwanle".map(Char::toString),true,active::get){};false}
                catch(_:CancellationException){true}
            }
            SystemClock.sleep(5);active.set(false)
            check(cancelled.get(10,TimeUnit.SECONDS))
            val replacement=measure("mingtianjian",true)
            check(fingerprint(replacement.words)==fingerprint(measure("mingtianjian",false).words))
            rows.put(JSONObject().put("kind","cancel-and-replace").put("passed",true))
            PinyinEngine.parallelSentenceQueries=true;PinyinEngine.endInput()
            val primary=CountDownLatch(1)
            val duringReload=pool.submit<List<Cand>> {PinyinEngine.candidatesLive("jintiandehuiyiyijingjieshule".map(Char::toString),true,{true}){primary.countDown()}}
            check(primary.await(10,TimeUnit.SECONDS))
            PinyinEngine.reloadModel(ctx)
            val reloaded=duringReload.get(15,TimeUnit.SECONDS)
            check(fingerprint(reloaded)==fingerprint(measure("jintiandehuiyiyijingjieshule",false).words))
            rows.put(JSONObject().put("kind","reload-during-query").put("passed",true))
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message}
        finally {
            pool.shutdownNow()
            PinyinEngine.parallelSentenceQueries=oldParallel;SpellingAssist.correctionFlags=oldFlags
            Lexicon.learningEnabled=oldLearning;Lexicon.fuzzyRules=oldFuzzy
            runCatching {PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"parallel-sentence/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("passed",failure.isEmpty()&&rows.length()==44).put("error",failure).put("cases",rows).put("mismatch",mismatch).put("reviews",reviews)
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(failure.isEmpty()&&rows.length()==44&&Prefs.of(ctx).all==saved&&hash()==personal){failure}
        i.sendStatus(0,Bundle().apply {putString("stream","PARALLEL SENTENCE PASSED: 42 same-process candidate comparisons, cancellation and model reload; data restored\n")})
    }
}
