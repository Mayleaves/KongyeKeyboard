package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Exposed sentence slips: bounded spelling priority, exact leaders and actual native consumption. */
object SingleEditPriorityRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String{val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val old=SpellingAssist.singleOperationPriority;val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();var error=""
        data class Probe(val raw:String,val target:String,val mask:Int=15,val abbr:Boolean=true,val exact:Boolean=false)
        val families=listOf("dabuchu" to "打不出来","shuobuchu" to "说不出来","kanbuchu" to "看不出来","xiangbuchu" to "想不出来")
        val probes=families.flatMap{(prefix,w)->listOf(Probe(prefix+"ali",w,3),Probe(prefix+"ali",w,15),Probe(prefix+"lai",w,15,exact=true))}+
            listOf(Probe("nhao","你好",8,false),Probe("nhao","你好",15,false),Probe("dabuchuali","打不出来",0),Probe("dabuchuali","打不出来",8),
                Probe("kaoshi","考试",exact=true),Probe("name","那么",exact=true),Probe("bj","北京"),Probe("zd","账单"))
        data class Measured(val words:List<Cand>,val variants:List<String>,val work:FcitxEngine.RepairWork)
        fun query(p:Probe,on:Boolean):Measured {
            SpellingAssist.singleOperationPriority=on;SpellingAssist.correctionFlags=p.mask;PinyinEngine.endInput()
            val start=SystemClock.elapsedRealtime();val words=PinyinEngine.candidatesLive(p.raw.map(Char::toString),p.abbr,{SystemClock.elapsedRealtime()-start<30000}){}
            return Measured(words,SpellingAssist.repairs(p.raw),FcitxEngine.lastRepairWork)
        }
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(round in 0..1)for(p in probes) {
                val pair=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith{query(p,it)}
                val a=pair.getValue(false);val b=pair.getValue(true)
                fun rank(m:Measured)=m.words.indexOfFirst{it.w==p.target&&it.n==p.raw.length}+1
                val selected=b.words.firstOrNull{it.w==p.target&&it.n==p.raw.length}
                val consumed=selected?.takeIf{it.nativeChoice?.schema?.startsWith("fcitx/")==true}?.let{FcitxEngine.consume(it,false)}
                val supported=a.variants.filter{Lexicon.spellingFrequency(it)>0||Lexicon.lowFrequencySpellingScore(it)>0}
                val exactLeader=!p.exact||a.words.first().w==b.words.first().w&&a.words.first().n==b.words.first().n
                val required=p.raw=="dabuchuali"&&p.mask and 2!=0||p.raw=="nhao"
                val passed=b.variants.size<=12&&b.work.variants<=12&&supported.all{it in b.variants}&&exactLeader&&
                    (!required||rank(b)>0)&&(rank(a)==0||rank(b)in 1..rank(a))&&(consumed==null||consumed==p.raw.length)&&
                    (p.mask and 2!=0||!p.raw.endsWith("ali")||"dabuchulai" !in b.variants)
                fun details(m:Measured)=JSONArray().apply{m.words.take(36).forEach{c->put(JSONObject().put("word",c.w).put("n",c.n).put("py",c.py).put("correction",c.correction).put("nativeRaw",c.nativeChoice?.raw).put("source",c.nativeChoice?.source))}}
                rows.put(JSONObject().put("input",p.raw).put("target",p.target).put("mask",p.mask).put("abbr",p.abbr).put("round",round)
                    .put("beforeRank",rank(a)).put("afterRank",rank(b)).put("beforeFirst",a.words.first().w).put("afterFirst",b.words.first().w)
                    .put("beforeVariants",JSONArray(a.variants)).put("afterVariants",JSONArray(b.variants)).put("supportedPreserved",supported.all{it in b.variants})
                    .put("beforeWork",a.work.toString()).put("afterWork",b.work.toString()).put("exactLeaderPreserved",exactLeader).put("nativeConsumed",consumed?:JSONObject.NULL)
                    .put("before",details(a)).put("after",details(b)).put("passed",passed))
            }
            SpellingAssist.singleOperationPriority=true;SpellingAssist.correctionFlags=15
            check(SpellingAssist.repairs("dabuchuali")==SpellingAssist.repairs("dabuchuali"))
            check(runCatching{SpellingAssist.repairs("dabuchuali"){false}}.exceptionOrNull()is java.util.concurrent.CancellationException)
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.singleOperationPriority=old;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"single-edit-priority/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("error",error)
                .put("passed",error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==probes.size*2&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect single-edit coverage and control rows"}}
        i.sendStatus(0,Bundle().apply{putString("stream","SINGLE EDIT PRIORITY CHECKS PASSED\n")})
    }
}
