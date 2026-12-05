package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** Prefix edits must produce the same candidates as a fresh native context. */
object NativePrefixRegression {
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext;val prefs=Prefs.of(ctx).all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val personal=hash();val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();var failure=""
        fun fingerprint(words:List<Cand>)=words.map {listOf(it.w,it.n,it.py,it.correction)}
        fun query(raw:String,current:()->Boolean = {true})=FcitxEngine.primaryCandidates(raw.map(Char::toString),current)
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
            check(FcitxEngine.ready)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val pairs=listOf("nihao" to "nihai","zhongguo" to "zhongguou","xi'an" to "xi'ang",
                "nvhai" to "nvhan","zhongguoren" to "zhongguo","zhongguo" to "nihao",
                "jintiandehuiyiyijingjieshule" to "jintiandehuiyiyijingjieshuli")
            for(mask in listOf(0,15))for((from,to) in pairs) {
                SpellingAssist.correctionFlags=mask
                FcitxEngine.clear();val expected=fingerprint(query(to))
                FcitxEngine.clear();query(from);val actual=fingerprint(query(to))
                check(actual==expected){"Candidate drift after prefix edit: $from -> $to, mask=$mask"}
                rows.put(JSONObject().put("from",from).put("to",to).put("flags",mask).put("candidates",actual.size).put("passed",true))
            }
            SpellingAssist.correctionFlags=0
            FcitxEngine.clear();val expected=fingerprint(query("jintiandehuiyiyijingjieshuli"))
            query("jintiandehuiyiyijingjieshule")
            var checks=0;var cancelled=false
            try {query("jintiandehuiyiyijingjieshuli"){++checks<3}}catch(_:CancellationException){cancelled=true}
            check(cancelled&&fingerprint(query("jintiandehuiyiyijingjieshuli"))==expected)
            rows.put(JSONObject().put("kind","cancel-in-prefix-edit").put("passed",true))
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning
            FcitxEngine.clear()
            File(ctx.getExternalFilesDir(null),"native-prefix/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("passed",failure.isEmpty()&&rows.length()==15).put("error",failure).put("cases",rows)
                .put("settingsPreserved",Prefs.of(ctx).all==prefs).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(failure.isEmpty()&&rows.length()==15&&Prefs.of(ctx).all==prefs&&hash()==personal){failure}
        i.sendStatus(0,Bundle().apply {putString("stream","NATIVE PREFIX PASSED: 14 fresh-context comparisons and cancellation recovery; data restored\n")})
    }
}
