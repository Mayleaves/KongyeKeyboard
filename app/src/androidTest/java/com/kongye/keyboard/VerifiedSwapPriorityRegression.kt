package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Ranking-only A/B plus same-snapshot object/slot checks; no example-word scoring. */
object VerifiedSwapPriorityRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String{val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val enabled=FcitxEngine.prioritizeVerifiedSwap;val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();val reviews=JSONArray();var error=""
        data class Probe(val raw:String,val target:String,val mask:Int=15)
        val probes=listOf(Probe("dabuchuali","打不出来",2),Probe("dabuchuali","打不出来",3),Probe("dabuchuali","打不出来"),
            Probe("dabuchulai","打不出来"),Probe("shuobuchuali","说不出来",3),Probe("xiangbuchuali","想不出来",3),
            Probe("xiebuchuali","写不出来",3),Probe("kanbuchuali","看不出来",3),Probe("tingbuchuali","听不出来",3),
            Probe("bianij","边际"),Probe("tuoix","拖鞋"),Probe("jianiy","简易"),Probe("qianiy","歉意"),Probe("shoyui","手艺"),
            Probe("dabuchuali","打不出来",0),Probe("dabuchuali","打不出来",1),Probe("dabuchuali","打不出来",8),
            Probe("kaoshi","考试"),Probe("name","那么"),Probe("nihao","你好"),Probe("bj","北京"),Probe("zd","账单"))
        data class Measured(val words:List<Cand>,val work:FcitxEngine.RepairWork,val generated:List<String>,val ms:Long)
        fun sig(c:Cand)=listOf(c.w,c.n,c.py,c.e?.key,c.score,c.abbr,c.correction,c.fuzzy,c.sentence,c.mask?.toList(),c.inputDisplay,c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source,c.secondaryRepair,c.repairBackfill)
        fun query(p:Probe,on:Boolean):Measured{
            FcitxEngine.prioritizeVerifiedSwap=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput()
            val start=SystemClock.elapsedRealtime();val words=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){}
            return Measured(words,FcitxEngine.lastRepairWork,SpellingAssist.repairs(p.raw),SystemClock.elapsedRealtime()-start)
        }
        fun words(m:Measured)=JSONArray().apply{m.words.take(50).forEach{c->put(JSONObject().put("word",c.w).put("n",c.n).put("py",c.py).put("known",Lexicon.knownWord(c.w)).put("secondary",c.secondaryRepair).put("correction",c.correction).put("raw",c.nativeChoice?.raw).put("source",c.nativeChoice?.source))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx);check(PinyinEngine.ready&&FcitxEngine.ready)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(round in 0..1)for(p in probes){
                val pair=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith{query(p,it)}
                val a=pair.getValue(false);val b=pair.getValue(true);val n=p.raw.length
                SpellingAssist.correctionFlags=p.mask
                val projected=FcitxEngine.prioritizeSingleSwap(p.raw,a.words)
                val changed=a.words.indices.filter{projected[it]!==a.words[it]}
                val objectSafe=projected.size==a.words.size&&projected.all{c->a.words.any{it===c}}&&
                    projected.firstOrNull()===a.words.firstOrNull()&&changed.size in listOf(0,2)&&
                    (changed.isEmpty()||projected[changed.first()]===a.words[changed.last()]&&projected[changed.last()]===a.words[changed.first()])
                val promoted=changed.firstOrNull()?.let{projected[it]}
                val protectedSlots=a.words.indices.all{index->!Lexicon.knownWord(a.words[index].w)||a.words[index]===promoted||projected[index]===a.words[index]}
                val pureValid=changed.isEmpty()||promoted!!.secondaryRepair&&promoted.correction&&!promoted.fuzzy&&Lexicon.knownWord(promoted.w)&&
                    promoted.py.orEmpty().replace(" ","") in SpellingAssist.transpositions(p.raw)&&SpellingAssist.repairDistance(p.raw,promoted.py.orEmpty())==1&&
                    !Lexicon.knownWord(a.words[changed.first()].w)&&promoted.nativeChoice?.source==p.raw&&promoted.nativeChoice?.raw==promoted.py.orEmpty().replace(" ","")
                val expected=projected.map(::sig);val actual=b.words.map(::sig)
                fun tail(c:Cand)=c.n<n&&c.w.codePointCount(0,c.w.length)==1&&c.nativeChoice?.schema=="fcitx/pinyin"&&c.nativeChoice?.raw==p.raw
                val strict=expected==actual
                val controls=if(strict)emptyList()else List(12){query(p,false)}
                val baseStable=a.words.filterNot(::tail).map(::sig)
                val observed=(listOf(a)+controls).flatMap{it.words}.map(::sig).toSet()
                val different=(projected+b.words).filter{(sig(it)in expected)!=(sig(it)in actual)}
                val tailReview=!strict&&controls.any{it.words.map(::sig)!=a.words.map(::sig)}&&
                    controls.all{it.words.filterNot(::tail).map(::sig)==baseStable}&&projected.filterNot(::tail).map(::sig)==b.words.filterNot(::tail).map(::sig)&&
                    sig(a.words.first())==sig(b.words.first())&&different.all{tail(it)&&sig(it)in observed}
                fun rank(m:Measured)=m.words.indexOfFirst{it.w==p.target&&it.n==n}+1
                val selected=b.words.firstOrNull{it.w==p.target&&it.n==n}
                val consumed=selected?.takeIf{it.nativeChoice?.schema?.startsWith("fcitx/")==true}?.let{FcitxEngine.consume(it,false)}
                val required=p.raw=="dabuchuali"&&p.mask and 2!=0
                val passed=objectSafe&&protectedSlots&&pureValid&&(strict||tailReview)&&a.work==b.work&&a.generated==b.generated&&
                    (p.mask and 2!=0||changed.isEmpty())&&(!required||rank(b)in 1..3&&consumed==n)&&
                    (rank(a)==0||rank(b)in 1..rank(a))&&(consumed==null||consumed==n)
                rows.put(JSONObject().put("input",p.raw).put("target",p.target).put("mask",p.mask).put("round",round).put("beforeRank",rank(a)).put("afterRank",rank(b))
                    .put("beforeFirst",a.words.first().w).put("afterFirst",b.words.first().w).put("sameSnapshotObjectsAndLeader",objectSafe).put("otherKnownSlotsPreserved",protectedSlots)
                    .put("changedSlots",JSONArray(changed)).put("promotedWord",promoted?.w).put("pureRuleValid",pureValid).put("matchesSameSnapshotProjection",strict).put("nativeTailReview",tailReview)
                    .put("sameNativeWork",a.work==b.work).put("sameGenerated",a.generated==b.generated).put("nativeConsumed",consumed?:JSONObject.NULL).put("beforeMs",a.ms).put("afterMs",b.ms)
                    .put("before",words(a)).put("after",words(b)).put("offControlSignatures",JSONArray(controls.map{JSONArray(it.words.map(::sig))})).put("passed",passed))
                if(tailReview)reviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round).put("differences",JSONArray(different.map(::sig))))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally{
            FcitxEngine.prioritizeVerifiedSwap=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"verified-swap-priority/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("nativeTailReviews",reviews).put("error",error)
                .put("passed",error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect verified swap priority failures"}}
        i.sendStatus(0,Bundle().apply{putString("stream","VERIFIED SWAP PRIORITY CHECKS PASSED\n")})
    }
}
