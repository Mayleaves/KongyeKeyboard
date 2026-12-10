package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Independent low-score families: bounded retrieval, settings isolation and native consumption. */
object LowFrequencyRepairRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(name:String):String {val f=File(ctx.filesDir,name);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled;val enabled=SpellingAssist.lowFrequencyFallback
        val rows=JSONArray();val reviews=JSONArray();val switches=JSONArray();var error=""
        // Canonical, target, mixed slips: development and supplemental families.
        val families=listOf(listOf("kaishui","开水","kaisih"),listOf("feizao","肥皂","feioz"),
            listOf("huaping","花瓶","hupign"),listOf("tuoxie","拖鞋","tuoix"),listOf("fanhe","饭盒","fahen"),
            listOf("shaozi","勺子","shoiz"),listOf("shuibei","水杯","shuieb"),
            listOf("xilian","洗脸","xilna"),listOf("shuihu","水壶","shuhi"))
        data class Measured(val words:List<Cand>,val ms:Long,val first:Long,val variants:List<String>,val work:FcitxEngine.RepairWork)
        fun query(raw:String,on:Boolean):Measured {
            SpellingAssist.lowFrequencyFallback=on;PinyinEngine.endInput()
            val start=SystemClock.elapsedRealtime();var first=-1L
            val words=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){if(first<0)first=SystemClock.elapsedRealtime()-start}
            return Measured(words,SystemClock.elapsedRealtime()-start,first,SpellingAssist.repairs(raw),FcitxEngine.lastRepairWork)
        }
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val probes=families.flatMapIndexed {index,f->listOf(listOf(f[2],f[1],f[0],if(index<5)"development"else "supplemental-validation"),listOf(f[0],f[1],f[0],"exact-control"))}+
                listOf(listOf("kaoshi","开水","kaishui","exposed-regression"),listOf("kanjie","连接","lianjie","exposed-regression"))
            for(round in 0..1)for(p in probes) {
                SpellingAssist.correctionFlags=15
                val v=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith {query(p[0],it)}
                val a=v.getValue(false);val b=v.getValue(true)
                fun rank(m:Measured)=m.words.indexOfFirst {it.w==p[1]&&it.n==p[0].length}.let {if(it<0)0 else it+1}
                val supported=a.variants.filter {Lexicon.spellingFrequency(it)>0}
                val leader=a.words.first()
                val protected=(p[3]!="exact-control"&&!(leader.n==p[0].length&&!leader.correction&&SpellingAssist.matchesCompleteReading(p[0],leader.py.orEmpty())))||leader.w==b.words.first().w
                val selected=b.words.firstOrNull {it.w==p[1]&&it.n==p[0].length}
                val consumed=selected?.takeIf {it.nativeChoice?.schema?.startsWith("fcitx/")==true}?.let {FcitxEngine.consume(it,false)}
                val required=p[0]in listOf("kaisih","feioz","hupign","shoiz","shuieb")
                val passed=b.variants.size<=12&&b.work.variants<=12&&Lexicon.lowFrequencyPool(p[0]).size<=512&&supported.all {it in b.variants}&&protected&&
                    (rank(a)==0||rank(b)>0)&&(!required||rank(b)>0&&consumed==p[0].length)&&(consumed==null||consumed==p[0].length)
                fun candidates(m:Measured)=JSONArray().apply {m.words.take(24).forEach {c->put(JSONObject().put("word",c.w).put("reading",c.py).put("n",c.n).put("correction",c.correction))}}
                rows.put(JSONObject().put("input",p[0]).put("target",p[1]).put("canonical",p[2]).put("split",p[3]).put("round",round)
                    .put("beforeRank",rank(a)).put("afterRank",rank(b)).put("beforeMs",a.ms).put("afterMs",b.ms).put("beforeFirstMs",a.first).put("afterFirstMs",b.first)
                    .put("beforeVariants",JSONArray(a.variants)).put("afterVariants",JSONArray(b.variants)).put("poolSize",Lexicon.lowFrequencyPool(p[0]).size)
                    .put("lowScore",Lexicon.lowFrequencySpellingScore(p[2])).put("retainedScore",Lexicon.spellingFrequency(p[2])).put("beforeWork",a.work.toString()).put("afterWork",b.work.toString())
                    .put("lowMatches",JSONArray(java.util.ArrayList(Lexicon.lowFrequencyPool(p[0]).filter {SpellingAssist.repairDistance(p[0],it)==2}).apply {
                        java.util.Collections.sort(this,java.util.Comparator {x,y->java.lang.Integer.compare(Lexicon.lowFrequencySpellingScore(y),Lexicon.lowFrequencySpellingScore(x))})
                    }.take(12)))
                    .put("beforeFirst",leader.w).put("afterFirst",b.words.first().w).put("nativeConsumed",consumed ?: JSONObject.NULL)
                    .put("before",candidates(a)).put("after",candidates(b)).put("passed",passed))
                check(passed){"Coverage, exact leader or budget regression for ${p[0]}"}
                if(rank(a)>0&&rank(b)>rank(a))reviews.put(JSONObject().put("input",p[0]).put("before",rank(a)).put("after",rank(b)))
            }
            for(mask in listOf(0,1,2,4,8,3,5,6,9,10,12,15)) {
                SpellingAssist.correctionFlags=mask;SpellingAssist.lowFrequencyFallback=true
                val result=SpellingAssist.repairs("kaisih")
                val allowed=mask and 10==10
                check(allowed||"kaishui" !in result){"Disabled missing/swap leaked"}
                switches.put(JSONObject().put("mask",mask).put("canonicalGenerated","kaishui" in result).put("passed",true))
            }
            SpellingAssist.correctionFlags=15;SpellingAssist.lowFrequencyFallback=false;val off=SpellingAssist.repairs("kaisih")
            SpellingAssist.lowFrequencyFallback=true;val on=SpellingAssist.repairs("kaisih");check(on==SpellingAssist.repairs("kaisih"))
            check(runCatching{SpellingAssist.repairs("kaisih"){false}}.exceptionOrNull()is java.util.concurrent.CancellationException)
            SpellingAssist.lowFrequencyFallback=false;check(off==SpellingAssist.repairs("kaisih"))
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.lowFrequencyFallback=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"low-frequency-repair/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("device",android.os.Build.MODEL).put("passed",error.isEmpty()&&rows.length()==40).put("error",error).put("cases",rows).put("reviews",reviews).put("switchChecks",switches)
                .put("indexSpellings",Lexicon.lowFrequencyIndexStats()[0]).put("indexBuildNanos",Lexicon.lowFrequencyIndexStats()[1])
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==40&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply{putString("stream","LOW FREQUENCY REPAIR CHECKS PASSED: inspect coverage and ranking observations before promotion\n")})
    }
}
