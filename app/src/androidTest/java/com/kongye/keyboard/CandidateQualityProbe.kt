package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Exposed screenshot diagnosis; records candidates rather than relabeling frozen tests. */
object CandidateQualityProbe {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();var error=""
        val probes=listOf("yiubuyiudnakane","youbuyoudiankane","jinttianqizmy","hahhazhneshikexiao","dabuchuali","zhaobuchuali","wojintianyaoqushangban","jttqzmy","nhao","nihaoma")
        fun words(raw:String,cs:List<Cand>)=JSONArray().apply{cs.take(80).forEach{c->
            put(JSONObject().put("word",c.w).put("n",c.n).put("reading",c.py).put("correction",c.correction).put("fuzzy",c.fuzzy)
                .put("known",Lexicon.knownWord(c.w)).put("entry",c.e!=null).put("schema",c.nativeChoice?.schema).put("nativeRaw",c.nativeChoice?.raw).put("source",c.nativeChoice?.source)
                .put("cost",SpellingAssist.wordCost(raw.take(c.n),c.py.orEmpty())).put("distance",SpellingAssist.repairDistance(raw.take(c.n),c.py.orEmpty().replace(" ","")))
                .put("segments",JSONArray(Lexicon.segment(c.w))).put("inferredLetters",c.py.orEmpty().replace(" ","").length-c.n))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(mask in listOf(3,15))for(raw in probes) {
                SpellingAssist.correctionFlags=mask;PinyinEngine.endInput();val start=SystemClock.elapsedRealtime()
                val live=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){}
                val expanded=PinyinEngine.expandedCandidates(raw.map(Char::toString)){SystemClock.elapsedRealtime()-start<30000}
                rows.put(JSONObject().put("input",raw).put("mask",mask).put("display",Lexicon.streamingDisplay(raw.map(Char::toString))).put("ordinary",words(raw,live)).put("expanded",words(raw,expanded)))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"candidate-quality-probe/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("error",error).put("passed",error.isEmpty()&&rows.length()==20)
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==20&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply{putString("stream","CANDIDATE QUALITY DIAGNOSIS COMPLETED; inspect candidates\n")})
    }
}
