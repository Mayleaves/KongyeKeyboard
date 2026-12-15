package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Exact fixed-word precedence, with explicit non-exact and known-leader guards. */
object RetainedExactRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val enabled=FcitxEngine.preferRetainedExact;val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();val guards=JSONArray();var error=""
        data class Probe(val raw:String,val target:String,val mask:Int=15,val required:Boolean=false)
        val probes=listOf(0,3,15).map{Probe("tingbuchulai","听不出来",it,true)}+
            listOf(0,2,3,15).map{Probe("tingbuchuali","听不出来",it)}+
            listOf(Probe("shuobuchulai","说不出来"),Probe("shuobuchuali","说不出来"),Probe("dabuchulai","打不出来"),Probe("dabuchuali","打不出来"),
                Probe("zhaobuchulai","找不出来"),Probe("zhaobuchuali","找不出来"),Probe("xiangbuchuali","想不出来"),Probe("xiebuchuali","写不出来"),
                Probe("gaoxinjishu","高新技术"),Probe("gaoxinjisuh","高新技术"),Probe("wobuqingchu","我不清楚"),Probe("wobuqingcuh","我不清楚"),
                Probe("fapengyouquan","发朋友圈"),Probe("feichanghaoyong","非常好用"),Probe("wojintianyaoqushangban","我今天要去上班"),
                Probe("yiubuyiudnakane","有不有点卡呢"),Probe("youbuyoudiankane","有不有点卡呢"),Probe("kaoshi","考试"),Probe("kanjie","勘界"),Probe("zd","账单"),Probe("nihao","你好"))
        fun sig(c:Cand)=listOf(c.w,c.n,c.py,c.correction,c.fuzzy,c.abbr,c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source)
        data class Measured(val words:List<Cand>,val variants:List<String>,val nativeWork:String,val rawSpellings:List<String>,val compoundWork:List<Long>)
        fun query(p:Probe,on:Boolean):Measured {
            FcitxEngine.preferRetainedExact=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput();val start=SystemClock.elapsedRealtime()
            val cs=PinyinEngine.candidatesLive(p.raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){}
            return Measured(cs,SpellingAssist.repairs(p.raw),FcitxEngine.lastRepairWork.toString(),FcitxEngine.lastRepairSpellings.toList(),FcitxEngine.lastRetainedCompoundWork.toList())
        }
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx);check(FcitxEngine.ready&&PinyinEngine.ready)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            // Real dictionary evidence in the same immutable native snapshot.
            val raw="tingbuchulai";val reading="ting bu chu lai"
            fun leader(word:String="停步出来",n:Int=raw.length,py:String=reading,correction:Boolean=false,fuzzy:Boolean=false,abbr:Boolean=false,schema:String="fcitx/pinyin",source:String=raw)=Cand(word,n,null,0f,abbr=abbr,py=py,fuzzy=fuzzy,correction=correction,nativeChoice=RimeChoice(schema,raw,source))
            val controls=listOf("eligible" to listOf(leader()),"known" to listOf(leader("听不出来")),"existing-known" to listOf(leader(),Cand("不出来",raw.length,null,0f,py=reading)),
                "corrected" to listOf(leader(correction=true)),"fuzzy" to listOf(leader(fuzzy=true)),"initials" to listOf(leader(abbr=true)),"partial" to listOf(leader(n=4)),
                "different-reading" to listOf(leader(py="ting bu chu le")),"different-schema" to listOf(leader(schema="kongye_26")),"different-source" to listOf(leader(source="tingbuchuali")),
                "length-mismatch" to listOf(leader(word="停步出案例")))
            SpellingAssist.correctionFlags=15
            for((kind,source)in controls) {
                FcitxEngine.preferRetainedExact=false;val before=FcitxEngine.withRetainedCompound(raw,emptyList(),source){true}
                FcitxEngine.preferRetainedExact=true;val after=FcitxEngine.withRetainedCompound(raw,emptyList(),source){true}
                val oldPreserved=after.filter{c->source.any{it===c}}.let{it.size==source.size&&it.indices.all{at->it[at]===source[at]}}
                val expected=if(kind=="eligible")after.first().w=="听不出来"&&before.first()===source.first()else after.first()===source.first()
                check(oldPreserved&&expected);guards.put(JSONObject().put("kind",kind).put("oldObjectsPreserved",oldPreserved).put("passed",true))
            }
            for(round in 0..1)for(p in probes) {
                val pair=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith{query(p,it)};val a=pair.getValue(false);val b=pair.getValue(true)
                fun rank(m:Measured)=m.words.indexOfFirst{it.w==p.target&&it.n==p.raw.length}+1
                val aS=a.words.map(::sig);val bS=b.words.map(::sig)
                val at=a.words.indexOfFirst{it.w==b.words.first().w&&sig(it)==sig(b.words.first())}
                val moved=at>0&&b.words.first().nativeChoice==null&&!b.words.first().correction&&b.words.first().py.orEmpty().replace(" ","")==p.raw
                val expected=if(moved)listOf(a.words[at])+a.words.filterIndexed{n,_->n!=at}else a.words
                val strict=expected.map(::sig)==bS
                fun partial(c:Cand)=c.n<p.raw.length&&c.w.codePointCount(0,c.w.length)==1&&c.nativeChoice?.schema=="fcitx/pinyin"&&c.nativeChoice?.raw==p.raw&&c.nativeChoice?.source==p.raw
                val controls=if(!strict)List(12){query(p,false)}else emptyList()
                val stable=expected.filterNot(::partial).map(::sig)==b.words.filterNot(::partial).map(::sig)
                val witnessed=(listOf(a)+controls).flatMap{it.words}.map(::sig).toSet()
                val delta=(expected+b.words).filter{(sig(it)in expected.map(::sig))!=(sig(it)in bS)}
                val tail=controls.isNotEmpty()&&stable&&delta.all{partial(it)&&sig(it)in witnessed}&&controls.all{it.words.filterNot(::partial).map(::sig)==a.words.filterNot(::partial).map(::sig)}
                val pairOrder=!moved&&aS.toSet()==bS.toSet()&&aS.size==bS.size&&controls.any{it.words.map(::sig)==bS}&&a.words.indices.all{n->
                    val x=a.words[n];val y=b.words[n];sig(x)==sig(y)||x.n<p.raw.length&&y.n==x.n&&x.w.length==2&&y.w.length==2&&x.py==y.py&&x.correction==y.correction&&x.nativeChoice?.schema=="fcitx/pinyin"&&y.nativeChoice?.schema=="fcitx/pinyin"&&x.nativeChoice?.raw==p.raw&&y.nativeChoice?.raw==p.raw&&x.nativeChoice?.source==p.raw&&y.nativeChoice?.source==p.raw}
                val proof=if(moved){val c=b.words.first();val f=a.words.first();!c.fuzzy&&!c.abbr&&c.n==p.raw.length&&Lexicon.knownWord(c.w)&&!Lexicon.knownWord(f.w)&&!f.correction&&!f.abbr&&!f.fuzzy&&f.n==c.n&&f.py==c.py&&a.words.none{it!==a.words[at]&&it.n==p.raw.length&&(it.e!=null||Lexicon.knownWord(it.w))}}else true
                val sameWork=a.nativeWork==b.nativeWork&&a.variants==b.variants&&a.rawSpellings==b.rawSpellings&&a.compoundWork.take(2)==b.compoundWork.take(2)
                val passed=(strict||tail||pairOrder)&&proof&&sameWork&&(!p.required||rank(a)==2&&rank(b)==1)&&(p.raw!="tingbuchuali"||rank(a)==rank(b))
                rows.put(JSONObject().put("input",p.raw).put("target",p.target).put("mask",p.mask).put("round",round).put("beforeRank",rank(a)).put("afterRank",rank(b)).put("moved",moved).put("proof",proof).put("strictExpectedPermutation",strict).put("nativeTailReview",tail).put("nativePairOrderReview",pairOrder).put("sameWork",sameWork)
                    .put("before",JSONArray(aS)).put("after",JSONArray(bS)).put("offControls",JSONArray(controls.map{JSONArray(it.words.map(::sig))})).put("passed",passed))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            FcitxEngine.preferRetainedExact=enabled;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            val passed=error.isEmpty()&&guards.length()==11&&rows.length()==56&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}
            File(ctx.getExternalFilesDir(null),"retained-exact/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("complete",true).put("passed",passed).put("error",error).put("cases",rows).put("sameSnapshotGuards",guards)
                .put("settingsPreserved",Prefs.of(ctx).all==prefs).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
            check(passed&&Prefs.of(ctx).all==prefs&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect exact-word precedence cases"}}
        }
        i.sendStatus(0,Bundle().apply{putString("stream","RETAINED EXACT PRIORITY PASSED\n")})
    }
}
