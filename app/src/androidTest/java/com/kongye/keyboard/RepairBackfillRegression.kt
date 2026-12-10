package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** A/B and B/A coverage with fixed query/global budgets and preserved prior complete choices. */
object RepairBackfillRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash(name:String):String{val f=File(ctx.filesDir,name);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled;val enabled=FcitxEngine.backfillRepairHomophones
        val rows=JSONArray();val failures=JSONArray();val reviews=JSONArray();var error=""
        data class Probe(val raw:String,val target:String,val canonical:String,val split:String,val mask:Int)
        val family=listOf(listOf("shoyui","手艺","shouyi"),listOf("byui","布衣","buyi"),listOf("jianiy","简易","jianyi"),listOf("yihsi","仪式","yishi"),
            listOf("jiehsi","结实","jieshi"),listOf("shlili","示例","shili"),listOf("qianiy","歉意","qianyi"),listOf("qunali","权利","quanli"),listOf("dihzi","抵制","dizhi"))
        val probes=family.flatMapIndexed{index,f->listOf(3,15).map{mask->Probe(f[0],f[1],f[2],if(index==0)"exposed-development"else "supplemental-exposed",mask)}}+
            family.map{Probe(it[2],it[1],it[2],"correct-spelling-control",15)}+
            listOf(Probe("shoyui","手艺","shouyi","master-off",0),Probe("kaoshi","考试","kaoshi","legal-original-control",15),Probe("bj","北京","beijing","abbreviation-control",15))
        data class Result(val words:List<Cand>,val work:FcitxEngine.RepairWork,val variants:List<String>,val count:Int,val backfill:Int,val ms:Long)
        fun signature(c:Cand)=listOf(c.w,c.n,c.py,c.e?.key,c.score,c.abbr,c.correction,c.fuzzy,c.sentence,c.mask?.toList(),c.inputDisplay,c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source,c.secondaryRepair,c.repairBackfill)
        fun query(p:Probe,on:Boolean):Result {
            FcitxEngine.backfillRepairHomophones=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput()
            val start=SystemClock.elapsedRealtime();val words=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){}
            return Result(words,FcitxEngine.lastRepairWork,SpellingAssist.repairs(p.raw),FcitxEngine.lastSecondaryRepairCount,FcitxEngine.lastBackfillRepairCount,SystemClock.elapsedRealtime()-start)
        }
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(round in 0..1)for(p in probes) {
                val values=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith{query(p,it)}
                val a=values.getValue(false);val b=values.getValue(true)
                fun rank(result:Result)=result.words.indexOfFirst{it.w==p.target&&it.n==p.raw.length}.let{if(it<0)0 else it+1}
                val prior=a.words.filter{it.n==p.raw.length}.map(::signature)
                val retained=b.words.filter{it.n==p.raw.length&&!it.repairBackfill}.map(::signature)
                val leader=signature(a.words.first())==signature(b.words.first())
                val exactPrior=prior==retained&&leader
                // A pure candidate-list projection must preserve all old complete
                // objects even if the underlying decoder varies between queries.
                val projected=FcitxEngine.fillSpareHomophones(p.raw,a.words,b.words.filter{it.repairBackfill},24-a.count){true}
                val snapshotSafe=projected.firstOrNull()===a.words.firstOrNull()&&
                    projected.filter{it.n==p.raw.length&&!it.repairBackfill}.let{old->val before=a.words.filter{it.n==p.raw.length};old.size==before.size&&old.indices.all{old[it]===before[it]}}
                val controls=if(exactPrior)emptyList()else List(12){query(p,false)}
                val offSignatures=(listOf(a)+controls).flatMap{it.words.filter{c->c.n==p.raw.length}.map(::signature)}.toSet()
                val offVaries=controls.any{it.words.filter{c->c.n==p.raw.length}.map(::signature)!=prior}
                val observedOff=retained.all{it in offSignatures}&&controls.any{it.words.firstOrNull()?.let(::signature)==signature(b.words.first())}
                val decoderReview=!exactPrior&&offVaries&&observedOff&&snapshotSafe
                if(decoderReview)reviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round).put("reason","Prior complete decoder output differed; variation and resulting choices also observed with backfill disabled").put("offControlWords",JSONArray(controls.map{r->JSONArray(r.words.take(30).map{signature(it).toString()})})))
                val extras=b.words.filter{it.repairBackfill}
                val valid=extras.all{it.secondaryRepair&&it.n==p.raw.length&&it.correction&&!it.fuzzy&&Lexicon.knownWord(it.w)&&
                    it.nativeChoice?.source==p.raw&&it.nativeChoice?.raw==it.py.orEmpty().replace(" ","")}
                val budget=b.count<=24&&b.work.variants<=12&&b.words.filter{it.secondaryRepair}.groupBy{it.nativeChoice?.raw}.values.all{it.size<=4}
                val selected=b.words.firstOrNull{it.w==p.target&&it.n==p.raw.length}
                val consumed=selected?.takeIf{it.nativeChoice?.schema?.startsWith("fcitx/")==true}?.let{FcitxEngine.consume(it,false)}
                val passed=(exactPrior||decoderReview)&&snapshotSafe&&valid&&budget&&a.work==b.work&&a.variants==b.variants&&
                    (p.mask!=0||b.backfill==0)&&!(rank(a)>0&&rank(b)==0)&&(consumed==null||consumed==p.raw.length)&&
                    (p.raw!="shoyui"||p.mask==0||rank(b)>0&&consumed==p.raw.length)
                val row=JSONObject().put("input",p.raw).put("target",p.target).put("canonical",p.canonical).put("split",p.split).put("mask",p.mask).put("round",round)
                    .put("beforeRank",rank(a)).put("afterRank",rank(b)).put("beforeMs",a.ms).put("afterMs",b.ms).put("priorCompleteChoicesAndOrderPreserved",prior==retained)
                    .put("offControlCompleteChoices",JSONArray(controls.map{r->JSONArray(r.words.filter{it.n==p.raw.length}.map{signature(it).toString()})})).put("sameSnapshotObjectsAndLeaderPreserved",snapshotSafe).put("offControlVaries",offVaries).put("differencesObservedOff",observedOff).put("decoderReview",decoderReview).put("leaderPreserved",leader).put("sameNativeWork",a.work==b.work).put("sameVariants",a.variants==b.variants).put("budgetValid",budget).put("extrasValid",valid)
                    .put("totalSecondary",b.count).put("backfilled",b.backfill).put("nativeConsumed",consumed?:JSONObject.NULL).put("passed",passed)
                fun words(cs:List<Cand>)=JSONArray().apply{cs.take(60).forEach{c->put(JSONObject().put("word",c.w).put("n",c.n).put("reading",c.py).put("backfill",c.repairBackfill).put("secondary",c.secondaryRepair).put("raw",c.nativeChoice?.raw).put("source",c.nativeChoice?.source))}}
                rows.put(row.put("before",words(a.words)).put("after",words(b.words)))
                if(!passed)failures.put("${p.raw} mask=${p.mask} round=$round")
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            FcitxEngine.backfillRepairHomophones=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"repair-backfill/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("passed",error.isEmpty()&&failures.length()==0&&rows.length()==60).put("error",error).put("cases",rows).put("failures",failures).put("decoderReviews",reviews).put("settingsPreserved",prefs.all==saved)
                .put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&failures.length()==0&&rows.length()==60&&prefs.all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{failures.toString()}}
        i.sendStatus(0,Bundle().apply{putString("stream","REPAIR BACKFILL PASSED: same native work, preserved complete choices, bounded additions and actual consumption\n")})
    }
}
