package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Same native pages, bounded compound coverage, old stable order, and off-controlled native tails. */
object CompoundSwapRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val enabled=FcitxEngine.guardedCompoundSwap;val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();val tailReviews=JSONArray();var error=""
        val sentences=PinyinEngine.completeSentenceAlternatives
        val interactions=JSONArray()
        data class Probe(val raw:String,val target:String,val mask:Int=15,val required:Boolean=false)
        val probes=listOf(2,3,15).map{Probe("zhaobuchuali","找不出来",it,true)}+
            listOf(0,1,8).map{Probe("zhaobuchuali","找不出来",it)}+
            listOf(Probe("zhaobuchulai","找不出来"),Probe("tingbuchuali","听不出来",3),Probe("tingbuchuali","听不出来",15),
                Probe("shuobuchuali","说不出来",3),Probe("xiangbuchuali","想不出来",15),Probe("dabuchuali","打不出来",3),
                Probe("kaoshi","考试"),Probe("kanjie","勘界"),Probe("nihao","你好"),Probe("zd","账单"))
        data class Measured(val words:List<Cand>,val generated:List<String>,val guarded:List<String>,val work:FcitxEngine.RepairWork,val ms:Long,val firstMs:Long)
        fun query(p:Probe,on:Boolean):Measured {
            FcitxEngine.guardedCompoundSwap=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput()
            val start=SystemClock.elapsedRealtime();var first=-1L
            val words=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){if(first<0)first=SystemClock.elapsedRealtime()-start}
            return Measured(words,SpellingAssist.repairs(p.raw),FcitxEngine.lastGuardedSwapSpellings,FcitxEngine.lastRepairWork,SystemClock.elapsedRealtime()-start,first)
        }
        fun sig(c:Cand)=listOf(c.w,c.n,c.py,c.correction,c.fuzzy,c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source)
        fun words(m:Measured)=JSONArray().apply{m.words.take(60).forEach{c->put(JSONObject().put("word",c.w).put("n",c.n).put("py",c.py).put("correction",c.correction).put("nativeRaw",c.nativeChoice?.raw).put("source",c.nativeChoice?.source))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(round in 0..1)for(p in probes) {
                // Isolate the original swap invariant. Since 4.2.40 a verified
                // repair also suppresses an optional inferred Rime sentence.
                PinyinEngine.completeSentenceAlternatives=sentences && !p.required
                val pair=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith{query(p,it)}
                val a=pair.getValue(false);val b=pair.getValue(true);val n=p.raw.count{it!='\''}
                fun rank(m:Measured)=m.words.indexOfFirst{it.w==p.target&&it.n==n}+1
                val oldFull=a.words.filter{it.n==n}.map(::sig)
                val projected=b.words.filter{sig(it)in oldFull}.map(::sig)
                val preserved=projected==oldFull
                val leader=sig(a.words.first())==sig(b.words.first())
                val aS=a.words.map(::sig);val bS=b.words.map(::sig)
                val newlyAdded=b.words.filter{it.n==n&&sig(it) !in oldFull}
                val oldProjection=b.words.filterNot{c->newlyAdded.any{it===c}}
                fun transientTail(c:Cand)=c.n<n&&c.w.codePointCount(0,c.w.length)==1&&c.nativeChoice?.schema=="fcitx/pinyin"&&c.nativeChoice?.raw==p.raw&&c.nativeChoice?.source==p.raw
                val allOldStable=a.words.filterNot(::transientTail).map(::sig)==oldProjection.filterNot(::transientTail).map(::sig)
                val projectionStrict=oldProjection.map(::sig)==aS
                val controls=if(!projectionStrict)List(12){query(p,false)}else emptyList()
                fun nativeTail(c:Cand)=c.n<n&&c.w.codePointCount(0,c.w.length)==1&&
                    c.nativeChoice?.schema=="fcitx/pinyin"&&c.nativeChoice?.raw==p.raw&&c.nativeChoice?.source==p.raw
                fun stable(m:Measured)=m.words.filterNot(::nativeTail).map(::sig)
                val observed=(listOf(a)+controls).flatMap{it.words}.map(::sig).toSet()
                val differing=(a.words+oldProjection).filter{(sig(it)in aS)!=(sig(it)in oldProjection.map(::sig))}
                val tailObserved=controls.isNotEmpty()&&controls.any{it.words.map(::sig)!=aS}&&
                    allOldStable&&controls.all{stable(it)==stable(a)&&sig(it.words.first())==sig(a.words.first())}&&
                    differing.all{nativeTail(it)&&sig(it)in observed}&&oldProjection.all{sig(it) in observed}
                val added=b.words.filter{it.nativeChoice?.schema=="fcitx/pinyin"&&it.nativeChoice?.raw in b.guarded}
                val eligible=added.all {c->c.n==n&&c.correction&&!c.fuzzy&&(Lexicon.knownWord(c.w)||FcitxEngine.compoundSwapEvidence(c,p.raw,c.nativeChoice?.raw.orEmpty()))&&
                    c.py.orEmpty().replace(" ","")==c.nativeChoice?.raw&&c.nativeChoice?.source==p.raw}
                val selected=b.words.firstOrNull{it.w==p.target&&it.n==n}
                val consumed=selected?.takeIf{it.nativeChoice?.schema?.startsWith("fcitx/")==true}?.let{FcitxEngine.consume(it,false)}
                if(p.required) {
                    PinyinEngine.completeSentenceAlternatives=true
                    val off=query(p,false)
                    val on=query(p,true)
                    val extra=off.words.filter {it.sentence && it.n==n && !it.correction &&
                        it.nativeChoice?.schema=="kongye_26" && it.nativeChoice?.source==p.raw &&
                        it.py?.replace(" ","")==p.raw && sig(it) !in aS}
                    val integrated=on.words.firstOrNull {it.w==p.target && it.n==n}
                    val used=integrated?.takeIf{it.nativeChoice?.schema=="fcitx/pinyin"}?.let{FcitxEngine.consume(it,false)}
                    val ok=extra.size==1 && off.words.getOrNull(1)===extra.single() &&
                        stable(off).filterNot{it==sig(extra.single())}==stable(a) && stable(on)==stable(b) &&
                        sig(on.words.first())==sig(off.words.first()) && rank(off)==0 && rank(on) in 1..3 &&
                        integrated?.correction==true && used==n && on.work==off.work && on.generated==off.generated
                    interactions.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round)
                        .put("sentenceOnly",JSONArray(extra.map(::sig))).put("offStable",JSONArray(stable(off)))
                        .put("onStable",JSONArray(stable(on))).put("consumed",used).put("passed",ok))
                    check(ok){"Sentence/swap interaction changed for mask "+p.mask}
                }
                val sameGenerated=a.generated==b.generated
                val unchanged=p.mask and 2!=0||b.guarded.isEmpty()&&a.work==b.work&&(aS==bS||tailObserved)
                val passed=preserved&&leader&&eligible&&sameGenerated&&unchanged&&allOldStable&&(projectionStrict||tailObserved)&&newlyAdded.all{FcitxEngine.compoundSwapEvidence(it,p.raw,it.nativeChoice?.raw.orEmpty())}&&a.work==b.work&&b.guarded.size<=1&&b.work.variants<=12&&b.work.variants<=a.work.variants+1&&
                    (!p.required||rank(b)>0&&rank(b)<=3&&consumed==n)&&(rank(a)==0||rank(b)in 1..rank(a))&&(consumed==null||consumed==n)
                rows.put(JSONObject().put("input",p.raw).put("target",p.target).put("mask",p.mask).put("round",round).put("required",p.required)
                    .put("beforeRank",rank(a)).put("afterRank",rank(b)).put("beforeFirst",a.words.first().w).put("afterFirst",b.words.first().w)
                    .put("allOldStableRelativeOrder",allOldStable).put("oldProjectionStrict",projectionStrict).put("addedFull",JSONArray(newlyAdded.map(::sig))).put("originalCompleteRelativeOrder",preserved).put("originalFirstPreserved",leader).put("newPageWordsVerified",eligible).put("sameGenerated",sameGenerated)
                    .put("guarded",JSONArray(b.guarded)).put("beforeWork",a.work.toString()).put("afterWork",b.work.toString()).put("nativeConsumed",consumed?:JSONObject.NULL)
                    .put("beforeMs",a.ms).put("afterMs",b.ms).put("beforeFirstMs",a.firstMs).put("afterFirstMs",b.firstMs)
                    .put("nativeTailReview",tailObserved).put("allTailDifferencesObservedOff",tailObserved)
                    .put("beforeAllSignatures",JSONArray(aS)).put("afterAllSignatures",JSONArray(bS))
                    .put("offControlSignatures",JSONArray(controls.map{JSONArray(it.words.map(::sig))}))
                    .put("before",words(a)).put("after",words(b)).put("passed",passed))
                if(tailObserved)tailReviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round)
                    .put("scope","Only partial one-character native tails; all stable words and leader unchanged; each changed signature observed with feature off")
                    .put("differences",JSONArray(differing.map(::sig))))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            PinyinEngine.completeSentenceAlternatives=sentences
            FcitxEngine.guardedCompoundSwap=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"compound-swap/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("error",error).put("nativeTailReviews",tailReviews)
                .put("sentenceInteractions",interactions)
                .put("passed",error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect guarded-swap failures"}}
        i.sendStatus(0,Bundle().apply{putString("stream","COMPOUND SWAP CHECKS PASSED\n")})
    }
}
