package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** A/B query reuse only: fixed candidate priority, measured native edits, no learning. */
object RepairReuseRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val personal=hash();val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val ordering=FcitxEngine.reuseRepairQueries;val rows=JSONArray();val reviews=JSONArray();var failure="";var diagnostic=JSONObject()
        data class Measured(val words:List<Cand>,val first:Long,val total:Long,val work:FcitxEngine.RepairWork,val reused:Int)
        fun fingerprint(words:List<Cand>)=words.map {listOf(it.w,it.n,it.py,it.score,it.abbr,it.correction,it.fuzzy,it.nativeChoice?.schema,it.nativeChoice?.raw,it.nativeChoice?.source)}
        fun query(raw:String,enabled:Boolean):Measured {
            FcitxEngine.clear();FcitxEngine.reuseRepairQueries=enabled
            val start=SystemClock.elapsedRealtime();var first=0L
            val words=FcitxEngine.candidatesLive(raw.map(Char::toString),{SystemClock.elapsedRealtime()-start<20000}){first=SystemClock.elapsedRealtime()-start}
            return Measured(words,first,SystemClock.elapsedRealtime()-start,FcitxEngine.lastRepairWork,FcitxEngine.lastReusedRepairQueries)
        }
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
            check(FcitxEngine.ready)
            PinyinEngine.initialize(ctx);check(PinyinEngine.ready)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val inputs=listOf("bainji","shijain","pengoyu","jintain","xoixi","vofag","nihao","shuru")
            for(round in 0..1)for(mask in listOf(3,15))for(raw in inputs) {
                SpellingAssist.correctionFlags=mask
                val values=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith {query(raw,it)}
                val baseline=values.getValue(false);val optimized=values.getValue(true)
                check(optimized.work.variants==baseline.work.variants&&optimized.work.sentEvents<=baseline.work.sentEvents)
                check(optimized.work.sentEvents<=optimized.work.plannedEvents&&baseline.work.sentEvents<=baseline.work.plannedEvents){"Native calls exceeded unbatched edit bound"}
                val reused=optimized.reused
                val exact=fingerprint(baseline.words)==fingerprint(optimized.words)
                if(!exact) {
                    val controls=listOf(baseline)+List(4){query(raw,false)}
                    fun content(m:Measured)=fingerprint(m.words).associateBy {it[0]}
                    fun protected(m:Measured)=fingerprint(m.words.filter {it.n==raw.length||it.w.codePointCount(0,it.w.length)>1||it.correction||it.nativeChoice==null})
                    val top=fingerprint(baseline.words.take(12));val required=protected(baseline)
                    val stable=controls.all {fingerprint(it.words.take(12))==top&&protected(it)==required}
                    val baselineTailVaries=controls.any {content(it)!=content(baseline)}
                    val different=(baseline.words+optimized.words).filter {c->content(baseline)[c.w]!=content(optimized)[c.w]}
                    val onlyNativePartialChars=different.all {c->c.w.codePointCount(0,c.w.length)==1&&c.n<raw.length&&!c.correction&&
                        c.nativeChoice?.raw==raw&&c.nativeChoice?.source==raw&&SpellingAssist.matchesTypedReading(raw.take(c.n),c.py.orEmpty())}
                    diagnostic=JSONObject().put("input",raw).put("mask",mask).put("round",round)
                        .put("baseline",JSONArray(fingerprint(baseline.words))).put("optimized",JSONArray(fingerprint(optimized.words)))
                        .put("controls",JSONArray().apply {controls.forEach {put(JSONArray(fingerprint(it.words)))}})
                    val exactControl=controls.any {fingerprint(it.words)==fingerprint(optimized.words)}
                    fun full(m:Measured)=fingerprint(m.words.filter {it.n==raw.length})
                    // An exact repeated baseline is already evidence of native variance,
                    // including prefix repairs displaced by the native page-size cap.
                    // Never relax the first 12 or full-consumption candidates.
                    val fullStable=(controls+optimized).all {full(it)==full(baseline)}
                    check(fullStable&&(controls+optimized).all {fingerprint(it.words.take(12))==top}&&
                        (exactControl||stable&&protected(optimized)==required&&baselineTailVaries&&onlyNativePartialChars)) {"Candidate change outside repeated baseline: $raw mask=$mask"}
                    reviews.put(JSONObject().put("input",raw).put("mask",mask).put("round",round)
                        .put("kind",if(exactControl)"native partial order baseline variance"else"native rare single-character tail content varies in baseline")
                        .put("baselineOrders",JSONArray().apply {controls.forEach {put(JSONArray(it.words.map {c->c.w}))}})
                        .put("optimizedOrder",JSONArray(optimized.words.map {it.w})))
                    diagnostic=JSONObject()
                }
                rows.put(JSONObject().put("input",raw).put("mask",mask).put("round",round).put("passed",true)
                    .put("baselineMs",baseline.total).put("optimizedMs",optimized.total).put("baselineFirstMs",baseline.first).put("optimizedFirstMs",optimized.first)
                    .put("nativeBatchEnabled",FcitxEngine.nativeBatchEnabled).put("reusedQueries",reused).put("variants",optimized.work.variants).put("baselineNativeEdits",baseline.work.sentEvents).put("optimizedNativeEdits",optimized.work.sentEvents).put("exactOrder",exact))
            }
            check((0 until rows.length()).any{rows.getJSONObject(it).optInt("reusedQueries")>0}){"No duplicate query exercised"}
            SpellingAssist.correctionFlags=15;FcitxEngine.reuseRepairQueries=true
            val expected=fingerprint(query("nihao",false).words)
            FcitxEngine.reuseRepairQueries=true;FcitxEngine.clear();var cancelled=false
            try {FcitxEngine.candidatesLive("nihao".map(Char::toString),{true}){throw CancellationException()}}
            catch(_:CancellationException){cancelled=true}
            check(cancelled&&fingerprint(query("nihao",true).words)==expected)
            rows.put(JSONObject().put("kind","cancel-and-recover").put("passed",true))
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message}
        finally {
            FcitxEngine.reuseRepairQueries=ordering;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning
            runCatching {FcitxEngine.clear()}
            File(ctx.getExternalFilesDir(null),"repair-reuse/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT)
                .put("passed",failure.isEmpty()&&rows.length()==33).put("error",failure).put("cases",rows).put("reviews",reviews).put("diagnostic",diagnostic)
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(failure.isEmpty()&&rows.length()==33&&Prefs.of(ctx).all==saved&&hash()==personal){failure}
        i.sendStatus(0,Bundle().apply {putString("stream","REPAIR REUSE PASSED: 32 A/B candidate comparisons and cancellation recovery, native edit counts measured\n")})
    }
}
