package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Independent synthetic words. Never open an editor or output personal candidates. */
object SyllableFirstRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean,diagnostic:Boolean) {
        check(Build.MODEL.startsWith("sdk_") || authorized && !diagnostic)
        val ctx=i.targetContext
        val prefs=Prefs.of(ctx).all.toMap()
        val learning=Lexicon.learningEnabled
        val fuzzy=Lexicon.fuzzyRules
        val flags=SpellingAssist.correctionFlags
        fun hashes()=listOf("user_lexicon.txt","typing-stats.json").map {name->
            val f=File(ctx.filesDir,name)
            if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).toList() else null
        }
        val before=hashes()
        val rows=JSONArray()
        var error=""
        try {
            EngineStartup.start(ctx)
            EngineStartup.awaitCandidates(listOf("mno"),false){true}
            check(PinyinEngine.ready && FcitxEngine.ready)
            Lexicon.learningEnabled=false
            val controls=listOf("yin'g","c'hen","yinggai","choufeng","cheng","zhong","fan","xian","yin","che","chenmo","shi","kaoshi","nani","chang","sheng")
            for(raw in listOf("ying","chen")+controls) {
                val target=raw=="ying" || raw=="chen"
                val keys=raw.map(Char::toString)
                for(mask in if(target)listOf(0,3,15) else listOf(15))
                for(abbr in if(target)listOf(true,false) else listOf(true))
                for(profile in if(target)listOf("off","nasal","all","incremental") else listOf("off","all")) {
                    Lexicon.fuzzyRules=when(profile) {
                        "nasal"->setOf("in-ing","en-eng","c-ch")
                        "all","incremental"->Prefs.FUZZY_RULES.map {it.first}.toSet()
                        else->emptySet()
                    }
                    SpellingAssist.correctionFlags=mask
                    PinyinEngine.endInput()
                    val row=JSONObject().put("input",raw).put("mask",mask).put("abbr",abbr).put("profile",profile)
                    fun inspect(stage:String,page:List<Cand>):Boolean {
                        fun exact(c:Cand)=c.n==raw.length && c.py==raw && !c.correction && !c.abbr &&
                            !c.fuzzy && c.w.length==1 && c.w[0] in '一'..'鿿'
                        val prefix=page.takeWhile(::exact).size
                        val info=JSONObject().put("leadingExact",prefix).put("size",page.size)
                        if(Build.MODEL.startsWith("sdk_")) {
                            info.put("head",JSONArray(page.take(8).map {listOf(it.w,it.py,it.n,it.correction,it.abbr)}))
                            info.put("exact",JSONArray(page.filter(::exact).take(8).map {it.w}))
                        }
                        row.put(stage,info)
                        if(target || raw in listOf("xian","cheng","zhong","fan","chang","sheng"))return prefix>=4 && page.take(4).distinctBy{it.w}.size==4
                        if("'" in raw)return page.none {it.py==raw.replace("'","") && it.n==raw.length-1 && !it.correction}
                        val expected=when(raw) {
                            "yinggai"->"应该"
                            "choufeng"->"抽风"
                            "kaoshi"->"考试"
                            "nani"->"那你"
                            else->null
                        }
                        return page.isNotEmpty() && (expected==null || stage!="final" || page.first().w==expected)
                    }
                    if(profile=="incremental")for(n in 1 until keys.size)
                        PinyinEngine.candidatesLive(keys.take(n),abbr,{true}){}
                    var first=false
                    val final=PinyinEngine.candidatesLive(keys,abbr,{true}) {first=inspect("first",it)}
                    val last=inspect("final",final)
                    val expanded=if(abbr)inspect("expanded",PinyinEngine.expandedCandidates(keys){true})else true
                    rows.put(row.put("passed",first && last && expanded))
                }
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+" "+t.stackTrace.take(4).joinToString()}
        finally {
            runCatching {PinyinEngine.endInput()}
            Lexicon.learningEnabled=learning;Lexicon.fuzzyRules=fuzzy;SpellingAssist.correctionFlags=flags
            val after=hashes()
            val ok=error.isEmpty() && prefs==Prefs.of(ctx).all && before==after && rows.length()==80 &&
                (diagnostic || (0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
            val mode=if(diagnostic)"syllable-probe" else "syllable-first"
            File(ctx.getExternalFilesDir(null),mode+"/results.json").apply{parentFile?.mkdirs()}.writeText(
                JSONObject().put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("runToken",token).put("complete",true).put("passed",ok).put("error",error)
                    .put("settingsPreserved",prefs==Prefs.of(ctx).all).put("personalDataPreserved",before[0]==after[0])
                    .put("statsDataPreserved",before[1]==after[1]).put("cases",rows).put("diagnostic",diagnostic).toString(2))
            check(ok){error}
        }
    }
}
