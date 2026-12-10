package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Same-snapshot invariants plus A/B/BA integration; no unknown target is required to improve. */
object SecondaryRepairRankingProbe {
    fun project(raw:String,words:List<Cand>)=FcitxEngine.prioritizeHomophones(raw,words)
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(name:String):String {val f=File(ctx.filesDir,name);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val ranking=FcitxEngine.prioritizeRepairHomophones
        val rows=JSONArray();val reviews=JSONArray();var error=""
        val exposed=listOf("tuoix" to "拖鞋","bianij" to "边际","jianjei" to "简洁","shihsi" to "实时","kianjei" to "连接","weuren" to "确认")
        val fresh=listOf("shoyui" to "手艺","zhida" to "指导","zhongi" to "中医","julii" to "举例","jignji" to "竞技","yaoipn" to "药品","menpaio" to "门票","jidna" to "鸡蛋")
        val controls=listOf("tuoxie" to "拖鞋","bianji" to "边际","zhidao" to "指导","bj" to "北京","kaoshi" to "考试","cshi" to "城市")
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(round in 0..1)for((split,pairs) in listOf("exposed-regression" to exposed,"new-validation" to fresh,"legal-control" to controls,"master-off" to exposed.take(2)))for((raw,target) in pairs) {
                SpellingAssist.correctionFlags=if(split=="master-off")0 else 15;PinyinEngine.endInput()
                fun query(on:Boolean):Pair<List<Cand>,FcitxEngine.RepairWork> {
                    FcitxEngine.prioritizeRepairHomophones=on;PinyinEngine.endInput()
                    val started=SystemClock.elapsedRealtime()
                    val list=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-started<30000}){}
                    return list to FcitxEngine.lastRepairWork
                }
                val values=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith {query(it)}
                val a=values.getValue(false).first;val actual=values.getValue(true).first
                val b=project(raw,a);val twice=project(raw,b)
                fun full(list:List<Cand>)=list.filter {it.n==raw.length}.map {listOf(it.w,it.n,it.py,it.secondaryRepair,it.correction,it.fuzzy,it.nativeChoice?.raw,it.nativeChoice?.source)}
                val integration=full(b)==full(actual)
                val sameWork=values.getValue(false).second==values.getValue(true).second
                fun rank(words:List<Cand>)=words.indexOfFirst {it.w==target&&it.n==raw.length}.let {if(it<0)0 else it+1}
                val same=a.size==b.size&&a.all {c->b.any {it===c}}&&b.distinct().size==a.distinct().size
                val primary=a.filterNot {it.secondaryRepair}==b.filterNot {it.secondaryRepair}
                val leader=a.firstOrNull()===b.firstOrNull()
                val protected=a.indices.all {index->val c=a[index];if(!c.secondaryRepair&&(Lexicon.knownWord(c.w)||c.nativeChoice==null||c.fuzzy||c.n!=raw.length||c.w.codePointCount(0,c.w.length)<=1))b[index]===c else true}
                val idempotent=b==twice
                val unchanged=split!="master-off"||a==b
                val selected=b.firstOrNull {it.w==target&&it.n==raw.length}
                val consumed=selected?.takeIf {it.nativeChoice?.schema?.startsWith("fcitx/")==true}?.let {FcitxEngine.consume(it,false)}
                val moved=b.filter {it.secondaryRepair&&b.indexOf(it)<a.indexOf(it)}
                val passed=same&&protected&&leader&&idempotent&&unchanged&&moved.size<=2&&sameWork&&integration&&(consumed==null||consumed==raw.length)
                fun words(list:List<Cand>)=JSONArray().apply {list.take(35).forEach {c->put(JSONObject().put("word",c.w).put("reading",c.py).put("n",c.n).put("secondary",c.secondaryRepair).put("knownWord",Lexicon.knownWord(c.w)).put("fuzzy",c.fuzzy).put("correction",c.correction).put("nativeSchema",c.nativeChoice?.schema).put("nativeRaw",c.nativeChoice?.raw).put("nativeSource",c.nativeChoice?.source).put("frequency",Lexicon.spellingWordFrequency(c.py.orEmpty().replace(" ",""),c.w)))}}
                rows.put(JSONObject().put("round",round).put("integrationMatches",integration).put("sameNativeWork",sameWork).put("input",raw).put("target",target).put("split",split).put("beforeRank",rank(a)).put("afterRank",rank(b)).put("sameObjects",same).put("primaryOrderPreserved",primary)
                    .put("protectedSlotsPreserved",protected).put("leaderPreserved",leader).put("idempotent",idempotent).put("moved",moved.size).put("nativeConsumed",consumed?:JSONObject.NULL).put("before",words(a)).put("after",words(b)).put("passed",passed))
                if(rank(a)>0&&rank(b)>rank(a))reviews.put(JSONObject().put("round",round).put("integrationMatches",integration).put("sameNativeWork",sameWork).put("input",raw).put("target",target).put("before",rank(a)).put("after",rank(b)))
                check(passed){"Snapshot insertion failed: $raw"}
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            FcitxEngine.prioritizeRepairHomophones=ranking;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"secondary-ranking-probe/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("policy","swap-only-unverified-complete-phrases-v2").put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("device",android.os.Build.MODEL).put("passed",error.isEmpty()&&rows.length()==44).put("error",error)
                .put("cases",rows).put("reviews",reviews).put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==44&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply {putString("stream","SECONDARY RANKING SNAPSHOT PROBE COMPLETED; inspect rank reviews\n")})
    }
}
