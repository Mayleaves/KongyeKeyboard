package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Independent synthetic words. Never open an editor or output personal candidates. */
object PhraseCoverageProbe {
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
            val parts=listOf("wu","tang","ke","le")
            val spellings=(0..15).map {mask->parts.mapIndexed {i,s->if(mask and (1 shl i)==0)s.take(1) else s}.joinToString("")}
            val valid=spellings+listOf("w't'k'l","wu'tang'k'l","wu'tang'ke'le","wutang'kl")
            val controls=listOf("wu","wt","wtk","wutang","kele","kekoukele","baishikele","wenti","wentikaolv","wutangkuaile","wtklm","wutangkelea","w'utangkl","wuta'ngkl","wutang'k'l'","kaoshi")
            val noAbbr=listOf("wtkl","wutangkl","wutangkele","wu'tang'ke'le")
            for(abbr in listOf(true,false))
            for(raw in if(abbr)valid+controls else noAbbr) {
                val letters=raw.replace("'","")
                val abbreviated=letters!="wutangkele"
                val target=raw in valid && (abbr || !abbreviated)
                val keys=raw.map(Char::toString)
                for(mask in if(raw in valid)listOf(0,15) else listOf(15))
                for(profile in listOf("off","all")) {
                    Lexicon.fuzzyRules=if(profile=="all")Prefs.FUZZY_RULES.map {it.first}.toSet() else emptySet()
                    SpellingAssist.correctionFlags=mask
                    PinyinEngine.endInput()
                    val row=JSONObject().put("input",raw).put("mask",mask).put("abbr",abbr).put("profile",profile).put("target",target)
                    fun inspect(stage:String,page:List<Cand>):Boolean {
                        val at=page.indexOfFirst {it.w=="无糖可乐"}
                        val c=page.getOrNull(at)
                        val info=JSONObject().put("rank",at+1).put("size",page.size)
                        if(Build.MODEL.startsWith("sdk_"))
                            info.put("head",JSONArray(page.take(6).map {listOf(it.w,it.py,it.n,it.correction,it.abbr)}))
                        if(c!=null)info.put("entryBacked",c.e!=null).put("reading",c.py).put("consumed",c.n)
                            .put("abbreviated",c.abbr).put("correction",c.correction)
                        row.put(stage,info)
                        if(!target)return page.isNotEmpty() && page.none {it.w=="无糖可乐" && it.e!=null && !it.correction && it.n==letters.length}
                        val limit=if(letters=="wtkl" || letters=="wutangkl" || !abbreviated)1 else 3
                        return at in 0 until limit && c!=null && c.n==letters.length && c.py=="wu tang ke le" &&
                            !c.correction && !c.fuzzy && c.abbr==abbreviated && page.count{it.w==c.w}==1
                    }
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
            val ok=error.isEmpty() && prefs==Prefs.of(ctx).all && before==after && rows.length()==128 &&
                (diagnostic || (0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
            val mode=if(diagnostic)"phrase-coverage-probe" else "phrase-coverage"
            File(ctx.getExternalFilesDir(null),mode+"/results.json").apply{parentFile?.mkdirs()}.writeText(
                JSONObject().put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("runToken",token).put("complete",true).put("passed",ok).put("error",error)
                    .put("settingsPreserved",prefs==Prefs.of(ctx).all).put("personalDataPreserved",before[0]==after[0])
                    .put("statsDataPreserved",before[1]==after[1]).put("cases",rows).put("diagnostic",diagnostic).toString(2))
            check(ok){error}
        }
    }
}
