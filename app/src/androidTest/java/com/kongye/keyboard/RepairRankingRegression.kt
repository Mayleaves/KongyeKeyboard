package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** A/B/BA on the same decoder. Ranking may change, candidate identity/consumption may not. */
object RepairRankingRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(name:String):String {val f=File(ctx.filesDir,name);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled;val ranking=FcitxEngine.rankRepairCandidates
        val rows=JSONArray();val reviews=JSONArray();val tailReviews=JSONArray();var error=""
        data class Probe(val raw:String,val target:String,val mask:Int=15,val split:String="development")
        // First six new families develop the rule; later six evaluate it. Old examples are regressions only.
        val probes=listOf(
            Probe("shupji","手机"),Probe("diqnnoa","电脑"),Probe("tinaqi","天气"),
            Probe("xuexiso","学校"),Probe("gongzup","工作"),Probe("shyru","输入"),
            Probe("beijign","北京",split="supplemental-validation"),Probe("shangdina","商店",split="supplemental-validation"),
            Probe("yinyie","音乐",split="supplemental-validation"),Probe("kanjain","看见",split="supplemental-validation"),
            Probe("dianynig","电影",split="supplemental-validation"),Probe("anqian","安全",split="supplemental-validation"),
            Probe("weuren","确认",split="exposed-regression"),Probe("kianjei","连接",3,"exposed-regression"),
            Probe("kianjei","连接",15,"exposed-regression"),Probe("cshi","测试",15,"exposed-regression"),
            Probe("shouji","手机",split="exact-control"),Probe("diannao","电脑",split="exact-control"),
            Probe("beijing","北京",split="exact-control"),Probe("yinyue","音乐",split="exact-control"),
            Probe("kaoshi","考试",split="exact-control"),Probe("name","那么",split="exact-control"),
            Probe("bj","北京",split="abbreviation-control"),Probe("cshi","城市",split="abbreviation-control"),
            Probe("weuren","确认",0,"off-control"),Probe("kianjei","连接",0,"off-control")
        )
        data class Measured(val words:List<Cand>,val ms:Long,val first:Long,val work:FcitxEngine.RepairWork)
        fun signature(c:Cand)=listOf(c.w,c.n,c.py,c.score,c.abbr,c.correction,c.fuzzy,c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source)
        fun query(p:Probe,enabled:Boolean):Measured {
            FcitxEngine.rankRepairCandidates=enabled;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput()
            val start=SystemClock.elapsedRealtime();var first=-1L
            val words=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){if(first<0)first=SystemClock.elapsedRealtime()-start}
            return Measured(words,SystemClock.elapsedRealtime()-start,first,FcitxEngine.lastRepairWork)
        }
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
            PinyinEngine.initialize(ctx);check(PinyinEngine.ready&&FcitxEngine.ready)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(round in 0..1)for(p in probes) {
                val values=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith {query(p,it)}
                val a=values.getValue(false);val b=values.getValue(true)
                fun rank(m:Measured)=m.words.indexOfFirst {it.w==p.target&&it.n==p.raw.length}.let {if(it<0)0 else it+1}
                val identical=a.words.map(::signature).toSet()==b.words.map(::signature).toSet()
                val differing=(a.words+b.words).filter {c->(signature(c) in a.words.map(::signature))!=(signature(c) in b.words.map(::signature))}
                val controls=if(identical)emptyList()else List(4){query(p,false)}
                val baselineVaries=controls.any {it.words.map(::signature).toSet()!=a.words.map(::signature).toSet()}
                fun full(m:Measured)=m.words.filter {it.n==p.raw.length||it.w.codePointCount(0,it.w.length)>1||it.nativeChoice==null}.map(::signature).toSet()
                val fullStable=controls.all {full(it)==full(a)}&&full(a)==full(b)
                val observed=(listOf(a)+controls).flatMap {it.words}.map(::signature).toSet()
                // Only untouched partial native characters may be separated as
                // source-decoder observations. The same-snapshot transform below
                // must still preserve ALL objects, metadata and legal word order.
                val nativeTailOnly=!identical&&fullStable&&differing.all {c->
                    c.n<p.raw.length&&c.w.codePointCount(0,c.w.length)==1&&c.nativeChoice?.raw==p.raw
                }
                // Chips occupy fixed slot four independently of legal words.
                // The complete candidate-set assertion still includes them.
                fun protectedWords(m:Measured)=m.words.filter {!it.correction&&Lexicon.knownWord(it.w)&&it.py!=null&&(it.n==p.raw.length||it.w.codePointCount(0,it.w.length)>1)}.map(::signature)
                val projected=FcitxEngine.rankRepairs(p.raw,a.words)
                val transformPreserved=projected.size==a.words.size&&projected.all {c->a.words.any {it===c}}&&projected.map(::signature).toSet()==a.words.map(::signature).toSet()&&
                    projected.filter {!it.correction}.map(::signature)==a.words.filter {!it.correction}.map(::signature)
                val protected=protectedWords(a)==protectedWords(b)&&transformPreserved
                val unchanged=p.mask!=0||a.words.map(::signature)==b.words.map(::signature)
                val exact=p.split!="exact-control"||signature(a.words.first())==signature(b.words.first())
                val passed=(identical||nativeTailOnly)&&protected&&unchanged&&exact&&a.work==b.work
                val row=JSONObject().put("input",p.raw).put("target",p.target).put("mask",p.mask).put("split",p.split).put("round",round)
                    .put("beforeRank",rank(a)).put("afterRank",rank(b)).put("beforeMs",a.ms).put("afterMs",b.ms)
                    .put("beforeFirstMs",a.first).put("afterFirstMs",b.first).put("identicalCandidateSet",identical)
                    .put("protectedOrder",protected).put("protectedOrderScope","fixed non-correction words; secondary-ranking-probe separately verifies every fixed word slot").put("sameNativeWork",a.work==b.work).put("passed",passed)
                    .put("baselineTailVaries",baselineVaries).put("nativeTailOnly",nativeTailOnly)
                    .put("allTailDifferencesObservedOff",differing.all {signature(it) in observed}).put("sameSnapshotObjectsPreserved",transformPreserved)
                    .put("differences",JSONArray(differing.map {signature(it).toString()}))
                    .put("offControlSets",JSONArray(controls.map {m->JSONArray(m.words.map {signature(it).toString()})}))
                fun candidates(m:Measured)=JSONArray().apply {m.words.take(16).forEach {c->put(JSONObject().put("word",c.w).put("reading",c.py).put("n",c.n).put("correction",c.correction)
                    .put("frequency",Lexicon.spellingWordFrequency(c.py.orEmpty().replace(" ",""),c.w)).put("editCost",SpellingAssist.repairDistance(p.raw,c.py.orEmpty())))}}
                row.put("before",candidates(a)).put("after",candidates(b));rows.put(row)
                if(nativeTailOnly)tailReviews.put(JSONObject().put("input",p.raw).put("round",round).put("baselineVaries",baselineVaries)
                    .put("allDifferencesObservedOff",row.getBoolean("allTailDifferencesObservedOff")).put("differences",row.getJSONArray("differences")))
                if(rank(a)>0&&(rank(b)==0||rank(b)>rank(a)))reviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("before",rank(a)).put("after",rank(b)))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            FcitxEngine.rankRepairCandidates=ranking;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning
            runCatching {PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"repair-ranking/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("device",android.os.Build.MODEL).put("passed",error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all {rows.getJSONObject(it).getBoolean("passed")}).put("error",error).put("cases",rows).put("reviews",reviews).put("nativeTailReviews",tailReviews)
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all {rows.getJSONObject(it).getBoolean("passed")}&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty {"Inspect candidate-set failures in repair-ranking/results.json"}}
        i.sendStatus(0,Bundle().apply{putString("stream","REPAIR RANKING PASSED: A/B/BA, native calls and candidate identity checked; inspect reviews before promotion\n")})
    }
}
