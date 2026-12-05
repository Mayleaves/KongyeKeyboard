package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Fresh-process production startup, plus a separate native-failure fallback check. */
object StartupReadinessRegression {
    fun run(i:Instrumentation,token:String,fallback:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val personal=hash();val rows=JSONArray();var failure=""
        val pool=Executors.newFixedThreadPool(3)
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val corrector=Lexicon::class.java.getDeclaredField("corrector").apply {isAccessible=true}
        val mode=if(fallback)"startup-fallback" else "startup-readiness"
        val output=JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
            .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT).put("cases",rows)
        val start=SystemClock.elapsedRealtime()
        try {
            check(!Lexicon.ready && !FcitxEngine.ready && !PinyinEngine.ready){"Requires a fresh process with no live IME"}
            prefs.edit().putBoolean(Prefs.LEARN,false).commit()
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet();SpellingAssist.correctionFlags=0
            if(fallback) {
                Lexicon.load(ctx,deferCorrections=true)
                output.put("lexiconReadyMs",SystemClock.elapsedRealtime()-start)
                check(corrector.get(Lexicon)==null)
                val words=Lexicon.candidates("nihai")
                check(words.first().w=="你还" && words.any {it.w=="你好"&&it.fix})
                check(corrector.get(Lexicon)!=null){"Portable fallback correction disappeared"}
                rows.put(JSONObject().put("kind","lazy-fallback-correction").put("passed",true))
            } else {
                val callbacks=CountDownLatch(2)
                EngineStartup.start(ctx){callbacks.countDown()}
                EngineStartup.start(ctx){callbacks.countDown()}
                val cancelAt=SystemClock.elapsedRealtime()
                var cancelled=false
                try {PinyinEngine.candidatesLive("nihao".map(Char::toString),true,{false}){error("Cancelled query published candidates")}}
                catch(_:CancellationException){cancelled=true}
                check(cancelled && SystemClock.elapsedRealtime()-cancelAt<500)
                rows.put(JSONObject().put("kind","cancel-during-startup").put("passed",true))
                val future=pool.submit<JSONObject> {
                    var primaryNative=false;var firstAt=0L
                    val keys="chufanglidexiangliaoyongwanle".map(Char::toString)
                    val words=PinyinEngine.candidatesLive(keys,true,{SystemClock.elapsedRealtime()-start<30000}) {batch->
                        check(FcitxEngine.ready)
                        primaryNative=batch.any {it.nativeChoice?.schema=="fcitx/pinyin"}
                        firstAt=SystemClock.elapsedRealtime()-start
                    }
                    check(primaryNative && words.isNotEmpty() && words.all {it.n in 1..keys.size})
                    JSONObject().put("kind","initial-query-native-source").put("firstBatchFromStartMs",firstAt)
                        .put("first",words.first().w).put("passed",true)
                }
                val grouped=pool.submit<JSONObject> {
                    val keys=listOf("mno","ghi","ghi","abc","mno")
                    val words=PinyinEngine.candidatesLive(keys,true,{SystemClock.elapsedRealtime()-start<30000}){}
                    check(PinyinEngine.ready && words.any {it.w=="你好" && it.n==keys.size})
                    JSONObject().put("kind","nine-key-waits-for-rime").put("passed",true)
                }
                rows.put(future.get(30,TimeUnit.SECONDS));rows.put(grouped.get(30,TimeUnit.SECONDS))
                check(callbacks.await(30,TimeUnit.SECONDS))
                check(PinyinEngine.ready && FcitxEngine.ready && corrector.get(Lexicon)==null)
                output.put("readyObservedMs",SystemClock.elapsedRealtime()-start).put("unusedCorrectionIndexBuilt",false)
                for(raw in listOf("n","ni","nih","nihao")) {
                    val words=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{true}){}
                    check(words.isNotEmpty()&&words.all {it.n in 1..raw.length})
                }
                val fourteen=listOf("bn","ui","gh","as","op")
                check(PinyinEngine.candidatesLive(fourteen,true,{true}){}.any {it.w=="你好"&&it.n==5})
                check(PinyinEngine.candidatesLive("nihao".map(Char::toString),false,{true}){}.any {it.w=="你好"&&it.n==5})
                rows.put(JSONObject().put("kind","prefix-fourteen-key-and-abbreviation-off").put("passed",true))
            }
        } catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message}
        finally {
            pool.shutdownNow()
            // Initialization must finish before restoring its captured settings.
            if(!fallback)runCatching {EngineStartup.awaitCandidates(listOf("mno"),false){true}}
            val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()
            SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning
            output.put("complete",true).put("passed",failure.isEmpty()).put("error",failure)
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash()==personal)
            File(ctx.getExternalFilesDir(null),"$mode/results.json").apply {parentFile?.mkdirs()}.writeText(output.toString(2))
        }
        check(failure.isEmpty()&&prefs.all==saved&&hash()==personal){failure}
        i.sendStatus(0,Bundle().apply {putString("stream","$mode PASSED; startup source, cancellation or portable fallback verified; data restored\n")})
    }
}
