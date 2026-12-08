package com.kongye.keyboard

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream
import org.fcitx.fcitx5.android.core.Fcitx
import org.fcitx.fcitx5.android.core.RawConfig

/** Official libime decoding with bounded spelling-path fallback, never example-word overrides. */
object FcitxEngine {
    @Volatile var ready=false; private set
    @Volatile var failure:String?=null; private set
    private val owner=Executors.newSingleThreadExecutor { Thread(it,"Kongye Fcitx native").apply {isDaemon=true} }
    private const val SENSITIVE=1L shl 36
    private var input=""
    private var fuzzy=emptySet<String>()
    private var correctionFlags=-1
    @Volatile internal var orderRepairQueries=true
    @Volatile internal var reuseRepairQueries=true
    @Volatile internal var lastReusedRepairQueries=0;private set
    internal data class RepairWork(val variants:Int,val originalEvents:Int,val plannedEvents:Int,val sentEvents:Int)
    @Volatile internal var lastRepairWork=RepairWork(0,0,0,0);private set
    private var sentEvents=0
    // The bundled bridge is optional and must match pinned runtime fingerprints.
    internal var nativeBatchAddon:File?=null
    @Volatile internal var nativeBatchEnabled=false
    private var nativeBatchAppend:com.sun.jna.Function?=null
    private var nativeBatchStats:com.sun.jna.Function?=null
    internal val nativeBatchAvailable:Boolean get()=nativeBatchAppend!=null
    fun batchCounters():LongArray = native {nativeBatchStats?.invokePointer(emptyArray())?.getLongArray(0,7) ?: LongArray(7)}
    private val batchEligibility=object:LinkedHashMap<String,Boolean>(128,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Boolean>?)=size>256
    }
    private fun canBatch(raw:String):Boolean {
        if(!Lexicon.ready || raw.length !in 2..128 || raw.any{it !in 'a'..'z'})return false
        return batchEligibility.getOrPut(raw) {
            Lexicon.streamingDisplay(raw.map(Char::toString)).split('\'').all(Lexicon::isCompleteSyllable)
        }
    }
    private fun editEvents(from:String,to:String):Int {
        if(from.startsWith(to))return from.length-to.length
        val prefix=from.commonPrefixWith(to).length
        return minOf(to.length,from.length+to.length-2*prefix)
    }
    /** Change only execution order. Restore the caller's candidate priority later. */
    internal fun repairOrder(from:String,variants:List<String>,restore:String):List<Int> {
        val original=variants.indices.toList()
        fun cost(order:List<Int>):Int {
            var previous=from;var total=0
            for(index in order){total+=editEvents(previous,variants[index]);previous=variants[index]}
            return total+editEvents(previous,restore)
        }
        var best=original;var bestCost=cost(original)
        // Bounded variants (at most 12): try each first hop, greedily reusing
        // the cheapest remaining prefix. Keep original order unless strictly cheaper.
        for(first in variants.indices) {
            val remaining=original.toMutableList();val order=ArrayList<Int>();var previous=from
            var next=first
            while(remaining.isNotEmpty()) {
                remaining.remove(next);order.add(next);previous=variants[next]
                if(remaining.isNotEmpty())next=remaining.minWith(compareBy<Int> {editEvents(previous,variants[it])}.thenBy {it})
            }
            val work=cost(order)
            if(work<bestCost){best=order;bestCost=work}
        }
        return best
    }
    private fun <T> native(action:()->T):T = try {owner.submit<T> {action()}.get()}
        catch(e:java.util.concurrent.ExecutionException) {throw (e.cause ?: e)}
    fun initialize(ctx:Context) {
        if(ready) return
        HanReadings.load(ctx)
        try { native {
            if(ready) return@native
            val root=File(ctx.filesDir,"fcitx-0.1.3-model-r1")
            if(!File(root,".complete").exists()) {
                root.mkdirs()
                ZipInputStream(ctx.assets.open("fcitx-data.zip").buffered()).use { z ->
                    while(true) {
                        val e=z.nextEntry ?: break
                        val target=File(root,e.name)
                        check(target.canonicalPath.startsWith(root.canonicalPath+File.separator))
                        if(e.isDirectory) target.mkdirs() else {
                            target.parentFile?.mkdirs();target.outputStream().buffered().use {z.copyTo(it)}
                        }
                    }
                }
                File(root,".complete").writeText("Fcitx5 Android 0.1.3 / official updated libime models")
            }
            val user=File(ctx.filesDir,"fcitx-base-user").apply {mkdirs()}
            val cache=File(ctx.cacheDir,"fcitx").apply {mkdirs()}
            nativeBatchAppend=null;nativeBatchStats=null;nativeBatchEnabled=false
            val laboratory=nativeBatchAddon!=null
            val extra=nativeBatchAddon ?: NativeBatchSupport.find(ctx)
            val batchConfig=File(root,"usr/share/fcitx5/addon/kongyebatch.conf")
            if(batchConfig.exists())check(batchConfig.delete())
            if(extra!=null) {
                if(laboratory)check(ctx.packageName=="com.kongye.keyboard.batchlab") {"Native laboratory requires a separate application"}
                check(extra.isFile)
                batchConfig.apply {parentFile?.mkdirs()}.writeText(
                    "[Addon]\nName=Kongye batch decoder\nCategory=Module\nVersion=0.1\nLibrary=libkongyebatch\nType=SharedLibrary\nOnDemand=False\nConfigurable=False\nDefaultEnabled=True\n")
            }
            System.loadLibrary("native-lib")
            val addonDirs=ctx.applicationInfo.nativeLibraryDir+(extra?.let {":"+it.parentFile!!.absolutePath} ?: "")
            Fcitx.startupFcitx("zh_CN",root.absolutePath,addonDirs,user.absolutePath,cache.absolutePath,emptyArray())
            Fcitx.activateInputContext(1,ctx.packageName)
            Fcitx.focusInputContext(true)
            Fcitx.setEnabledInputMethods(arrayOf("pinyin"))
            Fcitx.setInputMethod("pinyin")
            configure(emptySet())
            Fcitx.setCapabilityFlags(SENSITIVE)
            if(extra!=null) {
                runCatching {
                    val library=com.sun.jna.NativeLibrary.getInstance(extra.absolutePath)
                    check(library.getFunction("kongye_batch_abi").invokeInt(emptyArray())==1)
                    val append=library.getFunction("kongye_batch_append")
                    val stats=library.getFunction("kongye_batch_stats")
                    nativeBatchAppend=append;nativeBatchStats=stats;nativeBatchEnabled=!laboratory
                }.onFailure {android.util.Log.w("KongyeFcitx","Batch bridge inactive; using key replay",it)}
            }
            ready=true;failure=null
        } } catch(e:Throwable) {
            failure=e.cause?.message ?: e.message
            android.util.Log.e("KongyeFcitx","Native engine initialization failed",e)
        }
    }
    private fun config(name:String,value:String)=RawConfig(name,"",value,null)
    private fun configure(rules:Set<String>) {
        val ids=mapOf("z-zh" to "Z_ZH","c-ch" to "C_CH","s-sh" to "S_SH","n-l" to "L_N","f-h" to "F_H","r-l" to "L_R",
            "an-ang" to "AN_ANG","en-eng" to "EN_ENG","in-ing" to "IN_ING","ian-iang" to "IAN_IANG","uan-uang" to "UAN_UANG", Prefs.FUZZY_V_U to "V_U")
        val sounds=ids.map {(id,key)->config(key,if(id in rules) "True" else "False")}+config("Correction",if(SpellingAssist.correctionFlags and 1!=0)"Qwerty" else "None")
        val settings=arrayOf(config("SpellEnabled","False"),config("SymbolsEnabled","False"),config("CloudPinyinEnabled","False"),
            config("Prediction","False"),config("KeepCurrentContext","False"),config("StrokeCandidateEnabled","False"),
            RawConfig("Fuzzy","","",sounds.toTypedArray()))
        Fcitx.setFcitxAddonConfig("pinyin",RawConfig("","","",settings));fuzzy=rules.toSet();correctionFlags=SpellingAssist.correctionFlags
        input="";Fcitx.resetInputContext();Fcitx.flush()
    }
    private fun prepare(raw:String,current:()->Boolean = {true}) {
        Fcitx.setCapabilityFlags(SENSITIVE)
        fun checkCurrent() {if(!current()) throw java.util.concurrent.CancellationException()}
        if(input.startsWith(raw)) {
            while(input.length>raw.length) {
                checkCurrent();Fcitx.sendKeySymToFcitx(0xff08,0,0,false,0);sentEvents++;input=input.dropLast(1)
            }
        } else {
            if(!raw.startsWith(input)) {
                val shared=input.commonPrefixWith(raw)
                // A nearby spelling often changes only the last few letters.
                // Keep the native prefix when editing it takes fewer key events
                // than clearing and replaying the entire input.
                if(input.length-shared.length+raw.length-shared.length<raw.length) {
                    while(input.length>shared.length) {
                        checkCurrent();Fcitx.sendKeySymToFcitx(0xff08,0,0,false,0);sentEvents++;input=input.dropLast(1)
                    }
                } else {Fcitx.resetInputContext();input=""}
            }
            if(nativeBatchEnabled && raw.startsWith(input) && raw.length-input.length>=2 && canBatch(raw)) {
                checkCurrent()
                val suffix=raw.substring(input.length)
                when(nativeBatchAppend?.invokeInt(arrayOf(input,suffix)) ?: 0) {
                    1 -> {sentEvents++;input=raw}
                    -1 -> {Fcitx.resetInputContext();input=""}
                }
                checkCurrent()
            }
            while(input.length<raw.length) {
                checkCurrent()
                val ch=raw[input.length];Fcitx.sendKeyToFcitxChar(ch,0,0,false,0);sentEvents++;input+=ch
            }
        }
        Fcitx.flush()
    }
    fun candidates(keys:List<String>,current:()->Boolean):List<Cand> = query(keys,current,true)
    fun primaryCandidates(keys:List<String>,current:()->Boolean):List<Cand> = query(keys,current,false)
    fun candidatesLive(keys:List<String>,current:()->Boolean,onPrimary:(List<Cand>)->Unit):List<Cand> = query(keys,current,false,onPrimary)
    private fun query(keys:List<String>,current:()->Boolean,includeShort:Boolean,onPrimary:((List<Cand>)->Unit)?=null):List<Cand> = native {
        check(ready)
        lastRepairWork=RepairWork(0,0,0,0)
        lastReusedRepairQueries=0
        if(!current()) throw java.util.concurrent.CancellationException()
        if(fuzzy!=Lexicon.fuzzyRules || correctionFlags!=SpellingAssist.correctionFlags) configure(Lexicon.fuzzyRules)
        val raw=keys.joinToString("")
        val letters=raw.replace("'","")
        val count=letters.length
        val literal=Cand(raw,count,null,-100f)
        val repeated=Lexicon.repeatedInitialCandidates(raw)
        if(repeated.isNotEmpty())return@native HanReadings.complete(repeated+literal,keys)
        val display=Lexicon.streamingDisplay(keys)
        prepare(raw,current)
        if(!current()) throw java.util.concurrent.CancellationException()
        val tokens=Fcitx.preedit.split(' ', '\'').filter {it.isNotEmpty()}
        fun collect(query:String,source:String,limit:Int=80,offset:Int=0):List<Cand> {
            val parts=Fcitx.preedit.split(' ', '\'').filter {it.isNotEmpty()}
            val sourceLetters=source.replace("'","")
            val queryLetters=if(query==source)sourceLetters else query.replace("'","")
            val length=sourceLetters.length
            val queryLength=queryLetters.length.coerceAtLeast(1)
            val ends=IntArray(parts.size+1)
            for(i in parts.indices)ends[i+1]=ends[i]+parts[i].count {it in 'a'..'z'}
            return Fcitx.getFcitxCandidates(offset,limit).orEmpty().mapNotNull {c ->
                if(!current()) throw java.util.concurrent.CancellationException()
                if(c.text.isEmpty() || c.text.all {it.code<128}) null else {
                    val chars=c.text.codePointCount(0,c.text.length)
                    val estimated=ends[minOf(chars,parts.size)].coerceIn(1,queryLength)
                    val consumed=if(query!=source && estimated==queryLength)length else minOf(estimated,length)
                    val reading=HanReadings.resolve(c.text,queryLetters.take(estimated),parts)
                    Cand(c.text,consumed,null,0f,py=reading,inputDisplay=display,
                        nativeChoice=RimeChoice("fcitx/pinyin",query,source),correction=!SpellingAssist.matchesTypedReading(sourceLetters.take(consumed),reading))
                }
            }.filter {c->!c.correction || SpellingAssist.correctionFlags==15 ||
                SpellingAssist.allows(sourceLetters.take(c.n),c.py.orEmpty())}
        }
        fun sortNative(words:List<Cand>)=words.sortedWith(
            compareByDescending<Cand> { it.n }.thenBy { candidate ->
                if(candidate.py.orEmpty().replace(" ","")==letters.take(candidate.n))0 else if(candidate.correction)2 else 1
            }
        )
        val displayParts=display.split('\'').filter {it.isNotEmpty()}
        val mixed=Lexicon.mixedSyllableCandidates(displayParts,current)
            .filter {it.n==count || it.n*2>=count && it.w.length>=3}
        val trailing = if (displayParts.size <= 2) Lexicon.trailingSyllableCandidates(raw) else emptyList()
        fun withCompletions(words: List<Cand>): List<Cand> {
            if (trailing.isEmpty()) return words
            val exact = words.takeWhile {
                it.n == count && it.py.orEmpty().replace(" ", "") == letters && !it.correction
            }
            val head = if (displayParts.size == 1) exact else exact.take(3)
            return (head + trailing + words).distinctBy { it.w }
        }
        fun merge(words:List<Cand>):List<Cand> {
            if(mixed.isEmpty())return words
            val first=words.firstOrNull()
            if(first!=null && first.n==count) {
                val reading=first.py.orEmpty()
                val tolerance=if(displayParts.size==2)0f else 1f
                val supported=mixed.any {it.n==count && it.w==first.w && mixed.first().score-it.score<=tolerance}
                // A native whole-input reading has sentence context. Local
                // mixed-syllable recombination must not replace it merely
                // because its individual word frequencies add up higher.
                val completeReading=!first.correction&&SpellingAssist.matchesCompleteReading(letters,reading)
                val singleSlip=first.correction&&SpellingAssist.wordCost(letters,reading)<=8&&
                    SpellingAssist.allows(letters,reading)
                if(reading.replace(" ","")==letters ||
                    completeReading || singleSlip ||
                    supported && !first.correction ||
                    mixed.first().n<count && (!first.correction || SpellingAssist.wordCost(letters,reading)<=15))return words
            }
            val preferred=mixed.map {candidate->
                words.firstOrNull {it.w==candidate.w && it.n==candidate.n && it.py==candidate.py && !it.correction} ?: candidate
            }
            return (preferred+words).distinctBy {it.w}
        }
        val firstBatch=if(onPrimary!=null)collect(raw,raw,12) else emptyList()
        if(onPrimary!=null)onPrimary(withCompletions(merge(sortNative(firstBatch)))+literal)
        if(!current()) throw java.util.concurrent.CancellationException()
        val original=merge(sortNative(if(onPrimary!=null) firstBatch+collect(raw,raw,36,12)
            else collect(raw,raw,if(includeShort)512 else 48)))
        val result=original.toMutableList()
        // Query-local only: identical spelling, source and first-page limit.
        // Never reuse across keystrokes, settings changes or native selections.
        val decodedRepairs=HashMap<String,List<Cand>>()
        // An order typo may break a syllable into several tokens. Repair it before
        // decoding the mixed spelling, so the words after it can still match.
        if(SpellingAssist.correctionFlags and 2!=0 && !SpellingAssist.matchesTypedReading(raw, original.firstOrNull()?.py.orEmpty())) {
            val swaps=SpellingAssist.transpositions(raw)
            val repaired=swaps.mapNotNull { spelling ->
                if(!current()) throw java.util.concurrent.CancellationException()
                val parts=Lexicon.streamingDisplay(spelling.map(Char::toString)).split('\'')
                val phrase=Lexicon.mixedSyllableCandidates(parts,current).firstOrNull {it.n==count && !it.correction && SpellingAssist.matchesTypedReading(spelling,it.py.orEmpty())}
                prepare(spelling,current)
                val page=collect(spelling,raw,12)
                decodedRepairs[spelling]=page
                val decoded=page.firstOrNull {
                    it.n==count&&SpellingAssist.matchesCompleteReading(spelling,it.py.orEmpty())
                }
                decoded ?: phrase?.let {Cand(it.w,count,it.e,it.score,abbr=true,py=it.py,
                    inputDisplay=display,correction=true)}
            }.maxByOrNull {it.score}
            if(repaired!=null) {
                result.removeAll {it.w==repaired.w}
                result.add(0,repaired)
            }
            if(swaps.isNotEmpty())prepare(raw,current)
        }
        if(Prefs.FUZZY_V_U in Lexicon.fuzzyRules && raw.any {it in "uv"}) {
            val variants=linkedSetOf(raw.replace('v','u'),raw.replace('u','v')).apply {remove(raw)}
            for(variant in variants) {
                prepare(variant,current)
                for(c in collect(variant,raw,96)) {
                    val previous=result.indexOfFirst {it.w==c.w}
                    if(previous<0)result.add(c)
                    // A prefix candidate for the same word must not hide a
                    // fuzzy spelling that consumes more of the original input.
                    else if(result[previous].n<c.n)result[previous]=c
                }
            }
            prepare(raw,current)
        }
        // Native words appear immediately; bounded repairs refine the same page.
        try {
            val repairs=ArrayList<Cand>()
            val first=result.firstOrNull()
            val reading=first?.py.orEmpty().replace(" ","").replace("'","")
            val exact=first?.n==count && reading==raw
            val nativeRepair=first?.n==count && reading.length==raw.length && reading!=raw && SpellingAssist.wordCost(raw,first.py.orEmpty())<=15
            val matchedMixed=first!=null && first.n==count && !first.correction && mixed.any {it.n==count && it.w==first.w}
            val protectedPhrase=first?.abbr==true || matchedMixed || nativeRepair ||
                exact && raw.length>6 && displayParts.size>=3 && displayParts.all { Lexicon.isCompleteSyllable(it) }
            // Keep the original phrase first, but don't let its valid initials
            // suppress every optional neighboring-key spelling. Probe only the
            // unresolved interior boundary, within a fixed alternative budget.
            val boundary=if(SpellingAssist.correctionFlags and 1!=0 && (first?.abbr==true || matchedMixed))
                SpellingAssist.sentenceVariants(raw,displayParts,current).take(4) else emptyList()
            val extra=if(SpellingAssist.correctionFlags and 4!=0 && raw.length in 4..32 &&
                raw.all {it in 'a'..'z'} && raw.last()==raw[raw.lastIndex-1])listOf(raw.dropLast(1)) else emptyList()
            val generated=SpellingAssist.repairs(raw,current)
            // Initials can form a native sentence even when a letter is missing.
            // Preserve that sentence, but still offer verified dictionary spellings.
            val supported=generated.filter {Lexicon.spellingFrequency(it)>0}
            val variants=(supported+extra+boundary+if(protectedPhrase)emptyList() else generated).distinct().take(12)
            val startInput=input
            fun work(order:List<Int>):Int {
                var previous=startInput;var total=0
                for(index in order){total+=editEvents(previous,variants[index]);previous=variants[index]}
                return total+editEvents(previous,raw)
            }
            val originalOrder=variants.indices.filter { !reuseRepairQueries || variants[it] !in decodedRepairs }
            val queryOrder=if(orderRepairQueries)repairOrder(startInput,originalOrder.map {variants[it]},raw).map {originalOrder[it]} else originalOrder
            val matches=arrayOfNulls<Cand>(variants.size)
            for(index in variants.indices)if(index !in originalOrder) {
                val variant=variants[index]
                val decoded=decodedRepairs.getValue(variant)
                matches[index]=decoded.firstOrNull {it.n==count&&it.py.orEmpty().replace(" ","")==variant}
                    ?: decoded.firstOrNull {it.n==count}
                lastReusedRepairQueries++
            }
            val at=sentEvents
            for(index in queryOrder) {
                if(!current()) throw java.util.concurrent.CancellationException()
                val variant=variants[index]
                prepare(variant,current)
                val decoded=collect(variant,raw,12)
                matches[index]=decoded.firstOrNull {it.n==count&&it.py.orEmpty().replace(" ","")==variant}
                    ?: decoded.firstOrNull {it.n==count}
            }
            prepare(raw,current)
            lastRepairWork=RepairWork(variants.size,work(originalOrder),work(queryOrder),sentEvents-at)
            // Preserve the original variant priority and first-word deduplication.
            for(alternative in matches.filterNotNull())if(repairs.none {it.w==alternative.w})repairs.add(alternative)
            val additions=ArrayList<Cand>()
            for(c in repairs) {
                val old=result.indexOfFirst {it.w==c.w}
                if(old>=0 && result[old].n<count) {
                    result.removeAt(old)
                    additions.add(c)
                } else if(old<0) additions.add(c)
            }
            val fullEnd=result.indexOfFirst {it.n<count}.let {if(it<0)result.size else it}
            val dictionaryRepairs=additions.filter {c->c.correction&&
                c.nativeChoice?.raw==c.py.orEmpty().replace(" ","")&&Lexicon.knownWord(c.w)}
            // Reserve one early alternative, rather than letting a whole batch
            // push existing high-confidence corrections off the first page.
            val early=dictionaryRepairs.take(1)
            val nativeSlip=result.take(3).any {it.n==count&&it.correction&&Lexicon.knownWord(it.w)&&
                SpellingAssist.wordCost(raw,it.py.orEmpty())<=12&&SpellingAssist.allows(raw,it.py.orEmpty())}
            result.addAll(minOf(if(nativeSlip)3 else 1,fullEnd),early)
            result.addAll(fullEnd+early.size,additions.filterNot {it in early})
            // A one-edit dictionary word can be stronger evidence than an
            // unknown phrase assembled by inferring several initial syllables.
            // Never replace an exact spelling or a recognized original word.
            val leader=result.firstOrNull()
            if(leader!=null&&leader.n==count&&!leader.correction&&
                leader.py.orEmpty().replace(" ","")!=letters&&!Lexicon.knownWord(leader.w)) {
                val oldSounds=leader.py.orEmpty().split(' ')
                val inferred=leader.py.orEmpty().replace(" ","").length-letters.length
                val corrected=result.drop(1).firstOrNull {c->
                    c.n==count&&c.correction&&Lexicon.knownWord(c.w)&&
                        c.py.orEmpty().split(' ').size<oldSounds.size&&
                        c.py.orEmpty().replace(" ","").length-letters.length<inferred&&
                        SpellingAssist.wordCost(letters,c.py.orEmpty())<=8&&
                        SpellingAssist.allows(letters,c.py.orEmpty())
                }
                if(corrected!=null){result.remove(corrected);result.add(0,corrected)}
            }
            // Ask the native dictionary for real short prefix phrases as well.
            // A full-sentence-heavy native page must not hide all 3/2/1-char words.
            if(includeShort && tokens.size>3) for(size in listOf(3,2,1)) {
                val prefix=tokens.take(size).joinToString("").filter {it in 'a'..'z'}
                if(prefix.isEmpty() || !raw.startsWith(prefix)) continue
                prepare(prefix,current)
                val short=collect(prefix,prefix,40).filter {it.w.codePointCount(0,it.w.length)==size}.take(8)
                for(c in short) if(result.none {it.w==c.w}) {
                    val at=result.indexOfFirst {it.n<c.n}.let {if(it<0)result.size else it}
                    result.add(at,c)
                }
            }
        } finally {
            // The repair pass already restored raw for its edit accounting.
            // Only expanded-prefix queries (or an interrupted variant) need
            // another restore; avoid a duplicate native event-loop flush.
            if(input!=raw)prepare(raw,current)
        }
        // Native abbreviation decoding intentionally keeps only a small set of
        // multi-character phrases before listing first-syllable characters.
        // Retain its order and add bounded, canonical dictionary-only coverage
        // before partial candidates. Entry-backed choices consume the original
        // initial keys directly and learn the entry's full standard reading.
        val seen=result.mapTo(HashSet()) {it.w}
        val coverage=Lexicon.initialCoverageCandidates(tokens,if(includeShort)256 else 16,current).filter {seen.add(it.w)}
        if(coverage.isNotEmpty()) {
            val at=result.indexOfFirst {it.n<count}.let {if(it<0)result.size else it}
            result.addAll(at,coverage)
        }
        HanReadings.complete(withCompletions(result)+literal,keys)
    }

    /** Keep alternate dictionary spellings selectable after a gesture. Only
     * their full-word candidates may replace the primary gesture spelling. */
    fun glideCandidates(matches:List<GlideDecoder.Match>,current:()->Boolean):List<Cand> {
        if(matches.isEmpty() || !ready) return emptyList()
        val source=matches.first().spelling
        val base=primaryCandidates(source.map {it.toString()},current)
        val alternatives=matches.drop(1).take(2).mapNotNull {match ->
            val c=primaryCandidates(match.spelling.map {it.toString()},current).firstOrNull {it.nativeChoice!=null} ?: return@mapNotNull null
            Cand(c.w,source.length,null,c.score,py=c.py,
                nativeChoice=RimeChoice("fcitx/glide",match.spelling,source))
        }
        return (base.take(1)+alternatives+base.drop(1)).distinctBy {it.w}
    }

    /** The native selected preedit is authoritative for how many keys a word eats. */
    fun consume(c:Cand,learn:Boolean):Int = native {
        val choice=c.nativeChoice!!
        val fullRepair=c.correction && c.n==choice.source.count {it!='\''} &&
            SpellingAssist.wordCost(choice.source,c.py.orEmpty())<=24
        val raw=if(fullRepair)c.py.orEmpty().replace(" ","") else choice.raw
        prepare(raw)
        val list=Fcitx.getFcitxCandidates(0,512).orEmpty()
        val index=list.indexOfFirst {it.text==c.w}
        check(index>=0) {"Native candidate is no longer available"}
        Fcitx.committed=""
        Fcitx.setCapabilityFlags(if(learn) 0 else SENSITIVE)
        try {
            check(Fcitx.selectCandidate(index));Fcitx.flush()
            val remaining=if(Fcitx.committed.isNotEmpty()) "" else Fcitx.preedit.filter {it in 'a'..'z'}
            val n=raw.count {it!='\''}-remaining.length
            check(n>0) {"Native candidate did not consume input"}
            if(c.nativeChoice!!.schema=="fcitx/glide") check(n==raw.count {it!='\''}) {"Alternate glide candidate did not consume its full spelling"}
            if(learn) Fcitx.saveFcitxState()
            if(c.nativeChoice!!.source!=raw && n==raw.count {it!='\''}) c.nativeChoice!!.source.count {it!='\''} else n
        } finally {
            Fcitx.setCapabilityFlags(SENSITIVE);Fcitx.resetInputContext();Fcitx.flush();input=""
        }
    }
    fun clear() {if(ready) native {Fcitx.resetInputContext();Fcitx.flush();input=""}}
    @Synchronized fun <T> withUserFiles(ctx:Context,action:()->T):T {
        val wasReady=ready
        native {if(ready){Fcitx.resetInputContext();Fcitx.saveFcitxState();Fcitx.exitFcitx()};ready=false;input=""}
        try {return action()} finally {if(wasReady){initialize(ctx);check(ready){failure.orEmpty()}}}
    }

    /** Called only by the user's explicit clear-learning action. */
    fun clearUser(ctx:Context) {
        native {
            if(ready) {Fcitx.resetInputContext();Fcitx.saveFcitxState();Fcitx.exitFcitx()}
            ready=false;input=""
            val user=File(ctx.filesDir,"fcitx-base-user").canonicalFile
            val words=File(user,"data/pinyin").canonicalFile
            check(words.path.startsWith(user.path+File.separator))
            check(!words.exists() || words.deleteRecursively()) {"Cannot clear native learned words"}
        }
        initialize(ctx);check(ready) {failure.orEmpty()}
    }
}
