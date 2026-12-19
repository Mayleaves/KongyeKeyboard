package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Independent synthetic words. Never open an editor or output personal candidates. */
object ShortExactProbe {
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
            val controls=listOf("nanian","nanin","nanijiu","na","nan","nan'i","n'ani","na'n'i","na'ni'","nihao","nali","nawo","nata","name","kaoshi","kanjie","byui","tingbuchulai","tingbuchuali")
            for(raw in listOf("nani","na'ni")+controls) {
                val target=raw=="nani" || raw=="na'ni"
                val keys=raw.map(Char::toString)
                for(mask in if(target)listOf(0,3,15) else listOf(15))
                for(abbr in if(target)listOf(true,false) else listOf(true))
                for(profile in if(target)listOf("off","vu","nl","all","incremental") else listOf("off","nl")) {
                    Lexicon.fuzzyRules=when(profile) {
                        "vu"->setOf(Prefs.FUZZY_V_U)
                        "nl"->setOf("n-l")
                        "all","incremental"->Prefs.FUZZY_RULES.map {it.first}.toSet()
                        else->emptySet()
                    }
                    SpellingAssist.correctionFlags=mask
                    PinyinEngine.endInput()
                    val row=JSONObject().put("input",raw).put("mask",mask).put("abbr",abbr).put("profile",profile)
                    fun inspect(stage:String,page:List<Cand>):Boolean {
                        val at=page.indexOfFirst {it.w=="那你"}
                        val c=page.getOrNull(at)
                        val info=JSONObject().put("rank",at+1).put("size",page.size)
                        if(Build.MODEL.startsWith("sdk_")) {
                            info.put("head",JSONArray(page.take(7).map {listOf(it.w,it.py,it.n,it.correction,it.abbr)}))
                            info.put("completeWords",JSONArray(page.filter{it.n==raw.count {ch->ch.toString()!="'"}}.map {it.w}))
                        }
                        else info.put("firstMatches",at==0)
                        if(c!=null)info.put("entryBacked",c.e!=null).put("reading",c.py).put("consumed",c.n).put("correction",c.correction)
                        row.put(stage,info)
                        if(target && abbr && "n-l" in Lexicon.fuzzyRules && page.none{it.w=="纳尼"})return false
                        val expected=when(raw) {
                            "nanian"->"那年"
                            "nanin"->"那您"
                            "nanijiu"->"那你就"
                            "nali"->"哪里"
                            "kaoshi"->"考试"
                            "nihao"->"你好"
                            else->null
                        }
                        if(expected!=null && stage=="final" && page.firstOrNull()?.w!=expected)return false
                        return if(target)at==0 && c!=null && c.n==4 && c.py=="na ni" && !c.correction && !c.fuzzy && !c.abbr && page.count{it.w=="那你"}==1
                        else if(raw.replace("'","")=="nani")page.none{it.w=="那你"&&it.e!=null&&!it.correction} else page.isNotEmpty()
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
            val ok=error.isEmpty() && prefs==Prefs.of(ctx).all && before==after && rows.length()==98 &&
                (diagnostic || (0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
            val mode=if(diagnostic)"short-exact-probe" else "short-exact"
            File(ctx.getExternalFilesDir(null),mode+"/results.json").apply{parentFile?.mkdirs()}.writeText(
                JSONObject().put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("runToken",token).put("complete",true).put("passed",ok).put("error",error)
                    .put("settingsPreserved",prefs==Prefs.of(ctx).all).put("personalDataPreserved",before[0]==after[0])
                    .put("statsDataPreserved",before[1]==after[1]).put("cases",rows).put("diagnostic",diagnostic).toString(2))
            check(ok){error}
        }
    }
}
