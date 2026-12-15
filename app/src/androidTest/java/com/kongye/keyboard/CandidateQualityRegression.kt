package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Exposed typo filtering, first callbacks, protected words, and controlled native-tail differences. */
object CandidateQualityRegression {
    @JvmOverloads fun run(i:Instrumentation,token:String,authorized:Boolean,currentProfile:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val enabled=CandidateQuality.enabled;val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val mode=if(currentProfile)"candidate-quality-profile"else "candidate-quality"
        val rows=JSONArray();val reviews=JSONArray();val decoderReviews=JSONArray();var error=""
        data class Probe(val raw:String,val mask:Int=3)
        val probes=if(currentProfile)listOf(Probe("yiubuyiudnakane"),Probe("yiubuyiudnakane",15),Probe("youbuyoudiankane"),Probe("youbuyoudiankane",15))else listOf(Probe("yiubuyiudnakane"),Probe("yiubuyiudnakane",15),Probe("youbuyoudiankane"),Probe("youbuyoudiankane",15),
            Probe("jinttianqizmy"),Probe("hahhazhneshikexiao"),Probe("dabuchuali"),Probe("dabuchuali",15),Probe("zhaobuchuali"),Probe("zhaobuchuali",15),
            Probe("shuobuchuali"),Probe("wojintianyaoqushangban"),Probe("jttqzmy"),Probe("nhao"),Probe("nihaoma"),Probe("kaoshi",15))
        data class Measured(val words:List<Cand>,val work:FcitxEngine.RepairWork,val generated:List<String>,val batches:List<List<Cand>>)
        fun sig(c:Cand)=listOf(c.w,c.n,c.py,c.e?.key,c.score,c.abbr,c.correction,c.fuzzy,c.sentence,c.inputDisplay,c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source,c.secondaryRepair,c.repairBackfill)
        fun query(p:Probe,on:Boolean):Measured {
            CandidateQuality.enabled=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput()
            val batches=ArrayList<List<Cand>>();val start=SystemClock.elapsedRealtime()
            val words=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){batches.add(it)}
            return Measured(words,FcitxEngine.lastRepairWork,SpellingAssist.repairs(p.raw),batches)
        }
        fun words(cs:List<Cand>)=JSONArray().apply{cs.take(80).forEach{put(JSONObject().put("word",it.w).put("n",it.n).put("reading",it.py).put("correction",it.correction).put("known",Lexicon.knownWord(it.w)))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=if(currentProfile)Prefs.fuzzy(ctx)else emptySet()
            for(round in 0..1)for(p in probes) {
                val pair=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith{query(p,it)}
                val a=pair.getValue(false);val b=pair.getValue(true);SpellingAssist.correctionFlags=p.mask
                val projected=CandidateQuality.filter(p.raw,a.words)
                val removed=a.words.filter{c->projected.none{it===c}}
                val subset=projected.all{c->a.words.any{it===c}}&&projected==a.words.filter{it !in removed}
                val protected=a.words.filter{it.n<p.raw.length||it.e!=null||Lexicon.knownWord(it.w)||!it.correction||it.fuzzy||it.nativeChoice?.schema!="fcitx/pinyin"}
                val protectedSafe=protected.all{c->projected.any{it===c}}
                val expected=projected.map(::sig);val actual=b.words.map(::sig);val strict=expected==actual
                fun tail(c:Cand)=c.n<p.raw.length&&c.w.codePointCount(0,c.w.length)==1&&c.nativeChoice?.schema=="fcitx/pinyin"&&c.nativeChoice?.raw==p.raw&&c.nativeChoice?.source==p.raw
                val controls=if(strict)emptyList()else List(12){query(p,false)}
                val baseline=a.words.filterNot(::tail).map(::sig)
                val observed=(listOf(a)+controls).flatMap{it.words}.map(::sig).toSet()
                val different=(projected+b.words).filter{(sig(it)in expected)!=(sig(it)in actual)}
                val reviewed=!strict&&controls.any{it.words.map(::sig)!=a.words.map(::sig)}&&controls.all{it.words.filterNot(::tail).map(::sig)==baseline}&&
                    projected.filterNot(::tail).map(::sig)==b.words.filterNot(::tail).map(::sig)&&different.all{tail(it)&&sig(it)in observed}
                val sameObjects=a.words.map(::sig).toSet()==b.words.map(::sig).toSet()
                val fullOrder=a.words.filter{it.n==p.raw.length}.map(::sig)==b.words.filter{it.n==p.raw.length}.map(::sig)
                val visibleSame=sameObjects&&fullOrder&&sig(a.words.first())==sig(b.words.first())
                val decoderObserved=!strict&&removed.isEmpty()&&visibleSame&&controls.any{it.words.map(::sig)!=a.words.map(::sig)}&&
                    controls.all{CandidateQuality.filter(p.raw,it.words).size==it.words.size}&&controls.any{it.words.map(::sig)==actual}
                val cleaned=b.words.none{CandidateQuality.rejection(p.raw,it)!=null}&&b.batches.isNotEmpty()&&b.batches.all{batch->batch.none{CandidateQuality.rejection(p.raw,it)!=null}}
                val fallback=b.words.any{it.n<p.raw.length&&it.w.any{ch->ch in '一'..'鿿'}}&&b.words.any{it.w==p.raw}
                val screenshot=p.raw=="yiubuyiudnakane"
                val requireReduction=screenshot&&(!currentProfile||p.mask==15)
                val chosen=b.words.firstOrNull{it.n<p.raw.length&&it.w=="有"}
                val consumed=if(screenshot&&chosen!=null)FcitxEngine.consume(chosen,false)else null
                val passed=subset&&protectedSafe&&(strict||reviewed||decoderObserved)&&cleaned&&a.work==b.work&&a.generated==b.generated&&
                    (!requireReduction||removed.size>=3)&&(!screenshot||fallback&&chosen!=null&&consumed==chosen.n)
                rows.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round).put("removed",words(removed)).put("before",words(a.words)).put("after",words(b.words))
                    .put("reductionRequired",requireReduction).put("sameSnapshotSubsetOrder",subset).put("protectedObjectsPreserved",protectedSafe).put("beforeSignatures",JSONArray(a.words.map(::sig))).put("afterSignatures",JSONArray(actual)).put("decoderOffReview",decoderObserved).put("strictProjection",strict).put("nativeTailReview",reviewed)
                    .put("firstCallbacksClean",cleaned).put("fallbackRetained",fallback).put("nativePrefixConsumed",consumed?:JSONObject.NULL).put("sameWork",a.work==b.work).put("sameGenerated",a.generated==b.generated)
                    .put("offControlSignatures",JSONArray(controls.map{JSONArray(it.words.map(::sig))})).put("passed",passed))
                if(decoderObserved)decoderReviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round).put("scope","No filtering applies; identical candidate objects/signatures, original leader and complete order; partial order permutation exactly observed in feature-off control"))
                if(reviewed)reviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round).put("differences",JSONArray(different.map(::sig))))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            CandidateQuality.enabled=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"$mode/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("currentProfile",currentProfile).put("fuzzyProfileEnabled",currentProfile&&Prefs.fuzzy(ctx).isNotEmpty()).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("nativeTailReviews",reviews).put("decoderOffReviews",decoderReviews).put("error",error)
                .put("passed",error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect candidate-quality failures"}}
        i.sendStatus(0,Bundle().apply{putString("stream","CANDIDATE QUALITY CHECKS PASSED\n")})
    }
}
