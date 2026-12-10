package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Reported single-syllable coverage diagnostic. No private editor or frozen corpus. */
object FanCandidateProbe {
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        fun hash(name:String):String {val f=File(ctx.filesDir,name);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json");val rows=JSONArray();var error=""
        fun words(cs:List<Cand>)=JSONArray().apply {cs.forEach {c->put(JSONObject().put("word",c.w).put("n",c.n).put("py",c.py).put("correction",c.correction).put("fuzzy",c.fuzzy).put("source",c.nativeChoice?.schema).put("raw",c.nativeChoice?.raw).put("input",c.nativeChoice?.source))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false
            for(abbr in listOf(false,true))for(mask in listOf(0,3,7,15))for(rules in listOf(emptySet(),setOf("f-h"),setOf("an-ang"),setOf("f-h","an-ang"),setOf("z-zh","c-ch","s-sh","n-l","f-h","v-u","en-eng","in-ing")))for(raw in listOf("fan","fang","han")) {
                SpellingAssist.correctionFlags=mask;Lexicon.fuzzyRules=rules;PinyinEngine.endInput()
                val keys=raw.map(Char::toString);val start=SystemClock.elapsedRealtime();var primary=emptyList<Cand>()
                val live=PinyinEngine.candidatesLive(keys,abbr,{SystemClock.elapsedRealtime()-start<30000}){primary=it}
                val expanded=PinyinEngine.expandedCandidates(keys){SystemClock.elapsedRealtime()-start<30000}
                val selection=CandidatePinyinSelection().apply {updateInput(keys)}
                val chosen=selection.choose(raw,expanded.map {it.py});val filtered=expanded.filter {selection.matches(it.py)}
                fun rank(cs:List<Cand>)=cs.indexOfFirst {it.w=="饭"}.let {if(it<0)0 else it+1}
                rows.put(JSONObject().put("input",raw).put("abbreviation",abbr).put("mask",mask).put("rules",JSONArray(rules.toList())).put("primary",words(primary)).put("live",words(live)).put("expanded",words(expanded))
                    .put("selectedReading",chosen).put("filtered",words(filtered)).put("liveRiceRank",rank(live)).put("expandedRiceRank",rank(expanded)).put("filteredRiceRank",rank(filtered)))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching {PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"fan-candidates/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true).put("passed",error.isEmpty()&&rows.length()==120)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("error",error).put("cases",rows).put("settingsPreserved",Prefs.of(ctx).all==saved)
                .put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==120&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply {putString("stream","FAN DIAGNOSTIC COMPLETED; coverage and ranks require inspection\n")})
    }
}
