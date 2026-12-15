package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Layer attribution for exposed colloquial full sentences; not a coverage acceptance test. */
object ColloquialProbe {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();var error=""
        val probes=listOf("youbuyoudiankane","yiubuyiudnakane","youbuyou","youbuyoudianman","youbuyoudianre","shibushiyoudianka","nengbunengkuaiyidian","wojintianyaoqushangban")
        fun words(cs:List<Cand>)=JSONArray().apply{cs.take(24).forEach{c->put(JSONObject().put("word",c.w).put("n",c.n).put("reading",c.py).put("known",Lexicon.knownWord(c.w)).put("schema",c.nativeChoice?.schema).put("score",c.score).put("correction",c.correction))}}
        fun native(cs:List<RimeBridge.Candidate>)=JSONArray().apply{cs.take(24).forEach{c->put(JSONObject().put("word",c.text).put("end",c.end).put("reading",c.pinyin).put("preedit",c.preedit).put("quality",c.quality).put("type",c.type))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val core=PinyinEngine::class.java.getDeclaredField("core").apply{isAccessible=true}.get(PinyinEngine)as RimeBridge
            for(mask in listOf(3,15))for(raw in probes) {
                SpellingAssist.correctionFlags=mask;PinyinEngine.endInput();val start=SystemClock.elapsedRealtime()
                val live=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){}
                val rime=synchronized(PinyinEngine){core.query("kongye_26",raw)}
                val full=synchronized(PinyinEngine){core.query("kongye_26_full",raw)}
                rows.put(JSONObject().put("input",raw).put("mask",mask).put("display",Lexicon.streamingDisplay(raw.map(Char::toString))).put("live",words(live)).put("rime",native(rime.candidates)).put("rimeFull",native(full.candidates)))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"colloquial-probe/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("error",error).put("passed",error.isEmpty()&&rows.length()==16)
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==16&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply{putString("stream","COLLOQUIAL LAYER DIAGNOSIS COMPLETED; inspect quality and coverage\n")})
    }
}
