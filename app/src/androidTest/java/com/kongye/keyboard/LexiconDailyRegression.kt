package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Independent development probes, not part of the frozen evaluation corpus. */
object LexiconDailyRegression {
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext
        Lexicon.load(ctx);PinyinEngine.initialize(ctx)
        check(PinyinEngine.ready && FcitxEngine.ready)
        val prefs=Prefs.of(ctx).all.toMap()
        val personal=File(ctx.filesDir,"user_lexicon.txt")
        fun digest()=if(!personal.exists())"absent" else MessageDigest.getInstance("SHA-256")
            .digest(personal.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}
        val before=digest();val oldLearning=Lexicon.learningEnabled
        val oldRules=Lexicon.fuzzyRules;val oldFlags=SpellingAssist.correctionFlags
        val rows=JSONArray();val failures=mutableListOf<String>()
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        fun words(c:List<Cand>)=JSONArray().apply {c.take(80).forEach {
            put(JSONObject().put("word",it.w).put("n",it.n).put("reading",it.py.orEmpty())
                .put("nativeRaw",it.nativeChoice?.raw.orEmpty()))
        }}
        try {
            Lexicon.learningEnabled=false;SpellingAssist.correctionFlags=0;Lexicon.fuzzyRules=emptySet()
            for((raw,target) in listOf("chongqing" to "重庆","zhongliang" to "重量",
                "chongxin" to "重新","zhongxin" to "中心","yinyue" to "音乐",
                "kuaile" to "快乐","xingzou" to "行走","yinhang" to "银行",
                "changan" to "长安","zhangda" to "长大","shijie" to "世界",
                "shijian" to "时间","gongsi" to "公司","shishi" to "实施")) {
                var first=-1L;val start=SystemClock.elapsedRealtime()
                val out=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<15000}) {
                    if(first<0)first=SystemClock.elapsedRealtime()-start
                }
                val total=SystemClock.elapsedRealtime()-start
                val expanded=if(out.none {it.w==target && it.n==raw.length})
                    PinyinEngine.expandedCandidates(raw.map(Char::toString)){true} else emptyList()
                val match=(out+expanded).firstOrNull {it.w==target && it.n==raw.length &&
                    it.py.orEmpty().replace(" ","").replace("'","")==raw}
                if(match==null)failures.add("$raw missing $target with complete canonical reading")
                rows.put(JSONObject().put("category","frequency/polyphone").put("input",raw).put("target",target)
                    .put("passed",match!=null).put("rank",out.indexOfFirst {it.w==target})
                    .put("firstBatchMs",first).put("totalMs",total).put("candidates",words(out)).put("expanded",words(expanded)))
                report("$raw -> ${out.take(3).map {it.w to it.py}}, complete reading=${match!=null}")
            }
            // Independent word families isolate the v/u branch and same-word/short-consumption collision.
            for((raw,target) in listOf("shv" to "书","tv" to "图","fv" to "福","nv" to "努")) {
                for(enabled in listOf(false,true,false))for(abbr in listOf(true,false)) {
                    Lexicon.fuzzyRules=if(enabled)setOf(Prefs.FUZZY_V_U)else emptySet()
                    val out=PinyinEngine.candidates(raw.map(Char::toString),abbr)
                    val full=out.firstOrNull {it.w==target && it.n==raw.length}
                    val partial=out.firstOrNull {it.w==target}
                    val normalized=PinyinEngine.candidates(raw.replace('v','u').map(Char::toString),abbr)
                    val ok=(full!=null)==enabled
                    if(!ok)failures.add("v/u enabled=$enabled abbr=$abbr $raw -> $target: n=${partial?.n}, expected=${raw.length}")
                    val consumed=if(enabled && full?.nativeChoice?.schema?.startsWith("fcitx/")==true)
                        FcitxEngine.consume(full,false) else null
                    if(consumed!=null && consumed!=raw.length)failures.add("Native consumption $raw -> $target: $consumed")
                    rows.put(JSONObject().put("category","v/u development probe").put("input",raw).put("target",target)
                        .put("enabled",enabled).put("abbreviation",abbr).put("passed",ok)
                        .put("nativeConsumed",consumed ?: JSONObject.NULL)
                        .put("candidates",words(out)).put("normalizedCandidates",words(normalized)))
                    report("v/u enabled=$enabled abbr=$abbr $raw -> $target n=${partial?.n}, pass=$ok")
                }
            }
        } finally {
            Lexicon.learningEnabled=oldLearning;Lexicon.fuzzyRules=oldRules
            SpellingAssist.correctionFlags=oldFlags;FcitxEngine.clear()
        }
        val preserved=Prefs.of(ctx).all==prefs && digest()==before
        val document=JSONObject().put("runToken",token).put("complete",true)
            .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
            .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT)
            .put("personalDataPreserved",digest()==before).put("settingsPreserved",Prefs.of(ctx).all==prefs)
            .put("cases",rows).put("failures",JSONArray(failures)).put("reviews",JSONArray())
        File(ctx.getExternalFilesDir(null),"lexicon-daily").apply {mkdirs()}
            .resolve("results.json").writeText(document.toString(2))
        report("LEXICON DAILY: ${rows.length()} probes, ${failures.size} failures; preserved=$preserved")
        check(preserved){"Probe changed user data"}
        check(failures.isEmpty()){failures.joinToString("; ")}
    }
}
