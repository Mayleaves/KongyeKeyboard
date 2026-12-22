package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Native replay only. Never create an input connection or open the IME. */
object FirstRestoreProbe {
    fun run(i:Instrumentation,token:String,authorized:Boolean,checkpoint:String,mode:String) {
        val burst=mode in setOf("initial-burst","initial-pairs","initial-order")
        check(mode=="first-restore" || mode=="primary-prefix" || burst)
        if(burst)check(!authorized && Build.HARDWARE=="ranchu" && Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext
        check(Build.HARDWARE=="ranchu" || authorized && checkpoint.matches(Regex("[a-f0-9]{32}")) &&
            File(ctx.filesDir,"qa-phone-checkpoint-$checkpoint.bin").isFile)
        val prefs=Prefs.of(ctx).all.toMap()
        val learning=Lexicon.learningEnabled
        val fuzzy=Lexicon.fuzzyRules
        val flags=SpellingAssist.correctionFlags
        fun digest(name:String):List<Byte>? {
            val file=File(ctx.filesDir,name)
            return if(file.exists())MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toList() else null
        }
        val user=digest("user_lexicon.txt")
        val stats=digest("typing-stats.json")
        val result=JSONObject().put("runToken",token)
            .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
        var error=""
        try {
            EngineStartup.start(ctx)
            EngineStartup.awaitCandidates(listOf("mno"),false){true}
            PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready && FcitxEngine.ready && FcitxEngine.nativeBatchEnabled)
            Lexicon.learningEnabled=false
            SpellingAssist.configure(ctx)
            Lexicon.fuzzyRules=Prefs.fuzzy(ctx)
            result.put("correctionFlags",SpellingAssist.correctionFlags).put("fuzzyCount",Lexicon.fuzzyRules.size)
            if(burst)InitialBurstProbe.run(result,mode)
            else if(mode=="primary-prefix")comparePrefixes(result)
            else KeyboardResponseProbe.compareFirstRestore(result,i,authorized,checkpoint)
        } catch(t:Throwable) {
            error=t.javaClass.simpleName
        } finally {
            runCatching {PinyinEngine.endInput()}
            Lexicon.learningEnabled=learning
            SpellingAssist.correctionFlags=flags
            Lexicon.fuzzyRules=fuzzy
            val samePrefs=Prefs.of(ctx).all==prefs
            val sameUser=digest("user_lexicon.txt")==user
            val sameStats=digest("typing-stats.json")==stats
            val passed=error.isEmpty() && samePrefs && sameUser && sameStats
            result.put("complete",true).put("error",error).put("passed",passed)
                .put("settingsPreserved",samePrefs).put("personalDataPreserved",sameUser)
                .put("statsDataPreserved",sameStats)
            File(ctx.getExternalFilesDir(null),"$mode/results.json").apply {
                parentFile?.mkdirs()
                writeText(result.toString(2))
            }
            check(passed){"Inspect $mode results"}
        }
    }

    private fun comparePrefixes(result:JSONObject) {
        val saved=FcitxEngine.batchPrimaryPrefix
        val rows=org.json.JSONArray()
        result.put("cases",rows)
        // Keep both pages in memory only. Never export device words.
        fun signature(page:List<Cand>)=page.map {c->
            listOf(c.w,c.py,c.n,c.correction,c.fuzzy,c.abbr,c.inputDisplay,
                c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source)
        }
        fun stage(raw:String,on:Boolean,from:String,details:JSONObject):List<Cand> {
            FcitxEngine.batchPrimaryPrefix=on
            PinyinEngine.endInput()
            if(from.isNotEmpty())FcitxEngine.candidatesLive(from.map(Char::toString),{true}){}
            val keys=raw.map(Char::toString)
            val before=FcitxEngine.batchCounters()
            var page=emptyList<Cand>()
            val start=System.nanoTime()
            try {
                PinyinEngine.candidatesLive(keys,true,{true}) {
                    val elapsed=System.nanoTime()-start
                    page=it
                    details.put("ms",elapsed/1e6)
                    throw java.util.concurrent.CancellationException()
                }
            }catch(_:java.util.concurrent.CancellationException){check(page.isNotEmpty())}
            val after=FcitxEngine.batchCounters()
            details.put("hits",after[1]-before[1]).put("letters",after[2]-before[2])
            check(after[5]==before[5])
            return page
        }
        try {
            val cases=listOf("shuj","wenjiann","shu'ju","tian'qi","zhang'dan","xi'an","ni'hao","laos",
                "yinw","jintianw","xian'","cp","sj","shyju","tingbuchulai","jitnian").map {it to ""}+
                listOf("zhang'dan" to "zh","wenjiann" to "wen","shu'ju" to "shu","jintianw" to "jintian")
            repeat(4) { round->
                for((raw,from) in cases) {
                    val row=JSONObject().put("input",raw).put("from",from).put("round",round)
                    rows.put(row)
                    val order=if(round%2==0)listOf(false,true) else listOf(true,false)
                    val pages=order.map {on->
                        val details=JSONObject()
                        row.put(if(on)"on" else "off",details)
                        signature(stage(raw,on,from,details))
                    }
                    val same=pages.first()==pages.last()
                    row.put("sameFirst",same)
                    if(round==0) {
                        val finalPages=order.map {on->
                            FcitxEngine.batchPrimaryPrefix=on
                            PinyinEngine.endInput()
                            if(from.isNotEmpty())FcitxEngine.candidatesLive(from.map(Char::toString),{true}){}
                            signature(PinyinEngine.candidatesLive(raw.map(Char::toString),true,{true}){})
                        }
                        row.put("sameFinal",finalPages.first()==finalPages.last())
                    }
                }
            }
            check((0 until rows.length()).all {index->
                val row=rows.getJSONObject(index)
                row.getBoolean("sameFirst") && (row.getInt("round")!=0 || row.getBoolean("sameFinal"))
            })
        }finally{FcitxEngine.batchPrimaryPrefix=saved}
    }
}
