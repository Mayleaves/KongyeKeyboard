package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Build
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic decoder snapshots, no editor, learning or system input. */
object NumberSymbolRegression {
    val codes=listOf("yi","er","san","si","wu","liu","qi","ba","jiu","shi")
    val equalsCodes=listOf("dengyu","denghao")
    const val equalsSign="\uFF1D"
    fun pair(index:Int)=listOf((0x2460+index).toChar().toString(),(0x2160+index).toChar().toString())

    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(Build.MODEL.startsWith("sdk_") || authorized)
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
            Lexicon.fuzzyRules=emptySet()
            SpellingAssist.correctionFlags=15
            for((index,raw) in (codes+equalsCodes).withIndex())for(abbr in listOf(true,false)) {
                val keys=raw.map(Char::toString)
                PinyinEngine.endInput()
                var first=emptyList<Cand>()
                val final=PinyinEngine.candidatesLive(keys,abbr,{true}){first=it}
                val pages=linkedMapOf("first" to first,"final" to final)
                if(abbr)pages["expanded"]=PinyinEngine.expandedCandidates(keys){true}
                for((stage,page) in pages) {
                    val original=EnglishInput.recognize(ctx,raw,page)
                    if(raw in equalsCodes) {
                        // Like + and ×, ＝ is already inserted by the decoder's expression path.
                        val at=original.indexOfFirst { it.w==equalsSign }
                        val text=original.indexOfFirst { it.w=="等于" && it.n==raw.length && !it.correction }
                        val emoji=original.indexOfFirst { it.w=="🟰" }
                        val row=JSONObject().put("input",raw).put("abbr",abbr).put("stage",stage)
                            .put("symbol",equalsSign).put("rank",at+1).put("textRank",text+1).put("emojiRank",emoji+1)
                        rows.put(row)
                        check(at in 1..7 && original.count { it.w==equalsSign }==1)
                        if(raw=="dengyu")check(text in 0 until at)
                        check(emoji<0 || emoji>at)
                        val symbol=original[at]
                        check(symbol.n==raw.length && symbol.e==null && symbol.nativeChoice==null &&
                            symbol.py==null && !symbol.correction)
                        check(PinyinExpressions.insert(original,keys).count { it.w==equalsSign }==1)
                        row.put("consumed",symbol.n).put("passed",true)
                        continue
                    }
                    val symbols=pair(index)
                    val placed=PinyinExpressions.withNumberSymbols(raw,original)
                    val at=minOf(4,original.size)
                    val row=JSONObject().put("input",raw).put("abbr",abbr).put("stage",stage)
                        .put("originalSize",original.size).put("symbols",JSONArray(symbols)).put("startRank",at+1)
                    rows.put(row)
                    check(original.isNotEmpty() && original.first()===placed.first())
                    check(placed.subList(at,at+2).map {it.w}==symbols)
                    val retained=placed.filterNot{it.w in symbols}
                    check(retained.size==original.size && retained.indices.all {retained[it]===original[it]})
                    check(placed.subList(at,at+2).all{it.n==raw.length && it.e==null && it.nativeChoice==null && it.py==null && !it.correction})
                    check(PinyinExpressions.withNumberSymbols(raw,placed).map{it.w}==placed.map{it.w})
                    row.put("passed",true)
                }
            }
            val sample=listOf(Cand("原",1,null,0f))
            for(raw in listOf("y","y'i","sh","shiyi","yidian","yi'er","shijian","jiushi","liujiu","nani")) {
                check(PinyinExpressions.withNumberSymbols(raw,sample)===sample)
                rows.put(JSONObject().put("input",raw).put("stage","negative").put("passed",true))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+" "+t.stackTrace.take(4).joinToString()}
        finally {
            runCatching{PinyinEngine.endInput()}
            Lexicon.learningEnabled=learning;Lexicon.fuzzyRules=fuzzy;SpellingAssist.correctionFlags=flags
            val after=hashes()
            val ok=error.isEmpty() && prefs==Prefs.of(ctx).all && before==after && rows.length()==70
            File(ctx.getExternalFilesDir(null),"number-symbols/results.json").apply{parentFile?.mkdirs()}.writeText(
                JSONObject().put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("runToken",token).put("complete",true).put("passed",ok).put("error",error)
                    .put("settingsPreserved",prefs==Prefs.of(ctx).all).put("personalDataPreserved",before[0]==after[0])
                    .put("statsDataPreserved",before[1]==after[1]).put("cases",rows).toString(2))
            check(ok){error}
        }
    }
}
