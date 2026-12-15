package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Retain one existing Rime full sentence without replacing the native leader. */
object CompleteSentenceRegression {
    @JvmOverloads fun run(i:Instrumentation,token:String,authorized:Boolean,currentProfile:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val enabled=PinyinEngine.completeSentenceAlternatives;val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val testedRules=if(currentProfile)Prefs.fuzzy(ctx)else emptySet<String>()
        val mode=if(currentProfile)"complete-sentence-profile"else "complete-sentence"
        val rows=JSONArray();val reviews=JSONArray();var error=""
        data class Probe(val raw:String,val target:String,val mask:Int=3,val required:Boolean=false)
        val positives=listOf("youbuyoudiankane" to "有不有点卡呢","youbuyoudianman" to "有不有点慢","youbuyoudianre" to "有不有点热")
        val probes=positives.flatMap{(s,w)->listOf(0,3,15).map{Probe(s,w,it,true)}}+
            listOf(Probe("yiubuyiudnakane","有不有点卡呢"),Probe("yiubuyiudnakane","有不有点卡呢",15),
                Probe("shibushiyoudianka","是不是有点卡"),Probe("nengbunengkuaiyidian","能不能快一点"),Probe("wojintianyaoqushangban","我今天要去上班"),
                Probe("dabuchuali","打不出来"),Probe("zhaobuchuali","找不出来"),Probe("jinttianqizmy","今天天气怎么样"),Probe("kaoshi","考试"),Probe("nihao","你好"))
        data class Measured(val words:List<Cand>,val work:FcitxEngine.RepairWork,val generated:List<String>,val ms:Long)
        fun sig(c:Cand)=listOf(c.w,c.n,c.py,c.e?.key,c.score,c.abbr,c.correction,c.fuzzy,c.sentence,c.inputDisplay,c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source,c.secondaryRepair,c.repairBackfill)
        fun query(p:Probe,on:Boolean):Measured {
            PinyinEngine.completeSentenceAlternatives=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput();val start=SystemClock.elapsedRealtime()
            val words=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){}
            return Measured(words,FcitxEngine.lastRepairWork,SpellingAssist.repairs(p.raw),SystemClock.elapsedRealtime()-start)
        }
        fun words(cs:List<Cand>)=JSONArray().apply{cs.take(60).forEach{c->put(JSONObject().put("word",c.w).put("n",c.n).put("reading",c.py).put("sentence",c.sentence).put("correction",c.correction).put("schema",c.nativeChoice?.schema))}}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=testedRules
            for(round in 0..1)for(p in probes) {
                val pair=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith{query(p,it)}
                val a=pair.getValue(false);val b=pair.getValue(true);val old=a.words.map(::sig)
                val added=b.words.filter{sig(it) !in old&&it.sentence&&it.nativeChoice?.schema=="kongye_26"}
                val projected=b.words.filterNot{it in added};val strict=projected.map(::sig)==old
                fun tail(c:Cand)=c.n<p.raw.length&&c.nativeChoice?.schema=="fcitx/pinyin"&&c.nativeChoice?.source==p.raw&&
                    (c.nativeChoice?.raw==p.raw||Prefs.FUZZY_V_U in testedRules&&c.w.codePointCount(0,c.w.length)==1&&
                        c.nativeChoice?.raw in listOf(p.raw.replace('u','v'),p.raw.replace('v','u')))
                val controls=if(strict)emptyList()else List(12){query(p,false)}
                val observed=(listOf(a)+controls).flatMap{it.words}.map(::sig).toSet()
                val changed=(a.words+projected).filter{(sig(it)in old)!=(sig(it)in projected.map(::sig))}
                val stable=a.words.filterNot(::tail).map(::sig)==projected.filterNot(::tail).map(::sig)
                val tailReview=!strict&&stable&&controls.any{it.words.map(::sig)!=old}&&
                    controls.all{it.words.filterNot(::tail).map(::sig)==a.words.filterNot(::tail).map(::sig)}&&changed.all{tail(it)&&sig(it)in observed}
                val exactOff=!strict&&controls.any{it.words.map(::sig)!=old}&&controls.any{it.words.map(::sig)==projected.map(::sig)}&&
                    projected.map(::sig).toSet()==old.toSet()&&a.words.filter{it.n==p.raw.length}.map(::sig)==projected.filter{it.n==p.raw.length}.map(::sig)
                val leader=sig(a.words.first())==sig(b.words.first())
                val eligible=added.size<=1&&added.all{c->c.n==p.raw.length&&!c.correction&&!c.fuzzy&&c.py.orEmpty().replace(" ","")==p.raw&&
                    c.nativeChoice?.raw==p.raw&&c.nativeChoice?.source==p.raw&&c.w.all{it in '一'..'鿿'}&&b.words.indexOf(c)==1}
                fun rank(cs:List<Cand>)=cs.indexOfFirst{it.w==p.target&&it.n==p.raw.length}+1
                val sourceVerified=added.all{c->synchronized(PinyinEngine){
                    val core=PinyinEngine::class.java.getDeclaredField("core").apply{isAccessible=true}.get(PinyinEngine)as RimeBridge
                    core.query("kongye_26",p.raw).candidates.first().let{it.text==c.w&&it.type=="sentence"&&it.end==p.raw.length&&it.pinyin==c.py}
                }}
                val clean=b.words.none{CandidateQuality.rejection(p.raw,it)!=null}
                val passed=leader&&eligible&&sourceVerified&&(strict||tailReview||exactOff)&&a.work==b.work&&a.generated==b.generated&&clean&&
                    (!p.required||rank(a.words)==0&&rank(b.words)==2)&&(rank(a.words)==0||rank(b.words) in 1..rank(a.words))
                rows.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("target",p.target).put("round",round).put("required",p.required)
                    .put("beforeRank",rank(a.words)).put("afterRank",rank(b.words)).put("added",words(added)).put("before",words(a.words)).put("after",words(b.words))
                    .put("leaderPreserved",leader).put("eligible",eligible).put("sourceVerified",sourceVerified).put("strictProjection",strict).put("nativeTailReview",tailReview).put("exactOffReview",exactOff)
                    .put("sameNativeWork",a.work==b.work).put("sameGenerated",a.generated==b.generated).put("qualityFilterClean",clean).put("beforeMs",a.ms).put("afterMs",b.ms)
                    .put("beforeSignatures",JSONArray(old)).put("afterSignatures",JSONArray(b.words.map(::sig))).put("offControlSignatures",JSONArray(controls.map{JSONArray(it.words.map(::sig))})).put("passed",passed))
                if(tailReview||exactOff)reviews.put(JSONObject().put("input",p.raw).put("mask",p.mask).put("round",round).put("tail",tailReview).put("exactOff",exactOff))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            PinyinEngine.completeSentenceAlternatives=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"$mode/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("currentProfile",currentProfile).put("fuzzyEnabled",testedRules.isNotEmpty()).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("nativeReviews",reviews).put("error",error)
                .put("passed",error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect complete sentence failures"}}
        i.sendStatus(0,Bundle().apply{putString("stream","COMPLETE SENTENCE CHECKS PASSED\n")})
    }
}
