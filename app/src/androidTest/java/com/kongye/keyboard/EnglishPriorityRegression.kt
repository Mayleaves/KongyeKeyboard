package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** English recognition is evaluated on identical decoder snapshots, including primary callbacks. */
object EnglishPriorityRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash(name:String):String {val f=File(ctx.filesDir,name);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();val failures=JSONArray();var error=""
        val overlaps=listOf("fan","man","can","pan","ban","tan","pin","long","song","hang","bang")
        val english=listOf("hello","world","github","openai")
        val math=mapOf("jia" to "+","jian" to "−","cheng" to "×","chu" to "÷")
        val probes=overlaps+english+math.keys+listOf("nihao","qzxq","f","fa","an")
        val mixedInputs=listOf("laos","went","your","ship","laid","tour","many","lao's","laoshi","hello","world","github")
        val expectedCount=96+mixedInputs.size*4
        fun han(c:Cand)=c.w.codePoints().anyMatch{Character.UnicodeScript.of(it)==Character.UnicodeScript.HAN}
        fun exact(raw:String,c:Cand)=c.n==raw.length&&!c.correction&&han(c)&&c.py.orEmpty().replace(" ","").replace("'","")==raw
        fun sameItems(a:List<Cand>,b:List<Cand>)=a.size==b.size&&a.indices.all {a[it]===b[it]}
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet();SpellingAssist.correctionFlags=3
            for(abbr in listOf(true,false))for(raw in probes) {
                PinyinEngine.endInput();val start=SystemClock.elapsedRealtime();var primary=emptyList<Cand>()
                val base=PinyinEngine.candidatesLive(raw.map(Char::toString),abbr,{SystemClock.elapsedRealtime()-start<30000}){primary=it}
                for((stage,list)in listOf("primary" to primary,"complete" to base)) {
                    val beforeWork=FcitxEngine.lastRepairWork
                    prefs.edit().putBoolean(V3Prefs.RECOGNIZE_ENGLISH,false).commit()
                    val off=EnglishInput.recognize(ctx,raw,list)
                    prefs.edit().putBoolean(V3Prefs.RECOGNIZE_ENGLISH,true).commit()
                    val on=EnglishInput.recognize(ctx,raw,list)
                    val recognized=on.firstOrNull {it.n==raw.length&&it.py.isNullOrEmpty()&&it.inputDisplay==raw&&it.w.equals(raw,true)}
                    val old=list.filterNot {c->recognized!=null&&c.w==recognized.w&&c.n==raw.length}
                    val retained=on.filterNot {it===recognized}
                    val originalsKept=if(recognized==null)sameItems(list,on)else sameItems(old,retained)
                    val protected=list.filter {exact(raw,it)}.take(3)
                    val englishAt=recognized?.let {on.indexOf(it)}?:-1
                    val chineseFirst=raw !in overlaps||protected.isNotEmpty()&&recognized!=null&&protected.all {c->on.indexOfFirst{it===c}<englishAt}
                    val realEnglish=raw !in english||recognized!=null&&englishAt==0
                    val symbol=math[raw];val mathKept=symbol==null||on.indexOfFirst{it.w==symbol}==list.indexOfFirst{it.w==symbol}&&on.any{it.w==symbol}
                    val passed=sameItems(off,list)&&originalsKept&&chineseFirst&&realEnglish&&mathKept&&beforeWork==FcitxEngine.lastRepairWork
                    val row=JSONObject().put("input",raw).put("abbreviation",abbr).put("stage",stage).put("englishRank",englishAt+1).put("protectedChinese",JSONArray(protected.map{it.w}))
                        .put("before",JSONArray(list.take(14).map{it.w})).put("after",JSONArray(on.take(14).map{it.w})).put("offUnchanged",sameItems(off,list)).put("nonEnglishObjectsAndOrderPreserved",originalsKept)
                        .put("chineseFirst",chineseFirst).put("englishFirst",realEnglish).put("mathPositionPreserved",mathKept).put("noNativeWorkAdded",beforeWork==FcitxEngine.lastRepairWork).put("passed",passed)
                    rows.put(row);if(!passed)failures.put("$raw abbr=$abbr $stage: Chinese=$chineseFirst English=$realEnglish symbols=$mathKept identity=$originalsKept")
                }
            }
            for(configured in listOf(false,true)) {
                if(configured) {
                    SpellingAssist.configure(ctx)
                    Lexicon.fuzzyRules=Prefs.fuzzy(ctx)
                }
                for(raw in mixedInputs) {
                    PinyinEngine.endInput()
                    var first=emptyList<Cand>()
                    var nativeTeacher=0
                    var nativeOther=0
                    val full=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{true}){
                        first=it
                        if(raw=="laos") {
                            val words=org.fcitx.fcitx5.android.core.Fcitx.getFcitxCandidates(0,12).orEmpty().map{c->c.text}
                            nativeTeacher=words.indexOf("老师")+1
                            nativeOther=words.indexOf("老是")+1
                        }
                    }
                    for((stage,page) in listOf("first" to first,"final" to full)) {
                        val n=raw.count{it!='\''}
                        val head=page.first()
                        val work=FcitxEngine.lastRepairWork
                        check(prefs.edit().putBoolean(V3Prefs.RECOGNIZE_ENGLISH,false).commit())
                        check(EnglishInput.recognize(ctx,raw,page)===page)
                        check(prefs.edit().putBoolean(V3Prefs.RECOGNIZE_ENGLISH,true).commit())
                        val on=EnglishInput.recognize(ctx,raw,page)
                        val rank=on.indexOfFirst{it.inputDisplay==raw && it.w.equals(raw,true) && it.py.isNullOrEmpty()}+1
                        val teacher=on.indexOfFirst{it.w=="老师" && it.py=="lao shi" && it.n==n}+1
                        val ok=when(raw) {
                            "laos" -> teacher==1 && rank==2 && on.first()===head
                            "laoshi","lao's" -> rank==0 && on===page && teacher>0
                            "hello","world","github" -> rank==1
                            else -> rank>0 && (head.e==null || !head.abbr || head.correction || head.fuzzy ||
                                head.n!=n || head.py?.substringBefore(" ")!=raw.dropLast(1) || on.first()===head)
                        } && work==FcitxEngine.lastRepairWork &&
                            sameItems(page.filter{han(it)},on.filter{han(it)})
                        rows.put(JSONObject().put("input",raw).put("stage",stage).put("configured",configured)
                            .put("mask",SpellingAssist.correctionFlags).put("rules",Lexicon.fuzzyRules.size)
                            .put("head",head.w).put("py",head.py.orEmpty()).put("n",head.n).put("abbr",head.abbr)
                            .put("entry",head.e!=null).put("fix",head.correction).put("fuzzy",head.fuzzy)
                            .put("teacher",teacher).put("englishRank",rank).put("passed",ok))
                        if(raw=="laos")rows.getJSONObject(rows.length()-1).put("nativeTeacher",nativeTeacher).put("nativeOther",nativeOther)
                        if(!ok)failures.put("$raw $stage configured=$configured")
                    }
                }
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            val e=prefs.edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()
            SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"english-priority/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("passed",error.isEmpty()&&failures.length()==0&&rows.length()==expectedCount).put("error",error)
                .put("cases",rows).put("failures",failures).put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&failures.length()==0&&rows.length()==expectedCount&&prefs.all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{failures.toString()}}
        i.sendStatus(0,Bundle().apply{putString("stream","ENGLISH PRIORITY PASSED: primary/final snapshots, overlap choices, real English, symbols and restoration\n")})
    }
}
