package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import org.fcitx.fcitx5.android.core.Fcitx
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ExecutorService

/** Inspect exposed VA-042 and separate development controls; never promote a target word. */
object AbbreviationCoverageProbe {
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun personal():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val before=personal();val oldFlags=SpellingAssist.correctionFlags;val oldFuzzy=Lexicon.fuzzyRules;val oldLearning=Lexicon.learningEnabled
        val rows=JSONArray();var error=""
        val probes=listOf("zd" to "账单","zhd" to "账单","zhangd" to "账单","zhangdan" to "账单",
            "xk" to "选课","xuanke" to "选课","sd" to "书店","shudian" to "书店","db" to "电表","dianbiao" to "电表")
        val file=File(ctx.getExternalFilesDir(null),"abbreviation-coverage/results.json").apply {parentFile?.mkdirs()}
        val out=JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
            .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT)
            .put("purpose","VA-042 is exposed diagnostic input; other words are independent controls. Ranking observations only.").put("cases",rows)
        try {
            prefs.edit().putBoolean(Prefs.LEARN,false).commit();Lexicon.load(ctx);Lexicon.learningEnabled=false
            Lexicon.fuzzyRules=emptySet();SpellingAssist.correctionFlags=0;PinyinEngine.initialize(ctx)
            check(FcitxEngine.ready && PinyinEngine.ready)
            val owner=FcitxEngine::class.java.getDeclaredField("owner").apply {isAccessible=true}.get(FcitxEngine) as ExecutorService
            for((raw,target) in probes) {
                FcitxEngine.clear()
                val keys=raw.map(Char::toString)
                val live=PinyinEngine.candidatesLive(keys,true,{true},{})
                val expanded=PinyinEngine.expandedCandidates(keys){true}
                val native=owner.submit<JSONObject> {
                    val preedit=Fcitx.preedit;val tokens=preedit.split(' ','\'').filter {it.isNotEmpty()}
                    val all=Fcitx.getFcitxCandidates(0,4096).orEmpty()
                    val rank=all.indexOfFirst {it.text==target}
                    JSONObject().put("preedit",preedit).put("nativeCountUpTo4096",all.size).put("nativeRank",if(rank<0)JSONObject.NULL else rank+1)
                        .put("nativeHead",JSONArray(all.take(20).map {it.text}))
                        .put("resolvedTargetReading",HanReadings.resolve(target,raw,tokens))
                        .put("targetReadingMatchesInput",SpellingAssist.matchesTypedReading(raw,HanReadings.resolve(target,raw,tokens)))
                }.get()
                fun rank(words:List<Cand>)=words.indexOfFirst {it.w==target}.let {if(it<0)JSONObject.NULL else it+1}
                rows.put(native.put("input",raw).put("target",target).put("lexiconReading",Lexicon.pinyinOf(target))
                    .put("liveCount",live.size).put("liveRank",rank(live)).put("expandedCount",expanded.size).put("expandedRank",rank(expanded))
                    .put("expandedTarget",JSONArray(expanded.filter {it.w==target}.map {JSONObject().put("consumed",it.n).put("reading",it.py).put("correction",it.correction)})))
                i.sendStatus(0,Bundle().apply {putString("stream",rows.getJSONObject(rows.length()-1).toString()+"\n")})
            }
        } catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()
            SpellingAssist.correctionFlags=oldFlags;Lexicon.fuzzyRules=oldFuzzy;Lexicon.learningEnabled=oldLearning
            if(FcitxEngine.ready)PinyinEngine.endInput()
            out.put("complete",true).put("error",error).put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",personal()==before)
            file.writeText(out.toString(2))
        }
        check(error.isEmpty() && rows.length()==probes.size && prefs.all==saved && personal()==before){error}
        i.sendStatus(0,Bundle().apply {putString("stream","ABBREVIATION COVERAGE PROBE COMPLETED: native vs frontend observations, no ranking changes\n")})
    }
}
