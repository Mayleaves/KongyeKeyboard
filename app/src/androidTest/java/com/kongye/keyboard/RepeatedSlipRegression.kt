package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Bounded repeated neighbor + missing/swap repair, with every correction switch protected. */
object RepeatedSlipRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val enabled=RepeatedSlipRepair.enabled;val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();val reviews=JSONArray();var error=""
        data class Probe(val raw:String,val target:String,val mask:Int=15)
        val probes=(0..15).map{Probe("yiubuyiudnakane","有不有点卡呢",it)}+
            listOf("yiubuyiudnaman" to "有不有点慢","yiubuyiudnare" to "有不有点热").flatMap{(r,w)->listOf(11,15).map{Probe(r,w,it)}}+
            listOf(Probe("youbuyoudiankane","有不有点卡呢"),Probe("yiubuyoudnakane","有不有点卡呢"),Probe("yiubayiudnakane","有不有点卡呢"),Probe("youbuyoudnakane","有不有点卡呢"),
                Probe("dabuchuali","打不出来"),Probe("zhaobuchuali","找不出来"),Probe("nhao","你好"),Probe("jinttianqizmy","今天天气怎么样",3),Probe("wojintianyaoqushangban","我今天要去上班"))
        data class Measured(val words:List<Cand>,val work:FcitxEngine.RepairWork,val probes:Int,val ms:Long)
        fun sig(c:Cand)=listOf(c.w,c.n,c.py,c.e?.key,c.score,c.abbr,c.correction,c.fuzzy,c.sentence,c.inputDisplay,c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source,c.secondaryRepair,c.repairBackfill)
        fun query(p:Probe,on:Boolean):Measured {
            RepeatedSlipRepair.enabled=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput();val start=SystemClock.elapsedRealtime()
            val cs=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){}
            return Measured(cs,FcitxEngine.lastRepairWork,PinyinEngine.lastRepeatedQueries,SystemClock.elapsedRealtime()-start)
        }
        fun words(cs:List<Cand>)=JSONArray().apply{cs.take(60).forEach{put(JSONObject().put("word",it.w).put("n",it.n).put("reading",it.py).put("correction",it.correction).put("schema",it.nativeChoice?.schema).put("raw",it.nativeChoice?.raw).put("source",it.nativeChoice?.source))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(round in 0..1)for(p in probes) {
                val pair=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith{query(p,it)}
                val a=pair.getValue(false);val b=pair.getValue(true);SpellingAssist.correctionFlags=p.mask
                val plan=RepeatedSlipRepair.plan(p.raw){true};val old=a.words.map(::sig)
                val added=b.words.filter{sig(it) !in old&&it.correction&&it.sentence&&it.nativeChoice?.schema=="kongye_26"}
                val projected=b.words.filterNot{it in added};val strict=projected.map(::sig)==old
                fun tail(c:Cand)=c.n<p.raw.length&&c.nativeChoice?.schema=="fcitx/pinyin"&&c.nativeChoice?.raw==p.raw&&c.nativeChoice?.source==p.raw
                val controls=if(strict)emptyList()else List(12){query(p,false)}
                val observed=(listOf(a)+controls).flatMap{it.words}.map(::sig).toSet()
                val different=(a.words+projected).filter{(sig(it)in old)!=(sig(it)in projected.map(::sig))}
                val stable=a.words.filterNot(::tail).map(::sig)==projected.filterNot(::tail).map(::sig)
                val tailReview=!strict&&stable&&controls.any{it.words.map(::sig)!=old}&&controls.all{it.words.filterNot(::tail).map(::sig)==a.words.filterNot(::tail).map(::sig)}&&different.all{tail(it)&&sig(it)in observed}
                val exactOff=!strict&&projected.map(::sig).toSet()==old.toSet()&&a.words.filter{it.n==p.raw.length}.map(::sig)==projected.filter{it.n==p.raw.length}.map(::sig)&&controls.any{it.words.map(::sig)!=old}&&controls.any{it.words.map(::sig)==projected.map(::sig)}
                fun rank(cs:List<Cand>)=cs.indexOfFirst{it.w==p.target&&it.n==p.raw.length}+1
                val required=p.raw.startsWith("yiubuyiu")&&p.mask and 11==11
                val sourceVerified=added.all{c->plan!=null&&c.n==p.raw.length&&c.py.orEmpty().replace(" ","")==plan.spelling&&c.nativeChoice?.raw==plan.spelling&&c.nativeChoice?.source==p.raw&&
                    synchronized(PinyinEngine){val core=PinyinEngine::class.java.getDeclaredField("core").apply{isAccessible=true}.get(PinyinEngine)as RimeBridge
                        core.query("kongye_26",plan.spelling).candidates.firstOrNull()?.let{it.text==c.w&&RepeatedSlipRepair.accepts(plan,it)}==true}}
                val clean=b.words.none{CandidateQuality.rejection(p.raw,it)!=null}
                val passed=sourceVerified&&added.size<=1&&(strict||tailReview||exactOff)&&a.work==b.work&&a.probes==0&&b.probes in 0..1&&clean&&
                    (!required||plan!=null&&b.probes==1&&rank(a.words)==0&&rank(b.words)==1)&&
                    (p.mask and 11==11||plan==null&&b.probes==0&&added.isEmpty())&&(rank(a.words)==0||rank(b.words) in 1..rank(a.words))
                rows.put(JSONObject().put("input",p.raw).put("target",p.target).put("mask",p.mask).put("round",round).put("required",required)
                    .put("plan",plan?.spelling).put("anchor",plan?.anchorWord).put("beforeRank",rank(a.words)).put("afterRank",rank(b.words)).put("requestedExtraQueries",b.probes)
                    .put("strictProjection",strict).put("nativeTailReview",tailReview).put("exactOffReview",exactOff).put("sourceVerified",sourceVerified).put("sameNativeWork",a.work==b.work).put("qualityClean",clean)
                    .put("beforeMs",a.ms).put("afterMs",b.ms).put("before",words(a.words)).put("after",words(b.words)).put("added",words(added))
                    .put("beforeSignatures",JSONArray(old)).put("afterSignatures",JSONArray(b.words.map(::sig))).put("offControlSignatures",JSONArray(controls.map{JSONArray(it.words.map(::sig))})).put("passed",passed))
                if(tailReview||exactOff)reviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round).put("tail",tailReview).put("exactOff",exactOff))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            RepeatedSlipRepair.enabled=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"repeated-slip/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("nativeReviews",reviews).put("error",error)
                .put("passed",error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect repeated-slip failures"}}
        i.sendStatus(0,Bundle().apply{putString("stream","REPEATED SLIP CHECKS PASSED\n")})
    }
}
