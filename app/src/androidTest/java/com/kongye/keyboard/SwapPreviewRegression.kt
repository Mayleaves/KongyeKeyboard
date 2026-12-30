package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Detached decoder snapshots only. No editor, touches or clipboard. */
object SwapPreviewRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_") || authorized)
        val ctx=i.targetContext
        val saved=Prefs.of(ctx).all.toMap()
        val flags=SpellingAssist.correctionFlags
        val fuzzy=Lexicon.fuzzyRules
        val learning=Lexicon.learningEnabled
        fun digest(name:String):List<Byte>? {
            val f=File(ctx.filesDir,name)
            return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).toList() else null
        }
        val personal=digest("user_lexicon.txt")
        val stats=digest("typing-stats.json")
        val rows=JSONArray()
        var error=""
        val targets=mapOf("wetni" to "问题","zenmeabn" to "怎么办","xieixe" to "谢谢")
        val repeated=listOf("shi","wang","kan","chang","gang","man","jin","jie","hao","ming",
            "xiang","tian","xie","bao","bai","deng","shuo")
        val adjacent=repeated.flatMap {syllable->
            (0 until syllable.lastIndex).map {k->
                syllable+syllable.take(k)+syllable[k+1]+syllable[k]+syllable.drop(k+2)
            }
        }.distinct().filterNot {it in targets}
        val controls=listOf("wenti","zenmeban","we'tni","zenme'abn","jitnian","shoyui","weihsi",
            "laos","ying","chen","nani","jintian","wtkl","wutangkl","tingbuchulai","tingbuchuali",
            "xiexie","xie'ixe","xie'xie","xieix","xiex")
        val compound=listOf("dabuchuali","kanbuchuali","shuobuchuali","xiebuchuali","xiangbuchuali",
            "zhaobuchuali","tingbu'chuali","tingbuchu'ali","tingbuchual")
        val other=listOf("shengri","diannao","meitian","mingtian","pengyou","zheyang","zhidao","keyi",
            "shijian","dianying","xianzai","shouji","kaoshi","huoche","xuexi","daodi")
        try {
            EngineStartup.start(ctx)
            EngineStartup.awaitCandidates(listOf("mno"),false){true}
            PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready && FcitxEngine.ready)
            Lexicon.learningEnabled=false
            for(profile in listOf("all","fuzzy","configured","off")) {
                if(profile=="configured") {
                    SpellingAssist.configure(ctx)
                    Lexicon.fuzzyRules=Prefs.fuzzy(ctx)
                } else if(profile=="fuzzy") {
                    SpellingAssist.correctionFlags=7
                    Lexicon.fuzzyRules=setOf("z-zh","c-ch","s-sh","n-l","f-h","v-u","en-eng","in-ing")
                } else {
                    SpellingAssist.correctionFlags=if(profile=="all")15 else 13
                    Lexicon.fuzzyRules=emptySet()
                }
                val flagsNow=SpellingAssist.correctionFlags
                val probes=targets.keys+controls+compound+if(profile=="all")adjacent+other.flatMap {word->
                    (0 until word.lastIndex).filter {word[it]!=word[it+1]}.map {k->
                        word.substring(0,k)+word[k+1]+word[k]+word.substring(k+2)
                    }
                }else emptyList()
                for(raw in probes) {
                    PinyinEngine.endInput()
                    val keys=raw.map(Char::toString)
                    var primary=emptyList<Cand>()
                    val start=SystemClock.elapsedRealtime()
                    val final=PinyinEngine.candidatesLive(keys,true,{SystemClock.elapsedRealtime()-start<30000}) {primary=it}
                    val before=FcitxEngine.lastRepairWork
                    val swap=Lexicon.earlySwap(keys,raw,primary)
                    val boundary=Lexicon.earlyBoundarySwap(keys,raw,primary)
                    val boundaryOk=boundary==null || (swap==null && flagsNow and 2!=0 &&
                        boundary.correction && boundary.e!=null && boundary.n==raw.length &&
                        boundary.w==final.firstOrNull()?.w && boundary.py==final.first().py &&
                        boundary.n==final.first().n && primary.none {it.w==boundary.w} &&
                        SpellingAssist.repairDistance(raw,boundary.py.orEmpty())==1 &&
                        Lexicon.earlyBoundarySwap(keys,raw,primary+Cand("词",raw.length,null,0f,py=raw))==null)
                    val alternative=if(swap==null)Lexicon.earlyCompoundAlternative(keys,raw,primary){true} else null
                    val finalRank=if(alternative==null)0 else final.indexOfFirst {
                        it.w==alternative.w && it.py==alternative.py && it.n==alternative.n
                    }+1
                    val alternativeOk=if(alternative==null)raw!="tingbuchuali" || flagsNow and 2==0
                    else flagsNow and 2!=0 && raw.all {it in 'a'..'z'} && finalRank==2 &&
                        alternative.n==raw.length && alternative.correction && alternative.nativeChoice==null &&
                        SpellingAssist.repairDistance(raw,alternative.py.orEmpty())==1 &&
                        primary.none {it.w==alternative.w} && primary.first().w==final.first().w &&
                        (raw!="tingbuchuali" || alternative.w=="听不出来")
                    val compoundGuards=if(raw=="tingbuchuali") {
                        fun reject(page:List<Cand>)=Lexicon.earlyCompoundAlternative(keys,raw,page){true}==null
                        val learned=Entry(arrayOf("ting","bu","chu","lai"),"听不出来",99,user=true)
                        listOf(reject(primary+Cand("听不出来",12,learned,0f,py="ting bu chu lai")),
                            reject(primary+Cand("甲乙丙丁",12,null,0f,abbr=true)),
                            reject(primary+Cand("甲乙丙丁",12,null,0f,py="ting bu chua li")),
                            reject(primary+Cand("甲乙丙丁",12,null,0f,fuzzy=true)),
                            Lexicon.earlyCompoundAlternative(listOf("ting","bu","chuali"),raw,primary){true}==null)
                    }else emptyList()
                    val expected=targets[raw]
                    val effective=swap ?: primary.firstOrNull()
                    val protected=raw in controls || raw=="xiangixang" || flagsNow and 2==0
                    val consistent=swap==null || (swap.w==final.firstOrNull()?.w && swap.n==raw.length &&
                        swap.n==final.first().n && swap.py==final.first().py && swap.correction && !swap.fuzzy &&
                        swap.e!=null && Lexicon.spellingWordFrequency(swap.py.orEmpty().replace(" ",""),swap.w)>0 &&
                        SpellingAssist.repairDistance(raw,swap.py.orEmpty())==1)
                    val matched=expected==null || flagsNow and 2==0 ||
                        (effective?.w==expected && effective?.n==raw.length && final.firstOrNull()?.w==expected)
                    val repeatGuards=if(raw=="xieixe") {
                        val inferred=Cand("甲乙丙丁",6,null,0f,py="xi ri xie e",
                            nativeChoice=RimeChoice("fcitx/pinyin",raw),correction=true)
                        val learned=Entry(arrayOf("xie","xie"),"写写",100,user=true)
                        fun probe(vararg extra:Cand)=Lexicon.earlySwap(keys,raw,listOf(inferred)+extra)
                        listOf((probe()?.w=="谢谢")== (flagsNow and 2!=0),
                            probe(Cand("写写",6,learned,0f,py="xie xie",correction=true))==null,
                            probe(Cand("甲乙",6,null,0f,py="xie ixe"))==null,
                            probe(Cand("甲乙",6,null,0f,py="xie xie",fuzzy=true,correction=true))==null,
                            probe(Cand("甲乙",6,null,0f,py="xie xie",abbr=true))==null,
                            probe(Cand("写写",6,null,0f,py="xie xie",correction=true))==null,
                            Lexicon.earlySwap(listOf("xie","ixe"),raw,listOf(inferred))==null)
                    }else emptyList()
                    val ok=alternativeOk && compoundGuards.all {it} && repeatGuards.all {it} && primary.isNotEmpty() && final.isNotEmpty() && (!protected || swap==null) &&
                        matched && consistent && boundaryOk && before==FcitxEngine.lastRepairWork
                    val diagnostics=if(android.os.Build.HARDWARE=="ranchu" && (expected!=null || !ok))
                        JSONObject().put("display",Lexicon.streamingDisplay(keys)).put("fixed",Lexicon.spellingFrequency(raw))
                            .put("finalHead",JSONArray(final.take(5).map {listOf(it.w,it.n,it.py)}))
                            .put("primary",JSONArray(primary.take(18).map {listOf(it.w,it.n,it.py,it.correction,it.abbr,
                                it.fuzzy,it.e!=null,Lexicon.knownWord(it.w))}))
                            .put("swapSpellings",JSONArray(SpellingAssist.transpositions(raw))) else null
                    rows.put(JSONObject().put("diagnostics",diagnostics).put("input",raw).put("profile",profile).put("mask",flagsNow)
                        .put("boundaryPreview",boundary!=null).put("boundaryMatchesFinal",boundaryOk)
                        .put("derivedRepeat",raw in adjacent)
                        .put("alternative",alternative!=null).put("alternativeFinalRank",finalRank)
                        .put("alternativeOk",alternativeOk).put("compoundGuards",JSONArray(compoundGuards))
                        .put("repeatGuards",JSONArray(repeatGuards))
                        .put("finalTarget",expected!=null && final.firstOrNull()?.w==expected)
                        .put("firstTarget",expected!=null && primary.firstOrNull()?.w==expected)
                        .put("guards",if(raw!="wetni" || flagsNow and 2==0)null else {
                            // Synthetic inputs only. Keep booleans, never device words or readings.
                            val fixture=Cand("无恶替你",5,null,0f,abbr=true,py="wu e ti ni")
                            val head=primary.firstOrNull()
                            fun permits(page:List<Cand>)=Lexicon.earlySwap(keys,raw,page)?.w==expected
                            JSONObject().put("fixture",permits(listOf(fixture)))
                                .put("controlFixture",permits(listOf(Cand("甲乙丙丁",5,null,0f,abbr=true,py="wu e ti ni"))))
                                .put("sameSegmentation",Lexicon.streamingDisplay(keys)=="w'e't'ni")
                                .put("actualHeadAlone",permits(primary.take(1)))
                                .put("sameHead",head?.w==fixture.w)
                                .put("hasEntry",head?.e!=null)
                                .put("skipSameText",permits(primary.filterNot {it.w==expected}))
                                .put("skipOtherRepairs",permits(primary.filter {it.w==expected || !it.correction}))
                                .put("skipFullEntries",permits(primary.filterNot {it.e!=null && it.n==raw.length}))
                                .put("singleSwap",SpellingAssist.transpositions(raw).singleOrNull {Lexicon.spellingFrequency(it)>0}=="wenti")
                                .put("fixedWord",Lexicon.spellingWordFrequency("wenti","问题")>=49)
                        })
                        .put("rules",Lexicon.fuzzyRules.size).put("preview",swap!=null).put("protected",protected)
                        .put("targetMatched",matched).put("agreesWithFinal",consistent).put("passed",ok))
                }
            }
        } catch(t:Throwable) { error=t.javaClass.simpleName }
        finally {
            SpellingAssist.correctionFlags=flags
            Lexicon.fuzzyRules=fuzzy
            Lexicon.learningEnabled=learning
            runCatching {PinyinEngine.endInput()}
            val settingsOk=Prefs.of(ctx).all==saved
            val userOk=personal==digest("user_lexicon.txt")
            val statsOk=stats==digest("typing-stats.json")
            val ok=error.isEmpty() && rows.length()==182+adjacent.size+4*compound.size && (0 until rows.length()).all {rows.getJSONObject(it).getBoolean("passed")} &&
                settingsOk && userOk && statsOk
            val report=JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("settingsPreserved",settingsOk).put("personalDataPreserved",userOk).put("statsDataPreserved",statsOk)
                .put("cases",rows).put("error",error).put("passed",ok)
            File(ctx.getExternalFilesDir(null),"swap-preview/results.json").apply {
                parentFile?.mkdirs()
                writeText(report.toString(2))
            }
            check(ok){"Inspect detached swap preview report"}
        }
        i.sendStatus(0,Bundle().apply {putString("stream","SWAP PREVIEW CHECKS PASSED\n")})
    }
}
