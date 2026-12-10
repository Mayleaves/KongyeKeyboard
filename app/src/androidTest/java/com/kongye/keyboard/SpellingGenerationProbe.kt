package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Collections

/** Test-only stage attribution. Counterfactual pools do not change product decoding. */
object SpellingGenerationProbe {
    fun run(i: Instrumentation, token: String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext
        val saved=Prefs.of(ctx).all.toMap()
        fun hash(name:String):String {
            val f=File(ctx.filesDir,name)
            return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"
        }
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val oldFlags=SpellingAssist.correctionFlags;val oldLow=SpellingAssist.lowFrequencyFallback
        val oldFuzzy=Lexicon.fuzzyRules;val oldLearning=Lexicon.learningEnabled
        val rows=JSONArray();var error=""
        val probes=listOf(listOf("kanjie","连接","lianjie"),listOf("kaoshi","开水","kaishui"),
            listOf("lianje","连接","lianjie"),listOf("kaishiu","开水","kaishui"),
            listOf("lianjie","连接","lianjie"),listOf("kaishui","开水","kaishui"))
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(PinyinEngine.ready&&FcitxEngine.ready)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val matcherClass=Class.forName("com.kongye.keyboard.SpellingAssist\$StrictEdits")
            val constructor=matcherClass.getDeclaredConstructor(String::class.java,Int::class.javaPrimitiveType).apply{isAccessible=true}
            val accepts=matcherClass.getDeclaredMethod("doubleRepair",String::class.java).apply{isAccessible=true}
            fun entries(values:List<String>)=JSONArray().apply{values.forEach{put(JSONObject().put("spelling",it).put("fixedScore",Lexicon.spellingFrequency(it)).put("thinScore",Lexicon.lowFrequencySpellingScore(it)))}}
            for(mask in listOf(0,1,3,8,9,15))for(p in probes) {
                val raw=p[0];val target=p[1];val canonical=p[2]
                SpellingAssist.correctionFlags=mask
                SpellingAssist.lowFrequencyFallback=false;val ordinary=SpellingAssist.repairs(raw)
                SpellingAssist.lowFrequencyFallback=true;val actual=SpellingAssist.repairs(raw)
                val matcher=constructor.newInstance(raw,mask)
                fun eligible(s:String)=accepts.invoke(matcher,s) as Boolean
                val common=ArrayList<String>()
                for(spelling in Lexicon.compoundSpellings(raw.length))if(eligible(spelling))common.add(spelling)
                Collections.sort(common,Comparator{a,b->Lexicon.spellingFrequency(b).compareTo(Lexicon.spellingFrequency(a))})
                val pool=Lexicon.lowFrequencyPool(raw)
                val lower=pool.filter(::eligible).toMutableList()
                Collections.sort(lower,Comparator{a,b->
                    val diff=Lexicon.lowFrequencySpellingScore(b).compareTo(Lexicon.lowFrequencySpellingScore(a))
                    if(diff!=0)diff else a.compareTo(b)
                })
                val supported=ordinary.filter{Lexicon.spellingFrequency(it)>0}
                // Only applicable when the existing exact-spelling guard suppresses common lookup.
                // This simulates removing that guard, not a proposed safe implementation.
                val guardOff=if(Lexicon.spellingFrequency(raw)>0)
                    (supported+common.take(3)+ordinary).distinct().take(12) else ordinary
                val reason=when {
                    raw==canonical -> "correct-input-control"
                    canonical in actual -> "generated"
                    !eligible(canonical) -> "not-a-permitted-two-edit-repair-or-one-edit-control"
                    canonical in common && Lexicon.spellingFrequency(raw)>0 -> "exact-spelling-guard"
                    canonical in lower && minOf(2,12-supported.size)<=lower.indexOf(canonical) -> "low-frequency-slot-cutoff"
                    else -> "other-generation-stage"
                }
                rows.put(JSONObject().put("input",raw).put("target",target).put("canonical",canonical).put("mask",mask)
                    .put("rawFixedScore",Lexicon.spellingFrequency(raw)).put("targetFixedScore",Lexicon.spellingWordFrequency(canonical,target))
                    .put("distance",SpellingAssist.repairDistance(raw,canonical)).put("doubleRepairEligible",eligible(canonical))
                    .put("actualVariants",entries(actual)).put("ordinaryVariants",entries(ordinary)).put("supportedCount",supported.size)
                    .put("lowSlots",minOf(2,12-supported.size)).put("commonEligibleCount",common.size).put("commonTargetRank",common.indexOf(canonical)+1)
                    .put("commonEligibleTop",entries(common.take(12))).put("thinPoolCount",pool.size).put("thinPoolTargetRank",pool.indexOf(canonical)+1)
                    .put("thinEligibleCount",lower.size).put("thinTargetRank",lower.indexOf(canonical)+1).put("thinEligibleTop",entries(lower.take(12)))
                    .put("guardRemovalOnlyVariants",entries(guardOff)).put("guardRemovalWouldGenerateTarget",canonical in guardOff)
                    .put("attribution",reason))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.correctionFlags=oldFlags;SpellingAssist.lowFrequencyFallback=oldLow
            Lexicon.fuzzyRules=oldFuzzy;Lexicon.learningEnabled=oldLearning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"spelling-generation-probe/results.json").apply{parentFile?.mkdirs()}.writeText(
                JSONObject().put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("purpose","Stage attribution only; completion is not target coverage acceptance; guard-off pools are test-only counterfactuals")
                    .put("passed",error.isEmpty()&&rows.length()==36).put("error",error).put("cases",rows)
                    .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==36&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply{putString("stream","SPELLING GENERATION DIAGNOSTIC COMPLETED; NOT A COVERAGE ACCEPTANCE\n")})
    }
}
