package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Same native pages and fixed-word positions; unverified phrase order may change since 4.2.29. */
object RepairHomophoneRegression {
    fun warmControl(i:Instrumentation,token:String,enabled:Boolean,authorized:Boolean,shortInputs:Boolean) {
        check(authorized)
        val old=FcitxEngine.expandRepairHomophones
        FcitxEngine.expandRepairHomophones=enabled
        try {FastTypingRegression.run(i,token,true,authorized,shortInputs)}finally {FcitxEngine.expandRepairHomophones=old}
    }
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(name:String):String {val f=File(ctx.filesDir,name);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled;val enabled=FcitxEngine.expandRepairHomophones
        val rows=JSONArray();val reviews=JSONArray();var error=""
        data class Probe(val raw:String,val target:String,val canonical:String,val split:String,val mask:Int=15)
        val families=listOf(
            listOf("tuoix","拖鞋","tuoxie"),listOf("shyru","收入","shuru"),listOf("jianjei","简洁","jianjie"),
            listOf("shijain","实践","shijian"),listOf("bianij","边际","bianji"),listOf("lianjei","连接","lianjie"),
            listOf("yijina","一件","yijian"),listOf("jihsi","及时","jishi"),listOf("shihsi","实时","shishi"),
            listOf("biaohsi","标示","biaoshi"),listOf("liyuo","利诱","liyou"),listOf("yixiagn","异乡","yixiang"))
        val probes=families.flatMapIndexed {n,f->listOf(Probe(f[0],f[1],f[2],if(n<6)"development"else "supplemental-validation"),Probe(f[2],f[1],f[2],"exact-control"))}+
            listOf(Probe("tuoix","拖鞋","tuoxie","master-off",0),Probe("jihsi","及时","jishi","master-off",0))
        data class Measured(val words:List<Cand>,val ms:Long,val firstMs:Long,val work:FcitxEngine.RepairWork,val added:Int,val variants:List<String>)
        fun fingerprint(c:Cand)=listOf(c.w,c.n,c.py,c.score,c.abbr,c.correction,c.fuzzy,c.sentence,c.inputDisplay,c.e?.key,c.mask?.toList(),c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source,c.secondaryRepair)
        fun query(p:Probe,on:Boolean):Measured {
            FcitxEngine.expandRepairHomophones=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput()
            val start=SystemClock.elapsedRealtime();var first=-1L
            val words=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){if(first<0)first=SystemClock.elapsedRealtime()-start}
            return Measured(words,SystemClock.elapsedRealtime()-start,first,FcitxEngine.lastRepairWork,FcitxEngine.lastSecondaryRepairCount,SpellingAssist.repairs(p.raw))
        }
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(round in 0..1)for(p in probes) {
                val values=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith {query(p,it)}
                val a=values.getValue(false);val b=values.getValue(true)
                fun rank(m:Measured)=m.words.indexOfFirst {it.w==p.target&&it.n==p.raw.length}.let {if(it<0)0 else it+1}
                val prior=a.words.filter {it.n==p.raw.length}.map(::fingerprint)
                val retained=b.words.filter {it.n==p.raw.length&&!it.secondaryRepair}.map(::fingerprint)
                val primaryContent=prior.toSet()==retained.toSet()
                val fixedPositions=a.words.withIndex().filter {it.value.n==p.raw.length&&Lexicon.knownWord(it.value.w)}.all {indexed->
                    fingerprint(indexed.value)==b.words.getOrNull(indexed.index)?.let(::fingerprint)
                }
                val extras=b.words.filter {it.secondaryRepair}
                val validExtras=extras.all {it.n==p.raw.length&&it.correction&&!it.fuzzy&&Lexicon.knownWord(it.w)&&it.nativeChoice?.raw==it.py.orEmpty().replace(" ","")&&it.nativeChoice?.source==p.raw}&&
                    extras.groupBy {it.nativeChoice?.raw}.values.all {it.size<=4}
                val leader=fingerprint(a.words.first())==fingerprint(b.words.first())
                val selected=b.words.firstOrNull {it.w==p.target&&it.n==p.raw.length}
                val consumed=selected?.takeIf {it.nativeChoice?.schema?.startsWith("fcitx/")==true}?.let {FcitxEngine.consume(it,false)}
                val passed=primaryContent&&fixedPositions&&leader&&a.work==b.work&&a.variants==b.variants&&validExtras&&b.added<=24&&
                    (p.mask!=0||b.added==0)&&!(rank(a)>0&&rank(b)==0)&&(consumed==null||consumed==p.raw.length)&&
                    (p.raw!="tuoix"||p.mask==0||rank(b)>0&&consumed==p.raw.length)
                fun words(m:Measured)=JSONArray().apply {m.words.take(40).forEach {c->put(JSONObject().put("word",c.w).put("n",c.n).put("reading",c.py).put("secondary",c.secondaryRepair).put("raw",c.nativeChoice?.raw).put("source",c.nativeChoice?.source))}}
                rows.put(JSONObject().put("input",p.raw).put("target",p.target).put("canonical",p.canonical).put("split",p.split).put("mask",p.mask).put("round",round)
                    .put("beforeRank",rank(a)).put("afterRank",rank(b)).put("beforeMs",a.ms).put("afterMs",b.ms).put("beforeFirstMs",a.firstMs).put("afterFirstMs",b.firstMs)
                    .put("nativeWorkUnchanged",a.work==b.work).put("variantsUnchanged",a.variants==b.variants).put("primaryWordsAndOrderPreserved",prior==retained).put("primaryContentPreserved",primaryContent).put("fixedPrimaryPositionsPreserved",fixedPositions).put("leaderPreserved",leader)
                    .put("extraWords",extras.size).put("addedCount",b.added).put("extrasValid",validExtras).put("nativeConsumed",consumed ?: JSONObject.NULL).put("targetSecondary",selected?.secondaryRepair ?: false)
                    .put("before",words(a)).put("after",words(b)).put("passed",passed))
                if(rank(a)>0&&rank(b)>rank(a))reviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("before",rank(a)).put("after",rank(b)))
                check(passed){"Homophone coverage, primary order, budget or consumption changed: ${p.raw}"}
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            FcitxEngine.expandRepairHomophones=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"repair-homophones/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("device",android.os.Build.MODEL)
                .put("passed",error.isEmpty()&&rows.length()==52).put("error",error).put("cases",rows).put("reviews",reviews)
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==52&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply{putString("stream","REPAIR HOMOPHONES PASSED: primary content/fixed-word positions, same native work, bounded additions and actual consumption\n")})
    }
}
