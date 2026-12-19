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
    @Volatile internal var rankRepairCandidates=true
    @Volatile internal var expandRepairHomophones=true
    @Volatile internal var prioritizeRepairHomophones=true
    @Volatile internal var backfillRepairHomophones=true
    @Volatile internal var guardedSentenceSwaps=true
    @Volatile internal var guardedCompoundSwap=true
    @Volatile internal var retainedCompoundBackstop=true
    @Volatile internal var preferRetainedExact=true
    @Volatile internal var lastRepairSpellings:List<String> = emptyList();private set
    @Volatile internal var lastRetainedCompoundWork=longArrayOf(0,0,0);private set
    internal fun withRetainedCompound(raw:String,spellings:List<String>,words:List<Cand>,current:()->Boolean):List<Cand> {
        lastRetainedCompoundWork=longArrayOf(0,0,0)
        if(!retainedCompoundBackstop||raw.length !in 7..24||raw.any{it !in 'a'..'z'}||words.isEmpty())return words
        val start=System.nanoTime();var lookups=0;var checks=0
        val swaps=if(SpellingAssist.correctionFlags and 2!=0)SpellingAssist.transpositions(raw).toSet()else emptySet()
        val eligible=(listOf(raw)+spellings.take(12).filter{it in swaps&&SpellingAssist.repairDistance(raw,it)==1}).distinct()
        var chosen:Cand?=null
        for(spelling in eligible) {
            if(!current())throw java.util.concurrent.CancellationException()
            lookups++
            val candidates=Lexicon.retainedCompoundCandidates(spelling,current);checks+=Lexicon.lastRetainedCompoundChecks
            val hit=candidates.firstOrNull{c->words.none{it.w==c.w}}
            if(hit!=null) {
                chosen=Cand(hit.w,raw.length,null,hit.score,py=hit.py,correction=spelling!=raw)
                break
            }
        }
        lastRetainedCompoundWork=longArrayOf(lookups.toLong(),checks.toLong(),System.nanoTime()-start)
        check(lookups<=13&&checks<=416)
        val added=chosen ?: return words
        // An exact fixed phrase may precede an unknown, identically pronounced
        // native assembly. Repairs, initials, fuzzy matches and existing known
        // complete words retain their original precedence.
        val first=words.first()
        val exact=preferRetainedExact&&!added.correction&&added.py.orEmpty().replace(" ","")==raw&&
            first.n==raw.length&&first.e==null&&!first.correction&&!first.abbr&&!first.fuzzy&&
            first.nativeChoice?.schema=="fcitx/pinyin"&&first.nativeChoice?.raw==raw&&first.nativeChoice?.source==raw&&
            first.py==added.py&&first.w.all{it in '一'..'鿿'}&&
            first.w.codePointCount(0,first.w.length)==first.py.orEmpty().split(' ').size&&
            words.none{it.n==raw.length&&(it.e!=null||Lexicon.knownWord(it.w))}
        val anchor=words.indices.lastOrNull{words[it].n==raw.length&&Lexicon.knownWord(words[it].w)} ?: 0
        return words.toMutableList().apply{add(if(exact)0 else (anchor+1).coerceIn(1,size),added)}
    }
    /** A native first choice may be a dictionary phrase plus one ordinary
     * character even when the whole string is absent from the helper lexicon. */
    internal fun compoundSwapEvidence(c:Cand,raw:String,variant:String):Boolean {
        if(SpellingAssist.correctionFlags and 2==0||SpellingAssist.repairDistance(raw,variant)!=1||
            variant !in SpellingAssist.transpositions(raw)||c.n!=raw.length||!c.correction||c.fuzzy||
            c.nativeChoice?.raw!=variant||c.nativeChoice?.source!=raw||
            c.py.orEmpty().replace(" ","")!=variant||c.w.length !in 4..7||c.w.any{it !in '一'..'鿿'})return false
        val pieces=Lexicon.segment(c.w)
        return pieces.size==2&&pieces[0].length>=3&&pieces[1].length==1&&Lexicon.knownWord(pieces[0])&&
            Lexicon.pinyinOf(c.w).replace(" ","")==variant
    }
    @Volatile internal var prioritizeVerifiedSwap=true
    /** One verified direct-swap word may exchange an unknown inferred phrase
     * slot. Keep the leader, all other known word slots and every object. */
    internal fun prioritizeSingleSwap(raw:String,words:List<Cand>):List<Cand> {
        if(SpellingAssist.correctionFlags and 2==0||raw.any{it !in 'a'..'z'})return words
        val leader=words.firstOrNull() ?: return words
        if(leader.n!=raw.length||Lexicon.knownWord(leader.w)||leader.py.orEmpty().replace(" ","")==raw)return words
        val swaps=SpellingAssist.transpositions(raw)
        if(swaps.isEmpty())return words
        val old=words.indices.drop(1).firstOrNull{index->
            val c=words[index];val reading=c.py.orEmpty().replace(" ","")
            c.secondaryRepair&&c.n==raw.length&&c.correction&&!c.fuzzy&&Lexicon.knownWord(c.w)&&
                reading in swaps&&SpellingAssist.repairDistance(raw,reading)==1&&
                c.nativeChoice?.raw==reading&&c.nativeChoice?.source==raw
        } ?: return words
        val at=(1 until old).firstOrNull {index->
            val c=words[index]
            !c.secondaryRepair&&c.n==raw.length&&!c.fuzzy&&!Lexicon.knownWord(c.w)&&
                c.w.codePointCount(0,c.w.length)>1&&c.nativeChoice?.source==raw&&
                c.py.orEmpty().replace(" ","").let{it.isNotEmpty()&&it.all{ch->ch in 'a'..'z'}}
        } ?: return words
        return words.toMutableList().apply{val displaced=this[at];this[at]=this[old];this[old]=displaced}
    }
    @Volatile internal var lastGuardedSwapSpellings:List<String> = emptyList();private set
    @Volatile internal var lastBackfillRepairCount=0;private set
    /** Pure candidate-list step, shared with same-snapshot regression checks. */
    internal fun fillSpareHomophones(raw:String,words:List<Cand>,pool:List<Cand>,slots:Int,current:()->Boolean):List<Cand> {
        if(slots<=0||pool.isEmpty())return words
        val count=raw.count{it!='\''};val result=words.toMutableList();var added=0
        for(c in pool) {
            if(!current())throw java.util.concurrent.CancellationException()
            if(added>=slots)break
            if(c.n!=count||!c.correction||c.fuzzy||!Lexicon.knownWord(c.w)||c.nativeChoice?.source!=raw||
                c.nativeChoice?.raw!=c.py.orEmpty().replace(" ",""))continue
            val old=result.indexOfFirst{it.w==c.w}
            if(old>=0&&result[old].n>=count)continue
            if(result.count{it.secondaryRepair&&it.nativeChoice?.raw==c.nativeChoice?.raw}>=4)continue
            if(old>=0)result.removeAt(old)
            val at=result.indexOfFirst{it.n<count}.let{if(it<0)result.size else it}
            result.add(at,Cand(c.w,c.n,c.e,c.score,c.abbr,c.py,c.mask,c.sentence,c.fuzzy,c.inputDisplay,c.nativeChoice,c.correction,secondaryRepair=true,repairBackfill=true))
            added++
        }
        return result
    }
    /** Move at most two verified homophones into unverified phrase slots.
     * Keep the leader, every fixed-dictionary word position and all objects.
     * Displaced phrases remain selectable; no decoder work or personal boost. */
    internal fun prioritizeHomophones(raw:String,words:List<Cand>):List<Cand> {
        if(words.none {it.secondaryRepair}||SpellingAssist.correctionFlags==0||raw.any {it !in 'a'..'z'}||words.firstOrNull()?.correction!=true)return words
        fun priority(c:Cand):Int {
            val py=c.py.orEmpty().replace(" ","")
            val freq=Lexicon.spellingWordFrequency(py,c.w)
            val cost=SpellingAssist.repairDistance(raw,py)
            return if(freq>0&&cost in 1..2)freq-8*(cost-1) else Int.MIN_VALUE
        }
        fun parent(c:Cand)=words.firstOrNull {p->!p.secondaryRepair&&p.correction&&!p.fuzzy&&p.n==raw.length&&
            Lexicon.knownWord(p.w)&&p.py==c.py&&p.nativeChoice?.raw==c.nativeChoice?.raw&&p.nativeChoice?.source==raw}
        val extras=words.filter {it.secondaryRepair&&!it.repairBackfill&&it.n==raw.length&&!it.fuzzy&&it.correction&&
            it.nativeChoice?.source==raw&&it.nativeChoice?.raw==it.py.orEmpty().replace(" ","")&&priority(it)!=Int.MIN_VALUE&&parent(it)!=null}.toMutableList()
        java.util.Collections.sort(extras,java.util.Comparator {a,b->Integer.compare(priority(b),priority(a))})
        val chosen=extras.take(2)
        if(chosen.isEmpty())return words
        val result=words.toMutableList()
        for(c in chosen) {
            val p=parent(c)!!
            val start=result.indexOfFirst {it===p}+1
            val old=result.indexOfFirst {it===c}
            val at=(start until old).firstOrNull {index->
                val other=result[index]
                !other.secondaryRepair&&other.n==raw.length&&!other.fuzzy&&other.nativeChoice?.source==raw&&
                    other.w.codePointCount(0,other.w.length)>1&&!Lexicon.knownWord(other.w)&&
                    other.py.orEmpty().replace(" ","").let {it.isNotEmpty()&&it.all {ch->ch in 'a'..'z'}}
            } ?: continue
            val displaced=result[at];result[at]=c;result[old]=displaced
        }
        return result
    }
    @Volatile internal var lastSecondaryRepairCount=0;private set
    /** Reorder only full-input correction slots. Preserve every candidate object,
     * native selection source, legal reading and original tie order. No queries. */
    internal fun rankRepairs(raw:String,words:List<Cand>):List<Cand> {
        val letters=raw.replace("'","")
        val leader=words.firstOrNull() ?: return words
        // Legal original readings retain their complete native order, including
        // useful optional corrections amongst otherwise inferred initials.
        if(!leader.correction)return words
        val firstReading=leader.py.orEmpty().replace(" ","")
        // Preserve a recognized native one-edit leader over a more frequent
        // but two-edit alternative. Sentence context remains useful evidence.
        val anchor=leader.n==letters.length&&Lexicon.spellingWordFrequency(firstReading,leader.w)>0&&
            SpellingAssist.repairDistance(letters,firstReading)==1
        val slots=words.indices.filter {(!anchor||it!=0)&&words[it].n==letters.length&&words[it].correction&&!words[it].fuzzy&&!words[it].secondaryRepair}
        if(slots.size<2)return words
        data class Evidence(val candidate:Cand,val priority:Int)
        val evidence=slots.map {index->
            val c=words[index]
            val reading=c.py.orEmpty().replace(" ","").replace("'","")
            val frequency=Lexicon.spellingWordFrequency(reading,c.w)
            val cost=SpellingAssist.repairDistance(letters,reading)
            Evidence(c,if(frequency>0&&cost in 1..2)frequency-8*(cost-1) else Int.MIN_VALUE)
        }
        // Only verified full spellings may trigger a reordering of native corrections.
        if(evidence.none {it.priority!=Int.MIN_VALUE&&it.candidate.nativeChoice?.raw==it.candidate.py.orEmpty().replace(" ","")})return words
        val ranked=evidence.sortedByDescending {it.priority}
        return words.toMutableList().apply {slots.forEachIndexed {i,index->this[index]=ranked[i].candidate}}
    }
    @Volatile internal var lastReusedRepairQueries=0;private set
    internal data class RepairWork(val variants:Int,val originalEvents:Int,val plannedEvents:Int,val sentEvents:Int)
    @Volatile internal var lastRepairWork=RepairWork(0,0,0,0);private set
    private var sentEvents=0
    // The bundled bridge is optional and must match pinned runtime fingerprints.
    internal var nativeBatchAddon:File?=null
    @Volatile internal var nativeBatchEnabled=false
    @Volatile internal var batchPrimaryPrefix=true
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
        PhraseAbbreviations.load(ctx)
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
    // A burst can end just after a complete spelling. Batch only the part
    // a query for the prefix itself could already send. The separator and
    // any unfinished tail still go through the ordinary key path.
    private fun primaryPrefix(raw:String):String? {
        if(raw.length>128 || raw.length-input.length<3 || raw.first() in "iuv")return null
        val separator=raw.indexOf('\'')
        val end=if(separator<0)raw.lastIndex else separator
        if(end-input.length<2)return null
        return raw.substring(0,end).takeIf(::canBatch)
    }
    private fun prepare(raw:String,current:()->Boolean = {true},restoreMixed:Boolean=false,primary:Boolean=false) {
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
            val target=when {
                !nativeBatchEnabled || raw.length-input.length<2 || !raw.startsWith(input) -> null
                (restoreMixed && input.isEmpty()) || canBatch(raw) -> raw
                primary && batchPrimaryPrefix -> primaryPrefix(raw)
                else -> null
            }
            if(target!=null) {
                checkCurrent()
                val suffix=target.substring(input.length)
                when(nativeBatchAppend?.invokeInt(arrayOf(input,suffix)) ?: 0) {
                    1 -> {sentEvents++;input=target}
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
        lastSecondaryRepairCount=0
        lastBackfillRepairCount=0
        lastGuardedSwapSpellings=emptyList()
        lastRepairSpellings=emptyList()
        lastRetainedCompoundWork=longArrayOf(0,0,0)
        if(!current()) throw java.util.concurrent.CancellationException()
        if(fuzzy!=Lexicon.fuzzyRules || correctionFlags!=SpellingAssist.correctionFlags) configure(Lexicon.fuzzyRules)
        val raw=keys.joinToString("")
        val letters=raw.replace("'","")
        val count=letters.length
        val literal=Cand(raw,count,null,-100f)
        val repeated=Lexicon.repeatedInitialCandidates(raw)
        if(repeated.isNotEmpty())return@native HanReadings.complete(repeated+literal,keys)
        val display=Lexicon.streamingDisplay(keys)
        prepare(raw,current,primary=onPrimary!=null)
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
                    // Preedit describes the leading path, not every candidate:
                    // e.g. "fa n" may also offer the complete syllable "fan".
                    // Prefer a candidate's verified whole spelling before using
                    // that path's prefix boundary (also protects polyphones).
                    val fullReading=if(estimated<queryLength)HanReadings.resolve(c.text,queryLetters,parts)else null
                    val exactWhole=fullReading?.replace(" ","")?.replace("'","")==queryLetters
                    val reading=if(exactWhole)fullReading!! else HanReadings.resolve(c.text,queryLetters.take(estimated),parts)
                    val end=if(exactWhole)queryLength else estimated
                    val consumed=if(query!=source && end==queryLength)length else minOf(end,length)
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
        val completions = if (displayParts.size <= 2) Lexicon.trailingSyllableCandidates(raw) else emptyList()
        // Reuse the first native word to resolve homophones in one mixed
        // reading. Keep the dictionary objects and any learned precedence.
        var trailing = completions
        fun preferNativeHomophone(first:Cand?) {
            val lead=completions.firstOrNull() ?: return
            if(first==null || first.w==lead.w || lead.e?.user!=false || lead.score!=lead.e.sc.toFloat() ||
                !EnglishInput.fullAndInitial(raw,lead))return
            val match=completions.firstOrNull { it.w==first.w && it.py==lead.py && it.e?.user==false } ?: return
            trailing=listOf(match)+completions.filterNot {it===match}
        }
        val fixedPair=if("n-l" in Lexicon.fuzzyRules && displayParts.size==2)
            Lexicon.exactNlPair(raw,displayParts) else null
        fun withCompletions(nativeWords: List<Cand>): List<Cand> {
            // Apply only at presentation time, for primary, final and expanded
            // pages alike. Keep the original decoder and repair budget intact.
            val words=if(fixedPair!=null && nativeWords.none {it.w==fixedPair.w})
                listOf(fixedPair)+nativeWords else nativeWords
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
        val firstBatch=if(onPrimary!=null)collect(raw,raw,12) else collect(raw,raw,if(includeShort)512 else 48)
        preferNativeHomophone(firstBatch.firstOrNull())
        if(onPrimary!=null)onPrimary(withCompletions(merge(sortNative(firstBatch)))+literal)
        if(!current()) throw java.util.concurrent.CancellationException()
        val original=merge(sortNative(if(onPrimary!=null) firstBatch+collect(raw,raw,36,12) else firstBatch))
        val result=original.toMutableList()
        val secondaryRepairs=ArrayList<Cand>()
        val backfillRepairs=ArrayList<Cand>()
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
            val supported=generated.filter {Lexicon.spellingFrequency(it)>0||
                SpellingAssist.lowFrequencyFallback&&Lexicon.lowFrequencySpellingScore(it)>0}
            val baseVariants=(supported+extra+boundary).distinct().take(12)
            // A fully spelled inferred sentence keeps its original leader, but
            // may still offer one direct swap. Read only a spare query slot and
            // accept verified whole dictionary words from that optional page.
            val guarded=if(guardedSentenceSwaps&&protectedPhrase&&first!=null&&first.n==count&&!first.correction&&
                !Lexicon.knownWord(first.w)&&SpellingAssist.correctionFlags and 2!=0&&baseVariants.size<12)
                SpellingAssist.transpositions(raw).filter{it in generated&&it !in baseVariants&&SpellingAssist.repairDistance(raw,it)==1}.take(1)
                else emptyList()
            val variants=(baseVariants+guarded+if(protectedPhrase)emptyList() else generated).distinct().take(12)
            lastRepairSpellings=variants
            lastGuardedSwapSpellings=guarded.filter{it in variants}
            val startInput=input
            fun work(order:List<Int>):Int {
                var previous=startInput;var total=0
                for(index in order){total+=editEvents(previous,variants[index]);previous=variants[index]}
                return total+editEvents(previous,raw)
            }
            val originalOrder=variants.indices.filter { !reuseRepairQueries || variants[it] !in decodedRepairs }
            val queryOrder=if(orderRepairQueries)repairOrder(startInput,originalOrder.map {variants[it]},raw).map {originalOrder[it]} else originalOrder
            val matches=arrayOfNulls<Cand>(variants.size)
            val secondary=arrayOfNulls<List<Cand>>(variants.size)
            val backfill=arrayOfNulls<List<Cand>>(variants.size)
            fun remember(index:Int,decoded:List<Cand>) {
                val variant=variants[index]
                val page=if(variant in lastGuardedSwapSpellings)decoded.filterIndexed {index,c->c.n==count&&c.correction&&!c.fuzzy&&
                    c.py.orEmpty().replace(" ","")==variant&&
                    (Lexicon.knownWord(c.w)||guardedCompoundSwap&&index==0&&compoundSwapEvidence(c,raw,variant))&&
                    c.nativeChoice?.raw==variant&&c.nativeChoice?.source==raw}else decoded
                val first=page.firstOrNull {it.n==count&&it.py.orEmpty().replace(" ","")==variant}
                    ?: page.firstOrNull {it.n==count}
                matches[index]=first
                if(expandRepairHomophones) {
                    val eligible=page.asSequence().filter {c->
                    c.w!=first?.w&&c.n==count&&c.correction&&!c.fuzzy&&
                        c.py.orEmpty().replace(" ","")==variant&&Lexicon.knownWord(c.w)
                    }.distinctBy {it.w}.take(if(backfillRepairHomophones)4 else 2).toList()
                    secondary[index]=eligible.take(2)
                    backfill[index]=eligible.drop(2)
                }
            }
            for(index in variants.indices)if(index !in originalOrder) {
                val variant=variants[index]
                val decoded=decodedRepairs.getValue(variant)
                remember(index,decoded)
                lastReusedRepairQueries++
            }
            val at=sentEvents
            for(index in queryOrder) {
                if(!current()) throw java.util.concurrent.CancellationException()
                val variant=variants[index]
                prepare(variant,current)
                val decoded=collect(variant,raw,12)
                remember(index,decoded)
            }
            prepare(raw,current)
            lastRepairWork=RepairWork(variants.size,work(originalOrder),work(queryOrder),sentEvents-at)
            // Preserve the original variant priority and first-word deduplication.
            for(alternative in matches.filterNotNull())if(repairs.none {it.w==alternative.w})repairs.add(alternative)
            secondary.filterNotNull().forEach {secondaryRepairs.addAll(it)}
            backfill.filterNotNull().forEach {backfillRepairs.addAll(it)}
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
                c.nativeChoice?.raw==c.py.orEmpty().replace(" ","")&&Lexicon.knownWord(c.w)&&
                !(SpellingAssist.lowFrequencyFallback&&Lexicon.lowFrequencySpellingScore(c.nativeChoice?.raw.orEmpty())>0)}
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
        // Reuse objects from the already-read twelve-item pages. Never re-query
        // or let optional homophones displace the primary decoder's word order.
        fun appendHomophone(c:Cand,backfill:Boolean) {
            if(!current())throw java.util.concurrent.CancellationException()
            if(lastSecondaryRepairCount>=24)return
            val old=result.indexOfFirst {it.w==c.w}
            if(old>=0&&result[old].n>=count)return
            if(old>=0)result.removeAt(old)
            val at=result.indexOfFirst {it.n<count}.let {if(it<0)result.size else it}
            result.add(at,Cand(c.w,c.n,c.e,c.score,c.abbr,c.py,c.mask,c.sentence,c.fuzzy,c.inputDisplay,c.nativeChoice,c.correction,secondaryRepair=true,repairBackfill=backfill))
            lastSecondaryRepairCount++
            if(backfill)lastBackfillRepairCount++
            check(lastSecondaryRepairCount<=24)
        }
        // Preserve all legacy slots first. Fill only their unused global budget
        // from the same twelve-item pages; no extra native query or promotion.
        for(c in secondaryRepairs)appendHomophone(c,false)
        val filled=fillSpareHomophones(raw,result,backfillRepairs,24-lastSecondaryRepairCount,current)
        lastBackfillRepairCount=filled.count{it.repairBackfill}
        lastSecondaryRepairCount+=lastBackfillRepairCount
        check(lastSecondaryRepairCount<=24)
        if(filled!==result){result.clear();result.addAll(filled)}
        val final=if(keys.all{it.length==1}&&"'" !in keys)withRetainedCompound(raw,lastRepairSpellings,result,current)else result
        HanReadings.complete(withCompletions(final)+literal,keys)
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

    // Only for restoring an already displayed native choice. One internal
    // initial, otherwise full syllables with an optional unfinished final.
    // Check the choice's own raw spelling, never the longer live composition.
    private fun mixedRestore(raw:String,reading:String):Boolean {
        if(!Lexicon.ready || raw.length !in 5..16 || raw.any {it !in 'a'..'z'})return false
        val parts=reading.split(' ')
        if(parts.size !in 3..5 || !parts.all(Lexicon::isCompleteSyllable))return false
        for(i in 1 until parts.lastIndex) {
            if(parts[i].length<2 || parts[i].first() in "aeoiuv")continue
            val prefix=parts.take(i).joinToString("")+parts[i].first()+parts.subList(i+1,parts.lastIndex).joinToString("")
            if(raw.length>prefix.length && raw.startsWith(prefix) && parts.last().startsWith(raw.substring(prefix.length)))return true
        }
        return false
    }

    /** The native selected preedit is authoritative for how many keys a word eats. */
    fun consume(c:Cand,learn:Boolean,restoreFirst:Boolean=false,timing:((String)->Unit)?=null):Int = native {
        timing?.invoke("consumeStart")
        val choice=c.nativeChoice!!
        val fullRepair=c.correction && c.n==choice.source.count {it!='\''} &&
            SpellingAssist.wordCost(choice.source,c.py.orEmpty())<=24
        val raw=if(fullRepair)c.py.orEmpty().replace(" ","") else choice.raw
        // A cancelled repair can leave a different suffix on the owner
        // thread. Replaying a complete spelling in one supported batch avoids
        // decoding every intermediate backspace. Still select by text and
        // confirm the consumed length from the native preedit.
        val before=input
        val eligible=restoreFirst && !learn && nativeBatchEnabled && choice.schema=="fcitx/pinyin" &&
            !c.correction && !c.abbr && !c.fuzzy && c.n==raw.length && choice.source==raw &&
            raw.isNotEmpty() && raw.first() !in "iuv"
        val edits=if(eligible)editEvents(before,raw) else 0
        // Cancellation can also leave an empty buffer or only a prefix. A
        // normal prepare already batches full spellings in those two states.
        val standard=edits>=2 && canBatch(raw)
        val mixed=edits>=2 && !standard && mixedRestore(raw,c.py.orEmpty())
        val replay=mixed || (standard && !raw.startsWith(before) && edits<raw.length)
        if(timing!=null && before!=raw)timing("consumeInputDiffers")
        if(replay) {
            timing?.invoke("consumeBatchRestore")
            if(mixed && timing!=null) {
                timing("consumeMixedRestore")
                timing(when {
                    before.isEmpty() -> "consumeFromEmpty"
                    raw.startsWith(before) -> "consumeFromPrefix"
                    else -> "consumeFromVariant"
                })
            }
            Fcitx.resetInputContext()
            input=""
        }
        val n=selectLength(c,raw,learn,timing,replay,mixed)
        if(!replay || n==raw.length)return@native n
        // A rebuilt page can differ. Retry the original transition before
        // accepting any shorter consumption or reporting a missing item.
        timing?.invoke("consumeRetry")
        prepare(before)
        selectLength(c,raw,learn,null)
    }
    private fun selectLength(c:Cand,raw:String,learn:Boolean,timing:((String)->Unit)?,retryMissing:Boolean=false,mixed:Boolean=false):Int {
        prepare(raw,restoreMixed=mixed)
        timing?.invoke("consumePrepared")
        if(mixed && Fcitx.preedit.filter {it in 'a'..'z'}!=raw)return 0
        val list=Fcitx.getFcitxCandidates(0,512).orEmpty()
        timing?.invoke("consumeFetched")
        val index=list.indexOfFirst {it.text==c.w}
        if(index<0 && retryMissing)return 0
        check(index>=0) {"Native candidate is no longer available"}
        Fcitx.committed=""
        Fcitx.setCapabilityFlags(if(learn) 0 else SENSITIVE)
        return try {
            check(Fcitx.selectCandidate(index));Fcitx.flush()
            val remaining=if(Fcitx.committed.isNotEmpty()) "" else Fcitx.preedit.filter {it in 'a'..'z'}
            val n=raw.count {it!='\''}-remaining.length
            check(n>0) {"Native candidate did not consume input"}
            if(c.nativeChoice!!.schema=="fcitx/glide") check(n==raw.count {it!='\''}) {"Alternate glide candidate did not consume its full spelling"}
            if(learn) Fcitx.saveFcitxState()
            if(c.nativeChoice!!.source!=raw && n==raw.count {it!='\''}) c.nativeChoice!!.source.count {it!='\''} else n
        } finally {
            Fcitx.setCapabilityFlags(SENSITIVE);Fcitx.resetInputContext();Fcitx.flush();input=""
            timing?.invoke("consumeEnd")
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
