package com.kongye.keyboard

import android.app.Instrumentation
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Test APK only. Read the packaged, sorted TSV directly, without building a
 * second asset or allocating strings for its records. The parity probe checks
 * the order and contents independently before any benchmark is accepted. */
private class SortedEnglishBytes(ctx:Context, private val common:List<String>, private val names:Set<String>) {
    private val bytes=ctx.assets.open("glide-english.tsv").use { it.readBytes() }
    val size get()=bytes.size

    operator fun contains(raw:String):Boolean {
        if(raw.length !in 1..32 || raw.any { it !in 'a'..'z' })return false
        if(raw in names || raw in common)return true
        var low=0
        var high=bytes.size
        while(low<high) {
            // Both bounds always point at a record boundary, including EOF.
            var start=(low+high) ushr 1
            while(start>low && bytes[start-1].toInt()!=10)start--
            var p=start
            while(p<high && p-start<raw.length && bytes[p].toInt()==raw[p-start].code)p++
            val end=p==high || bytes[p].toInt()==9 || bytes[p].toInt()==10 || bytes[p].toInt()==13
            if(p-start==raw.length && end)return true
            if(end || (p-start<raw.length && bytes[p].toInt()<raw[p-start].code)) {
                while(p<high && bytes[p].toInt()!=10)p++
                low=minOf(p+1,high)
            } else high=start
        }
        return false
    }
}

/** Fresh instrumentation process per arm. Never assign a test index to EnglishInput. */
object ExactLookupProbe {
    private const val ASSET_BYTES=237419
    private const val OPS=128
    private val probes=arrayOf("sj","yw","fan","man","can","github","chatgpt","zzzzzzzzz")

    private class Lookup(val ctx:Context,val compact:Boolean) {
        private val vocabulary=EnglishInput::class.java.getDeclaredField("vocabulary").apply {isAccessible=true}
        @Suppress("UNCHECKED_CAST")
        fun full()=vocabulary.get(null) as Map<String,List<String>>
        @Suppress("UNCHECKED_CAST")
        private val common=EnglishInput::class.java.getDeclaredField("common").apply {isAccessible=true}
            .get(null) as List<String>
        @Suppress("UNCHECKED_CAST")
        private val brands=(EnglishInput::class.java.getDeclaredField("names").apply {isAccessible=true}
            .get(null) as Map<String,String>).keys
        private var bytes:SortedEnglishBytes?=null
        private var table:Map<String,List<String>>?=null
        val retained get()=bytes?.size ?: 0

        fun first(raw:String):Boolean {
            if(compact)bytes=SortedEnglishBytes(ctx,common,brands)
            else {
                EnglishInput.load(ctx)
                table=full()
            }
            return contains(raw)
        }
        fun contains(raw:String):Boolean {
            val index=bytes
            return if(index!=null)raw in index else raw in checkNotNull(table)[raw.take(1)].orEmpty()
        }
        fun prefix():List<String> {
            val result=EnglishInput.candidates(ctx,"git",checkCorrection=false)
            bytes=null
            return result.map { it.w }
        }
    }

    // GC and process-wide observations stay in separate, untimed runs.
    private fun snapshot(stage:String):JSONObject {
        Runtime.getRuntime().gc()
        System.runFinalization()
        Runtime.getRuntime().gc()
        val runtime=Runtime.getRuntime()
        val used=runtime.totalMemory()-runtime.freeMemory()
        return JSONObject().put("stage",stage).put("javaBytes",used)
            .put("nativeBytes",Debug.getNativeHeapAllocatedSize()).put("pssKb",Debug.getPss())
    }

    private fun measure(ctx:Context,mode:String,entry:Long,processLag:Long):JSONObject {
        val arm=mode.split('-')[1]
        val seed=mode.substringAfterLast('-')
        val memory=seed=="memory"
        val key=if(memory)"sj" else seed
        val lookup=Lookup(ctx,arm=="bytes")
        check(lookup.full().isEmpty())
        val samples=JSONArray()
        if(memory)samples.put(snapshot("before"))

        val firstStart=System.nanoTime()
        val firstCpu=Debug.threadCpuTimeNanos()
        val hit=lookup.first(key)
        val firstCpuNs=Debug.threadCpuTimeNanos()-firstCpu
        val firstNs=System.nanoTime()-firstStart
        val retained=lookup.retained
        val fullFirst=lookup.full().isNotEmpty()
        check(hit==(key=="fan" || key=="github") && fullFirst==(arm=="table"))
        check(retained==if(arm=="bytes")ASSET_BYTES else 0)
        if(memory)samples.put(snapshot("exact"))

        val rounds=LongArray(7)
        var hits=0
        if(!memory)for(i in rounds.indices) {
            var count=0
            val start=System.nanoTime()
            for(n in 0 until OPS)if(lookup.contains(probes[n%probes.size]))count++
            rounds[i]=System.nanoTime()-start
            check(count==80)
            hits=count
        }

        val laterStart=System.nanoTime()
        val laterCpu=Debug.threadCpuTimeNanos()
        val prefix=lookup.prefix()
        val laterCpuNs=Debug.threadCpuTimeNanos()-laterCpu
        val laterNs=System.nanoTime()-laterStart
        check(prefix.first()=="git" && "github" in prefix)
        check(lookup.full().isNotEmpty() && lookup.retained==0)
        if(memory)samples.put(snapshot("english"))
        val row=JSONObject().put("arm",arm).put("seed",seed).put("cold",true)
            .put("fullAfterFirst",fullFirst).put("fullAtEnd",true)
            .put("bytesAfterFirst",retained).put("bytesAtEnd",lookup.retained)
            .put("tableWords",lookup.full().values.sumOf {it.size}).put("assetBytes",ASSET_BYTES)
            .put("firstHit",hit).put("prefix",JSONArray(prefix))
            .put("recognition",V3Prefs.enabled(ctx,V3Prefs.RECOGNIZE_ENGLISH))
            .put("mixed",V3Prefs.enabled(ctx,V3Prefs.MIXED))
            .put("correction",V3Prefs.enabled(ctx,V3Prefs.EN_CORRECT))
        if(memory)row.put("memory",samples)
        else row.put("processToEntryNs",processLag).put("entryToReadyNs",firstStart-entry)
            .put("firstNs",firstNs).put("firstCpuNs",firstCpuNs).put("laterNs",laterNs)
            .put("laterCpuNs",laterCpuNs).put("warmNs",JSONArray(rounds.toList()))
            .put("warmOps",OPS).put("warmHits",hits)
        return row.put("passed",true)
    }

    fun run(i:Instrumentation,token:String,mode:String) {
        val entry=System.nanoTime()
        val lag=SystemClock.elapsedRealtimeNanos()-Process.getStartElapsedRealtime()*1_000_000L
        check(Build.MODEL.startsWith("sdk_") && Build.HARDWARE=="ranchu")
        val shared=mode.startsWith("lex-shared-")
        val verify=mode=="lex-verify" || mode=="lex-shared-verify"
        check(verify || mode.matches(Regex("lex-(table|bytes)-(sj|yw|fan|github|memory)")) ||
            mode.matches(Regex("lex-shared-(table|index)-(sj|yw|fan|github|git|helo|memory)")))
        val ctx=i.targetContext
        val prefs=Prefs.of(ctx)
        val saved=prefs.all.toMap()
        fun hash(name:String):List<Byte>? {
            val f=File(ctx.filesDir,name)
            return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).toList() else null
        }
        val words=hash("user_lexicon.txt")
        val stats=hash("typing-stats.json")
        val rows=JSONArray()
        var error=""
        var passed=false
        try {
            check(prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.STATS_ENABLED,false)
                .putBoolean(Prefs.VAULT,false).putBoolean(Prefs.ABBR,true).putBoolean(Prefs.ZH,true)
                .putBoolean(V3Prefs.MIXED,verify).putBoolean(V3Prefs.EN_CORRECT,true)
                .putBoolean(V3Prefs.RECOGNIZE_ENGLISH,true).apply {
                    if(verify)putBoolean(V3Prefs.CORRECTION_ENABLED,true).putBoolean(V3Prefs.CORRECT_NEAR,true)
                        .putBoolean(V3Prefs.CORRECT_SWAP,true).putBoolean(V3Prefs.CORRECT_EXTRA,true)
                        .putBoolean(V3Prefs.CORRECT_MISSING,true).putBoolean(V3Prefs.FUZZY_ENABLED,false)
                }.commit())
            if(verify) {
                val index=if(shared)null else Lookup(ctx,true)
                if(index!=null)check(!index.first("sj") && index.retained==ASSET_BYTES)
                Lexicon.load(ctx)
                PinyinEngine.initialize(ctx)
                Lexicon.learningEnabled=false
                Lexicon.fuzzyRules=emptySet()
                SpellingAssist.configure(ctx)
                EnglishInput.load(ctx)
                rows.put(if (index==null) UnifiedEnglishProbe.verify(ctx) else ExactLookupParity.verify(ctx,index::contains))
            } else {
                // No editor, UI, or injected keys. The lookup benchmark runs
                // on the main thread, as in the Chinese candidate apply path.
                var failed:Throwable?=null
                i.runOnMainSync {
                    try {rows.put(if(shared)UnifiedEnglishProbe.measure(ctx,mode,entry,lag) else measure(ctx,mode,entry,lag))} catch(t:Throwable){failed=t}
                }
                failed?.let {throw it}
            }
        } catch(t:Throwable) {
            error=t.javaClass.simpleName+": "+t.message+" at "+t.stackTrace.take(3).joinToString()
        } finally {
            val edit=prefs.edit().clear()
            for((k,v) in saved)when(v) {
                is String->edit.putString(k,v)
                is Boolean->edit.putBoolean(k,v)
                is Int->edit.putInt(k,v)
                is Long->edit.putLong(k,v)
                is Float->edit.putFloat(k,v)
                is Set<*> -> @Suppress("UNCHECKED_CAST") edit.putStringSet(k,v as Set<String>)
            }
            val restored=edit.commit() && prefs.all==saved
            val personal=words==hash("user_lexicon.txt")
            val kept=stats==hash("typing-stats.json")
            passed=restored && personal && kept && error.isEmpty() && rows.length()==1 &&
                rows.getJSONObject(0).optBoolean("passed")
            val result=JSONObject().put("mode",mode).put("pid",Process.myPid()).put("runToken",token)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("complete",true).put("passed",passed).put("cases",rows).put("error",error)
                .put("settingsPreserved",restored).put("personalDataPreserved",personal).put("statsDataPreserved",kept)
            File(ctx.getExternalFilesDir(null),mode).apply {mkdirs()}.resolve("results.json").writeText(result.toString(2))
        }
        check(passed){error.ifEmpty {"Lookup validation or restore failed"}}
    }
}
