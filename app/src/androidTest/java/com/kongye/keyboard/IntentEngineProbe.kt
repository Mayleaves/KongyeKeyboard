package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Build
import org.fcitx.fcitx5.android.core.Fcitx
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Engine only. Never send events to an editor, open an IME window or dump candidate text. */
object IntentEngineProbe {
    // Only characters already present in the synthetic emulator's qun pages.
    private const val known = "群裙逡夋羣囷麇麕踆䭽帬輑峮裠箘宭歏㿏䊎㪊㟒"

    private fun signature(words:List<String>) = words.take(12).joinToString("") {
        if (it.length==1 && it[0] in known) it else "?"
    }

    fun run(i:Instrumentation,token:String,authorized:Boolean,checkpoint:String) {
        val ctx=i.targetContext
        check(Build.MODEL.startsWith("sdk_") || authorized && checkpoint.matches(Regex("[a-f0-9]{32}")) &&
            File(ctx.filesDir,"qa-phone-checkpoint-$checkpoint.bin").isFile)
        val prefs=Prefs.of(ctx).all.toMap()
        val learning=Lexicon.learningEnabled
        val fuzzy=Lexicon.fuzzyRules
        val flags=SpellingAssist.correctionFlags
        fun hashes()=listOf("user_lexicon.txt","typing-stats.json").map {
            val f=File(ctx.filesDir,it)
            if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).toList() else null
        }
        val before=hashes()
        val rows=JSONArray()
        val repeats=JSONArray()
        var error=""
        try {
            val lines=i.context.assets.open("touch-intents.txt").bufferedReader().use {it.readLines()}
            check(lines.size==24)
            EngineStartup.start(ctx)
            EngineStartup.awaitCandidates(listOf("mno"),false){true}
            check(PinyinEngine.ready && FcitxEngine.ready)
            Lexicon.learningEnabled=false
            SpellingAssist.configure(ctx)
            val configured=SpellingAssist.correctionFlags
            val rules=Prefs.fuzzy(ctx)
            val masks=listOf(15,14,0)
            // Factor configured correction and fuzzy rules independently.
            for(profile in listOf(15,7,-15,-1)) {
                Lexicon.fuzzyRules=if(profile<0)rules else emptySet()
                SpellingAssist.correctionFlags=when(profile){-1->configured;-15->15;else->profile}
                for(line in lines) {
                    val parts=line.split(" ")
                    val raw=parts[1]
                    check(parts.size==7 && !Lexicon.learningEnabled)
                    PinyinEngine.endInput()
                    fun ranks(page:List<Cand>):JSONArray {
                        check(page.isNotEmpty())
                        val result=JSONArray()
                        for(j in listOf(1,3,5)) {
                            result.put(page.indexOfFirst { c -> c.w==parts[j+1] && c.n==raw.length &&
                                c.py?.replace(" ","")?.replace("'","")==parts[j] }+1)
                        }
                        return result
                    }
                    var first:JSONArray?=null
                    val page=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{true}) {first=ranks(it)}
                    rows.put(JSONObject().put("raw",raw).put("profile",profile).put("mask",SpellingAssist.correctionFlags)
                        .put("fuzzyCount",Lexicon.fuzzyRules.size).put("first",checkNotNull(first)).put("final",ranks(page)))
                }
            }
            Lexicon.fuzzyRules=emptySet()
            // Six orders cover each mask equally at each position. Alternate the extra native read.
            var order=0
            for(a in masks)for(b in masks)if(a!=b) {
                val sequence=listOf(a,b,29-a-b)
                for(step in 0..3) {
                    val variant=step xor (order%4)
                    val incremental=variant and 2!=0
                    val observe=variant and 1!=0
                    for(mask in sequence) {
                        PinyinEngine.endInput()
                        SpellingAssist.correctionFlags=mask
                        if(incremental)for(prefix in listOf("q","qu"))
                            PinyinEngine.candidatesLive(prefix.map(Char::toString),true,{true}){}
                        val trial=JSONObject().put("order",order).put("mask",mask)
                            .put("incremental",incremental).put("observe",observe)
                        var nativeWords=emptyList<String>()
                        val page=PinyinEngine.candidatesLive(listOf("q","u","n"),true,{true}) { primary ->
                            if(observe) {
                                check(Fcitx.preedit.replace(" ","").replace("'","")=="qun")
                                nativeWords=Fcitx.getFcitxCandidates(0,48).orEmpty().map{it.text}
                                trial.put("native",signature(nativeWords))
                                trial.put("nativeKnown",signature(nativeWords.filter {it.length==1 && it[0] in known}))
                            }
                            trial.put("first",signature(primary.map{it.w}))
                        }
                        trial.put("final",signature(page.map{it.w}))
                        if(observe)trial.put("nativeRanks",JSONArray(page.take(12).map {nativeWords.indexOf(it.w)+1}))
                        trial.put("wholeReading",page.take(12).all{it.n==3 && it.py=="qun" && !it.correction && !it.abbr && !it.fuzzy})
                        repeats.put(trial)
                        check(trial.getString("first").length==12 && trial.getString("final").length==12 &&
                            (!observe || trial.getString("native").length==12) && !Lexicon.learningEnabled)
                    }
                }
                order++
            }
        } catch(t:Throwable) {
            error=t.javaClass.simpleName+" "+t.stackTrace.take(4).joinToString()
        } finally {
            runCatching {PinyinEngine.endInput()}
            Lexicon.learningEnabled=learning
            Lexicon.fuzzyRules=fuzzy
            SpellingAssist.correctionFlags=flags
            val after=hashes()
            val ok=error.isEmpty() && prefs==Prefs.of(ctx).all && before==after && rows.length()==96 && repeats.length()==72
            File(ctx.getExternalFilesDir(null),"intent-engine/results.json").apply{parentFile?.mkdirs()}.writeText(
                JSONObject().put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("runToken",token).put("complete",true).put("passed",ok).put("error",error)
                    .put("settingsPreserved",prefs==Prefs.of(ctx).all).put("personalDataPreserved",before[0]==after[0])
                    .put("statsDataPreserved",before[1]==after[1]).put("cases",rows).put("qun",repeats).toString(2))
            check(ok){error}
        }
    }
}
