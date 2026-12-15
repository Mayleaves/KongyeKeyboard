package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import org.fcitx.fcitx5.android.core.Fcitx
import org.json.JSONArray
import org.json.JSONObject

/** Trace generation, merged coverage and canonical native pages; not a target-rank benchmark. */
object RepairCoverageProbe {
    @JvmOverloads fun run(i:Instrumentation,token:String,reportedOnly:Boolean=false,sentenceOnly:Boolean=false,authorized:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(name:String):String {val f=File(ctx.filesDir,name);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val oldFlags=SpellingAssist.correctionFlags;val oldFuzzy=Lexicon.fuzzyRules;val oldLearning=Lexicon.learningEnabled
        val rows=JSONArray();var error=""
        val mode=if(sentenceOnly)"sentence-coverage-probe"else if(reportedOnly)"reported-coverage-probe"else "repair-coverage-probe"
        val expected=if(sentenceOnly)10 else if(reportedOnly)16 else 34
        val probes=if(sentenceOnly)listOf(listOf("tingbuchuali","听不出来","tingbuchulai"),listOf("zhaobuchuali","找不出来","zhaobuchulai"),listOf("shuobuchuali","说不出来","shuobuchulai"),listOf("xiangbuchuali","想不出来","xiangbuchulai"),listOf("dabuchuali","打不出来","dabuchulai"))else if(reportedOnly)listOf(listOf("nhao","你好","nihao"),listOf("dabuchuali","打不出来","dabuchulai"))else listOf(listOf("shoyui","手艺","shouyi"),listOf("kaoshi","开水","kaishui"),listOf("kanjie","连接","lianjie"),
            listOf("tuoix","拖鞋","tuoxie"),listOf("bianij","边际","bianji"),
            listOf("weihsi","卫视","weishi"),listOf("snhengyi","生意","shengyi"),listOf("jignshen","精神","jingshen"),
            listOf("shoufa","手法","shoufa"),
            listOf("byui","布衣","buyi"),listOf("jianiy","简易","jianyi"),listOf("yihsi","仪式","yishi"),listOf("jiehsi","结实","jieshi"),
            listOf("shlili","示例","shili"),listOf("qianiy","歉意","qianyi"),listOf("qunali","权利","quanli"),listOf("dihzi","抵制","dizhi"))
        fun words(list:List<Cand>)=JSONArray().apply{list.take(70).forEach{c->put(JSONObject().put("word",c.w).put("n",c.n).put("py",c.py).put("correction",c.correction).put("secondary",c.secondaryRepair).put("schema",c.nativeChoice?.schema).put("raw",c.nativeChoice?.raw).put("source",c.nativeChoice?.source).put("knownWord",Lexicon.knownWord(c.w)))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val owner=FcitxEngine::class.java.getDeclaredField("owner").apply{isAccessible=true}.get(FcitxEngine)as ExecutorService
            for(abbr in if(reportedOnly)listOf(true,false)else listOf(true))for(mask in if(reportedOnly)listOf(0,3,8,15)else listOf(3,15))for(p in probes) {
                val raw=p[0];val target=p[1];val canonical=p[2];SpellingAssist.correctionFlags=mask;PinyinEngine.endInput()
                val variants=SpellingAssist.repairs(raw);val swaps=SpellingAssist.transpositions(raw);val start=SystemClock.elapsedRealtime()
                val live=PinyinEngine.candidatesLive(raw.map(Char::toString),abbr,{SystemClock.elapsedRealtime()-start<30000}){}
                val guarded=FcitxEngine.lastGuardedSwapSpellings.toList();val work=FcitxEngine.lastRepairWork
                val expanded=PinyinEngine.expandedCandidates(raw.map(Char::toString)){SystemClock.elapsedRealtime()-start<30000}
                PinyinEngine.endInput();val direct=FcitxEngine.primaryCandidates(canonical.map(Char::toString)){true}
                val native=owner.submit<Pair<String,List<String>>> {Fcitx.preedit to Fcitx.getFcitxCandidates(0,48).orEmpty().map{it.text}}.get()
                fun rank(cs:List<Cand>,n:Int)=cs.indexOfFirst{it.w==target&&it.n==n}.let{if(it<0)0 else it+1}
                rows.put(JSONObject().put("input",raw).put("target",target).put("canonical",canonical).put("mask",mask).put("abbr",abbr).put("expandedPath","native-abbreviation").put("variants",JSONArray(variants)).put("transpositions",JSONArray(swaps))
                    .put("liveRank",rank(live,raw.length)).put("expandedRank",rank(expanded,raw.length)).put("canonicalRank",rank(direct,canonical.length))
                    .put("guarded",JSONArray(guarded)).put("work",work.toString()).put("live",words(live)).put("expanded",words(expanded)).put("canonicalPage",words(direct)).put("nativePreedit",native.first).put("nativeWords",JSONArray(native.second))
                    .put("nativeTargetRank",native.second.indexOf(target)+1).put("retainedFrequency",Lexicon.spellingWordFrequency(canonical,target)).put("knownTarget",Lexicon.knownWord(target)))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.correctionFlags=oldFlags;Lexicon.fuzzyRules=oldFuzzy;Lexicon.learningEnabled=oldLearning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"$mode/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("purpose","Diagnostic only; missing target ranks are findings, not acceptance passes")
                .put("passed",error.isEmpty()&&rows.length()==expected).put("error",error).put("cases",rows).put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==expected&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply{putString("stream","REPAIR COVERAGE DIAGNOSTIC COMPLETED; inspect ranks and native pages\n")})
    }
}
