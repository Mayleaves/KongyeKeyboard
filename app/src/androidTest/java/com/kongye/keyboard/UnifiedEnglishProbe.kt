package com.kongye.keyboard

import android.content.Context
import android.os.Debug
import org.json.JSONArray
import org.json.JSONObject

/** Both arms use the installed APK and start without an English vocabulary.
 * The test never writes to EnglishInput. Cold performance is measured in fresh
 * instrumentation processes, separately from parity and heap observations. */
internal object UnifiedEnglishProbe {
    private val keys = listOf("sj","yw","fan","man","can","github","chatgpt","zzzzzzzzz")
    private const val OPS = 128
    private const val REPEATS = 4
    private const val ROUNDS = 7

    @Suppress("UNCHECKED_CAST")
    private class Run(val ctx: Context, val indexed: Boolean) {
        private fun field(name: String) = EnglishInput::class.java.getDeclaredField(name).apply { isAccessible=true }
        private val vocab = field("vocabulary")
        private val lengths = field("byLength")
        private val common = field("common").get(null) as List<String>
        private val names = field("names").get(null) as Map<String,String>
        private val contractions = field("contractions").get(null) as List<String>
        private var table: Map<String,List<String>>? = null
        var index: UnifiedEnglishIndex? = null
        var adapter: UnifiedEnglishPages? = null
        fun count(): Int = (vocab.get(null) as Map<String,List<String>>).values.sumOf { it.size }
        fun lengthCount(): Int = (lengths.get(null) as Map<Int,List<String>>).values.sumOf { it.size }
        fun load() {
            if (indexed) {
                val data = UnifiedEnglishIndex(ctx,common,names.keys)
                index = data
                adapter = UnifiedEnglishPages(ctx,data,common,names,contractions)
            } else {
                EnglishInput.load(ctx)
                table = vocab.get(null) as Map<String,List<String>>
            }
        }
        fun contains(raw: String): Boolean = index?.contains(raw) ?: (raw in checkNotNull(table)[raw.take(1)].orEmpty())
        fun page(raw: String, correct: Boolean): List<Cand> =
            adapter?.candidates(raw,correct) ?: EnglishInput.candidates(ctx,raw,correct)
    }

    fun verify(ctx: Context): JSONObject {
        val subject = Run(ctx,true)
        subject.load()
        val data = checkNotNull(subject.index)
        return UnifiedEnglishParity.verify(ctx,data,checkNotNull(subject.adapter)).put("dataBytes", data.dataBytes)
    }

    private fun sample(name:String):JSONObject {
        val rt=Runtime.getRuntime()
        rt.gc(); System.runFinalization(); rt.gc()
        return JSONObject().put("stage",name).put("javaBytes",rt.totalMemory()-rt.freeMemory())
            .put("nativeBytes",Debug.getNativeHeapAllocatedSize()).put("pssKb",Debug.getPss())
    }

    fun measure(ctx:Context, mode:String, entry:Long, lag:Long):JSONObject {
        val arm=mode.split('-')[2]
        val seed=mode.substringAfterLast('-')
        val indexed=arm=="index"
        val memory=seed=="memory"
        val sequence=when(seed) {
            "git" -> listOf("prefix","exact","correct")
            "helo" -> listOf("correct","exact","prefix")
            else -> listOf("exact","prefix","correct")
        }
        val raw=if (seed=="memory" || seed=="git" || seed=="helo") "sj" else seed
        val subject=Run(ctx,indexed)
        check(subject.count()==0 && subject.lengthCount()==0)
        val phases=JSONArray()
        val samples=JSONArray()
        if(memory)samples.put(sample("before"))
        val ready=System.nanoTime()
        var hit=false
        var prefix=emptyList<Cand>()
        var corrected=emptyList<Cand>()
        for ((pos,phase) in sequence.withIndex()) {
            val start=System.nanoTime()
            val cpu=Debug.threadCpuTimeNanos()
            if(pos==0)subject.load()
            when(phase) {
                "exact" -> hit=subject.contains(raw)
                "prefix" -> prefix=subject.page("git",false)
                "correct" -> corrected=subject.page("helo",true)
            }
            val cpuCost=Debug.threadCpuTimeNanos()-cpu
            val cost=System.nanoTime()-start
            val expected=if(indexed)0 else 21222
            check(subject.count()==expected && subject.lengthCount()==expected)
            val stamp=JSONObject().put("kind",phase).put("tableEntries",expected)
            if(memory)samples.put(sample(phase)) else stamp.put("wallNs",cost).put("cpuNs",cpuCost)
            phases.put(stamp)
        }
        check(hit==(raw=="fan" || raw=="github"))
        check(prefix.map {it.w}==listOf("git","github","gitlab") && prefix.all {it.n==3})
        check(corrected.any {it.w=="hello"} && corrected.all {it.n==4})
        val rounds=JSONArray()
        if(!memory) repeat(ROUNDS) {
            var hits=0
            var begin=System.nanoTime()
            repeat(OPS) { j-> if(subject.contains(keys[j%keys.size]))hits++ }
            val exact=System.nanoTime()-begin
            check(hits==80)
            var prefixWords=0
            begin=System.nanoTime()
            repeat(REPEATS) {prefixWords+=subject.page("git",false).size}
            val git=System.nanoTime()-begin
            var correctWords=0
            begin=System.nanoTime()
            repeat(REPEATS) {correctWords+=subject.page("helo",true).size}
            val helo=System.nanoTime()-begin
            check(prefixWords==REPEATS*prefix.size && correctWords==REPEATS*corrected.size)
            rounds.put(JSONObject().put("hits",hits).put("exactNs",exact).put("prefixNs",git).put("correctNs",helo))
        }
        val row=JSONObject().put("arm",arm).put("seed",seed).put("exactInput",raw).put("hit",hit)
            .put("prefix",JSONArray(prefix.map {it.w})).put("correct",JSONArray(corrected.map {it.w}))
            .put("phases",phases).put("cold",true).put("words",subject.index?.size ?: subject.count())
            .put("arrayBytes",subject.index?.dataBytes ?: 0)
            .put("fullAtEnd",subject.count()).put("lengthAtEnd",subject.lengthCount())
            .put("recognition",V3Prefs.enabled(ctx,V3Prefs.RECOGNIZE_ENGLISH))
            .put("correction",V3Prefs.enabled(ctx,V3Prefs.EN_CORRECT))
            .put("mixed",V3Prefs.enabled(ctx,V3Prefs.MIXED))
        if(memory)row.put("memory",samples)
        else row.put("processToEntryNs",lag).put("entryToReadyNs",ready-entry)
            .put("warmOps",OPS).put("pageOps",REPEATS).put("warm",rounds)
        return row.put("passed",true)
    }
}
