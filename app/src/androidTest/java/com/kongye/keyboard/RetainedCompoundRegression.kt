package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Same native pages, bounded compound coverage, old stable order, and off-controlled native tails. */
object RetainedCompoundRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val enabled=FcitxEngine.retainedCompoundBackstop;val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();val tailReviews=JSONArray();var error="";var provenancePassed=false
        data class Probe(val raw:String,val target:String,val mask:Int=15,val required:Boolean=false)
        val probes=listOf(Probe("tingbuchulai","听不出来",0,true))+listOf(2,3,15).map{Probe("tingbuchuali","听不出来",it,true)}+
            listOf(0,1,8).map{Probe("tingbuchuali","听不出来",it)}+
            listOf(Probe("shuobuchuali","说不出来",3),Probe("xiangbuchuali","想不出来",15),Probe("xiebuchuali","写不出来",15),Probe("kanbuchuali","看不出来",3),Probe("zhaobuchuali","找不出来",15),Probe("dabuchuali","打不出来",3),
                Probe("yiubuyiudnakane","有不有点卡呢"),Probe("youbuyoudiankane","有不有点卡呢"),Probe("wojintianyaoqushangban","我今天要去上班"),Probe("gaoxinjishu","高新技术"),Probe("gaoxinjisuh","高新技术"),Probe("wobuqingchu","我不清楚"),Probe("wobuqingcuh","我不清楚"),Probe("fapengyouquan","发朋友圈"),Probe("fapengyouquna","发朋友圈"),Probe("feichanghaoyong","非常好用"),Probe("feichanghaoynog","非常好用"),Probe("kaoshi","考试"),Probe("kanjie","勘界"),Probe("nihao","你好"),Probe("zd","账单"))
        data class Measured(val words:List<Cand>,val generated:List<String>,val guarded:List<String>,val work:FcitxEngine.RepairWork,val ms:Long,val firstMs:Long,val compoundWork:List<Long>,val spellings:List<String>)
        fun query(p:Probe,on:Boolean):Measured {
            FcitxEngine.retainedCompoundBackstop=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput()
            val start=SystemClock.elapsedRealtime();var first=-1L
            val words=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){if(first<0)first=SystemClock.elapsedRealtime()-start}
            return Measured(words,SpellingAssist.repairs(p.raw),FcitxEngine.lastGuardedSwapSpellings,FcitxEngine.lastRepairWork,SystemClock.elapsedRealtime()-start,first,FcitxEngine.lastRetainedCompoundWork.toList(),FcitxEngine.lastRepairSpellings.toList())
        }
        fun sig(c:Cand)=listOf(c.w,c.n,c.py,c.correction,c.fuzzy,c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source)
        fun words(m:Measured)=JSONArray().apply{m.words.take(60).forEach{c->put(JSONObject().put("word",c.w).put("n",c.n).put("py",c.py).put("correction",c.correction).put("nativeRaw",c.nativeChoice?.raw).put("source",c.nativeChoice?.source))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val fixed=HashMap<String,MutableSet<String>>()
            ctx.assets.open("lexicon.txt").bufferedReader().use {reader->reader.readLine();while(true){val line=reader.readLine()?:break;val f=line.split(' ');if(f.size==3)fixed.getOrPut(f[1]){HashSet()}.add(f[0].replace(39.toChar(),' '))}}
            @Suppress("UNCHECKED_CAST")val personalMetadata=Lexicon::class.java.getDeclaredField("personalReadingMetadata").apply{isAccessible=true}.get(Lexicon)as MutableSet<String>
            val synthetic="听不出来";val wasTagged=synthetic in personalMetadata
            val normal=Lexicon.retainedCompoundCandidates("tingbuchulai"){true}.any{it.w==synthetic}
            try {personalMetadata.add(synthetic);provenancePassed=normal&&Lexicon.retainedCompoundCandidates("tingbuchulai"){true}.none{it.w==synthetic}}
            finally {if(!wasTagged)personalMetadata.remove(synthetic)}
            check(provenancePassed){"Cached personal reading was treated as fixed evidence"}
            for(round in 0..1)for(p in probes) {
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
                // The prior failed run observed an entire changed table eight
                // times with the feature OFF. Permit only that witnessed
                // two-character native-prefix permutation, never a lost item.
                fun shortPair(c:Cand)=c.n<n&&c.w.length==2&&c.nativeChoice?.schema=="fcitx/pinyin"&&c.nativeChoice?.raw==p.raw&&c.nativeChoice?.source==p.raw
                val pairOrderObserved=newlyAdded.isEmpty()&&aS.toSet()==bS.toSet()&&a.words.size==b.words.size&&controls.any{it.words.map(::sig)==bS}&&
                    a.words.indices.all{at->val x=a.words[at];val y=b.words[at];sig(x)==sig(y)||shortPair(x)&&shortPair(y)&&x.n==y.n&&x.py==y.py&&x.correction==y.correction}
                val added=newlyAdded
                val eligible=added.size<=1&&added.all {c->
                    val spelling=c.py.orEmpty().replace(" ","")
                    c.n==n&&!c.fuzzy&&!c.abbr&&c.nativeChoice==null&&Lexicon.knownWord(c.w)&&c.py in fixed[c.w].orEmpty()&&
                        Lexicon.retainedCompoundCandidates(spelling){true}.any{it.w==c.w&&it.py==c.py}&&
                        (spelling==p.raw&&!c.correction||p.mask and 2!=0&&c.correction&&spelling in b.spellings&&spelling in SpellingAssist.transpositions(p.raw)&&SpellingAssist.repairDistance(p.raw,spelling)==1)
                }
                FcitxEngine.retainedCompoundBackstop=true
                val pure=FcitxEngine.withRetainedCompound(p.raw,b.spellings,a.words){true}
                val pureOld=pure.filter{c->a.words.any{it===c}}
                val sameObjects=pureOld.size==a.words.size&&pureOld.indices.all{pureOld[it]===a.words[it]}&&pure.first()===a.words.first()
                val bounded=b.compoundWork[0]<=13&&b.compoundWork[1]<=416&&a.compoundWork[0]==0L
                val selected=b.words.firstOrNull{it.w==p.target&&it.n==n}
                val consumed=selected?.takeIf{it.nativeChoice?.schema?.startsWith("fcitx/")==true}?.let{FcitxEngine.consume(it,false)}
                val sameGenerated=a.generated==b.generated
                val unchanged=a.work==b.work&&a.spellings==b.spellings
                val passed=preserved&&leader&&eligible&&sameGenerated&&unchanged&&sameObjects&&bounded&&(allOldStable||pairOrderObserved)&&(projectionStrict||tailObserved||pairOrderObserved)&&b.work.variants<=12&&
                    (!p.required||rank(b)>0&&rank(b)<=3&&selected?.n==n)&&(rank(a)==0||rank(b)in 1..rank(a))&&(consumed==null||consumed==n)
                rows.put(JSONObject().put("input",p.raw).put("target",p.target).put("mask",p.mask).put("round",round).put("required",p.required)
                    .put("beforeRank",rank(a)).put("afterRank",rank(b)).put("beforeFirst",a.words.first().w).put("afterFirst",b.words.first().w)
                    .put("allOldStableRelativeOrder",allOldStable).put("oldProjectionStrict",projectionStrict).put("addedFull",JSONArray(newlyAdded.map(::sig))).put("originalCompleteRelativeOrder",preserved).put("originalFirstPreserved",leader).put("newPageWordsVerified",eligible).put("sameSnapshotObjectsPreserved",sameObjects).put("bounded",bounded).put("backstopWork",JSONArray(b.compoundWork)).put("actualRepairSpellings",JSONArray(b.spellings)).put("sameGenerated",sameGenerated)
                    .put("guarded",JSONArray(b.guarded)).put("beforeWork",a.work.toString()).put("afterWork",b.work.toString()).put("nativeConsumed",consumed?:JSONObject.NULL)
                    .put("beforeMs",a.ms).put("afterMs",b.ms).put("beforeFirstMs",a.firstMs).put("afterFirstMs",b.firstMs)
                    .put("nativeTailReview",tailObserved).put("allTailDifferencesObservedOff",tailObserved).put("nativePairOrderReview",pairOrderObserved)
                    .put("beforeAllSignatures",JSONArray(aS)).put("afterAllSignatures",JSONArray(bS))
                    .put("offControlSignatures",JSONArray(controls.map{JSONArray(it.words.map(::sig))}))
                    .put("before",words(a)).put("after",words(b)).put("passed",passed))
                if(tailObserved)tailReviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round)
                    .put("scope","Only partial one-character native tails; all stable words and leader unchanged; each changed signature observed with feature off")
                    .put("differences",JSONArray(differing.map(::sig))))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            FcitxEngine.retainedCompoundBackstop=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"retained-compound/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("error",error).put("personalMetadataRejected",provenancePassed).put("nativeTailReviews",tailReviews)
                .put("passed",error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect retained-compound failures"}}
        i.sendStatus(0,Bundle().apply{putString("stream","RETAINED COMPOUND CHECKS PASSED\n")})
    }
}
