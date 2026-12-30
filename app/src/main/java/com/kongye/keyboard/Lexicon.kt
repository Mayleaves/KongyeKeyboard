package com.kongye.keyboard

import android.content.Context
import java.io.File
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.min

/** 一条字或词。p 是去掉分隔的拼音字母，syl 是音节，ini 是每个音节的首字母（简拼用） */
class Entry(val syl: Array<String>, val w: String, val sc: Int, val user: Boolean = false) {
    val p: String = syl.joinToString("")
    val ini: String = String(CharArray(syl.size) { syl[it][0] })
    val key: String get() = "$w\t$p"
}

class RimeChoice(val schema: String, val raw: String, val source: String = raw)

/**
 * 候选：n 是它吃掉了多少个输入键；abbr 表示按简拼匹配；
 * fix 表示是纠错出来的，py 是要显示的拼音（音节间空格），mask 标出 py 里打错的字母（标红）
 */
class Cand(
    val w: String, val n: Int, val e: Entry?, val score: Float,
    val abbr: Boolean = false, val py: String? = null, val mask: BooleanArray? = null,
    /** 由几个词拼成的整句，选中后记成新词 */
    val sentence: Boolean = false,
    /** 按模糊音换了读音才对上的（拼音显示不按它的读音来） */
    val fuzzy: Boolean = false,
    val inputDisplay: String? = null,
    val nativeChoice: RimeChoice? = null,
    val correction: Boolean = false,
    /** Additional same-page homophone; only bounded verified alternatives may move forward. */
    internal val secondaryRepair: Boolean = false,
    /** Uses spare homophone slots after legacy choices; never participates in promotion. */
    internal val repairBackfill: Boolean = false,
) {
    val fix get() = mask != null
    val verifiedSentenceRepair get() = correction && nativeChoice?.let {
        (it.schema == "kongye_26" || it.schema.startsWith("fcitx/")) && it.raw != it.source
    } == true
}

/**
 * 拼音词库。词库文本由 tools/build_lexicon.py 从空叶阅读的 dict.db 生成，放在 assets/lexicon.txt。
 * 用户选词次数和自造词存在 filesDir/user_lexicon.txt。
 *
 * 输入用“键序列”表示：每个元素是一个键对应的字母集合（全键盘是一个字母，14 键两个，九键三四个），
 * "'" 是分词符。
 */
object Lexicon {
    @Volatile
    var ready = false
        private set

    private var sorted: Array<Entry> = emptyArray()
    private val prefixRanges=HashMap<String,IntRange>()
    private var rangeEntries:Array<Entry> = emptyArray()
    private val rangeExtras=ArrayList<Entry>()
    private var corrector: PinyinCorrection? = null
    private val candidateCache=object:LinkedHashMap<String,List<Cand>>(96,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,List<Cand>>?)=size>96
    }
    private fun rebuildRanges(buildCorrections:Boolean = true) {
        prefixRanges.clear();rangeEntries=sorted;rangeExtras.clear()
        for(i in sorted.indices) for(length in 1..min(3,sorted[i].p.length)) {
            val prefix=sorted[i].p.substring(0,length)
            prefixRanges[prefix]=prefixRanges[prefix]?.let {it.first..i} ?: i..i
        }
        corrector = if(buildCorrections) PinyinCorrection(sorted.map {it.p}) else null
        candidateCache.clear()
    }
    private val exact = HashMap<String, ArrayList<Entry>>()
    private val initials = HashMap<String, ArrayList<Entry>>()
    private val byHead = HashMap<Char, ArrayList<Entry>>()
    private var nativeOnly = false
    @Volatile private var compoundSpellings:Map<Int,List<String>> = emptyMap()
    private data class LowSpellings(val scores:Map<String,Int>,val heads:Map<String,List<String>>,val tails:Map<String,List<String>>,val buildNanos:Long)
    @Volatile private var lowSpellings=LowSpellings(emptyMap(),emptyMap(),emptyMap(),0)
    @Volatile internal var spellingRevision=0
        private set
    private val associationWords = HashMap<Char, List<String>>()

    /** Keep common dictionary entries for mixed-abbreviation completion and
     * reduplication after the native engine takes over the full dictionary.
     */
    @Synchronized fun compactForNative() {
        if (nativeOnly) return
        byHead.forEach { (head, entries) -> associationWords[head] = entries.filterNot { it.user }.map { it.w } }
        val single = exact.values.flatMap { entries -> entries.asSequence().filter { it.syl.size == 1 }.take(4).toList() }
        // A common word within one mixed spelling can fall below the global
        // frequency cutoff. Keep the first page for each full syllable + initial.
        val tailWords = HashSet<Entry>()
        for (bucket in initials.values) {
            val counts = HashMap<String, Int>()
            for (entry in bucket) {
                if (entry.syl.size != 2) continue
                val first = entry.syl[0]
                val kept = counts[first] ?: 0
                if (kept >= 6) continue
                counts[first] = kept + 1
                tailWords.add(entry)
            }
        }
        val phrases = sorted.filter { entry ->
            entry.user || entry.syl.size in 2..6 && entry.sc >= 49 || entry in tailWords || isReduplication(entry)
        }
        exact.clear()
        initials.clear()
        for (entry in (single + phrases).sortedByDescending { it.sc }) {
            exact.getOrPut(entry.p) { ArrayList() }.add(entry)
            if (entry.syl.size > 1) initials.getOrPut(entry.ini) { ArrayList() }.add(entry)
        }
        // Reuse retained fixed spellings; no full SymSpell index or personal boost.
        compoundSpellings=exact.mapNotNull {(spelling,entries)->
            spelling.takeIf {it.length in 3..17&&entries.any{e->!e.user&&e.syl.size>=2&&e.sc>=49}}
        }.groupBy {it.length}
        // A compact spelling-only backstop for words excluded by compaction.
        // No Entry objects, personal weights, deletion lattice or lowered cutoff.
        val lowStart=System.nanoTime()
        val lower=HashMap<String,Int>()
        val commonCompound=compoundSpellings.values.flatten().toHashSet()
        for(entry in sorted)if(!entry.user&&entry.syl.size==2&&entry.p.length in 4..17&&entry.p !in commonCompound)
            lower[entry.p]=maxOf(lower[entry.p] ?: 0,entry.sc)
        val lowOrder=lower.keys.sortedWith(compareByDescending<String>{lower.getValue(it)}.thenBy {it})
        val lowHeads=lowOrder.groupBy {it.take(2)};val lowTails=lowOrder.groupBy {it.takeLast(2)}
        lowSpellings=LowSpellings(lower,lowHeads,lowTails,System.nanoTime()-lowStart)
        spellingRevision++
        sorted = emptyArray(); rangeEntries = emptyArray(); rangeExtras.clear()
        prefixRanges.clear(); byHead.clear()
        corrector = null; candidateCache.clear(); nativeOnly = true
    }
    /** 单字 → 最常用的读音，手写候选显示拼音用 */
    private val charPy = HashMap<Char, String>()
    private val phrasePy = HashMap<String,String>()
    // Origin follows cached reading metadata even after personal entries are
    // cleared; a stale personal reading must never become fixed-word evidence.
    private val personalReadingMetadata=HashSet<String>()
    /** 所有词，分词用 */
    private val words = HashSet<String>()
    @Synchronized fun knownWord(text: String) = text in words
    /** Small fixed-word anchor page; personal entries never generate repairs. */
    @Synchronized internal fun repairAnchors(firstSound:String):List<Entry> =
        initials.filter{it.key.length==2&&it.key.firstOrNull()==firstSound.firstOrNull()}.values.flatten()
            .filter{!it.user&&it.sc>=49&&it.syl.size==2&&it.syl[0]==firstSound}
            .sortedWith(java.util.Comparator{a,b->java.lang.Integer.compare(b.sc,a.sc)})
            .distinctBy{it.p}.take(64)
    /** Fixed dictionary evidence for bounded spelling alternatives; no personal boost. */
    @Synchronized internal fun spellingFrequency(spelling:String):Int =
        exact[spelling].orEmpty().asSequence().filterNot {it.user}.maxOfOrNull {it.sc} ?: 0
    @Synchronized internal fun spellingWordFrequency(spelling:String,word:String):Int =
        exact[spelling].orEmpty().asSequence().filter { !it.user && it.w==word }.maxOfOrNull {it.sc} ?: 0
    @Volatile internal var lastRetainedCompoundChecks=0;private set
    /** Reuse retained fixed fragments only when the whole fixed phrase and its
     * canonical reading survived in the existing metadata. Never invent text. */
    @Synchronized internal fun retainedCompoundCandidates(spelling:String,current:()->Boolean):List<Cand> {
        lastRetainedCompoundChecks=0
        if(spelling.length !in 7..24||spelling.any{it !in 'a'..'z'})return emptyList()
        val parts=streamingDisplay(spelling.map(Char::toString)).split('\'')
        if(parts.size !in 4..6||parts.any{!isCompleteSyllable(it)})return emptyList()
        val reading=parts.joinToString(" ");val out=ArrayList<Cand>()
        fun pieces(sounds:List<String>)=exact[sounds.joinToString("")].orEmpty().filter {e->
            !e.user&&e.syl.toList()==sounds&&e.w.length==sounds.size&&e.w.all{it in '一'..'鿿'}
        }.take(4)
        for(cut in listOf(1,parts.size-1))for(a in pieces(parts.take(cut)))for(b in pieces(parts.drop(cut))) {
            if(!current())throw java.util.concurrent.CancellationException()
            lastRetainedCompoundChecks++
            val word=a.w+b.w
            if(word !in words||word in personalReadingMetadata||phrasePy[word]!=reading||userWords.any{it.w==word})continue
            out.add(Cand(word,spelling.length,null,minOf(a.sc,b.sc).toFloat(),py=reading))
        }
        check(lastRetainedCompoundChecks<=32)
        return out.sortedByDescending{it.score}.distinctBy{it.w}
    }
    internal fun compoundSpellings(length:Int):Sequence<String> {
        val snapshot=compoundSpellings
        return (length-1..length+1).asSequence().flatMap {snapshot[it].orEmpty().asSequence()}
    }
    internal fun lowFrequencySpellingScore(spelling:String):Int=lowSpellings.scores[spelling] ?: 0
    internal fun lowFrequencyIndexStats():LongArray=lowSpellings.let {longArrayOf(it.scores.size.toLong(),it.buildNanos)}
    internal fun lowFrequencyPool(raw:String):List<String> {
        if(raw.length !in 4..16)return emptyList()
        val data=lowSpellings
        fun matching(values:List<String>)=values.asSequence().take(2048).filter {kotlin.math.abs(it.length-raw.length)<=1}.take(256)
        return (matching(data.heads[raw.take(2)].orEmpty())+matching(data.tails[raw.takeLast(2)].orEmpty())).distinct().toList()
    }
    private var syllables: List<String> = emptyList()
    @Volatile internal var repairSyllables:SpellingAssist.SyllableIndex?=null
        private set
    private var sylSet: Set<String> = emptySet()
    // Publish the complete set and its prefixes together to the UI and decoder.
    private class DisplayTable(val syllables:Set<String>,val prefixes:Set<String>,val swaps:Set<String>)
    @Volatile private var displayTable = DisplayTable(emptySet(),emptySet(),emptySet())
    internal fun pinyinSyllables():List<String> = syllables
    internal fun isSyllablePrefix(part:String) = part in displayTable.prefixes
    internal fun isSwappedSyllable(part:String) = part in displayTable.swaps
    internal fun streamingDisplay(raw:String):String {
        val table=displayTable
        return PinyinSegmentation.display(raw,table.syllables,table.prefixes)
    }
    @Volatile var learningEnabled = true
        set(value) { synchronized(this) { if(field!=value){field=value;candidateCache.clear()} } }
    private val lastSelected = LinkedHashMap<String, Long>()
    private val userFreq = HashMap<String, Int>()
    private val userWords = ArrayList<Entry>()
    private var dirty = false
    private var userFile: File? = null

    fun load(ctx: Context, deferCorrections:Boolean = false) {
        learningEnabled=Prefs.of(ctx).getBoolean(Prefs.LEARN,true)
        if (ready) return
        loadFrom(ctx.assets.open("lexicon.txt"), File(ctx.filesDir, "user_lexicon.txt"), deferCorrections)
        InputPhrases.load(ctx)
    }

    @Synchronized fun loadReadings(file: File) {
        file.forEachLine { line ->
            val fields = line.split('\t')
            if (fields.size == 2 && fields[0].length == 1) charPy[fields[0][0]] = fields[1]
        }
    }

    /** Keep previously learned personal phrases when upgrading to Rime. */
    @Synchronized fun userCandidates(keys: List<String>, abbr: Boolean): List<Cand> {
        if(!learningEnabled)return emptyList()
        val (sets, marks) = split(keys)
        return userWords.filter { e ->
            (e.p.length == sets.size && fitsSets(e.p, sets, sets.size) && fitsMarks(e, sets.size, marks)) ||
                (abbr && marks.isEmpty() && e.ini.length == sets.size && fitsSets(e.ini, sets, sets.size)) ||
                (keys.all {it.length==1} && marks.isEmpty() && SpellingAssist.matchesCompleteReading(keys.joinToString(""),e.syl.joinToString(" ")))
        }.filter {it.key in userFreq}.sortedWith(compareByDescending<Entry> {userFreq[it.key] ?: 0}.thenByDescending {lastSelected[it.key] ?: 0}).take(4).map { e ->
            Cand(e.w, sets.size, e, 100f, py = e.syl.joinToString(" "))
        }
    }

    /** 拆出来是为了能在电脑上用 JVM 直接测引擎（tools/engine_check） */
    fun loadFrom(input: InputStream, uf: File?, deferCorrections:Boolean = false) {
        if (ready) return
        synchronized(this) {
            if (ready) return
            val list = ArrayList<Entry>(72000)
            input.bufferedReader().use { br ->
                val loaded = br.readLine().split(' ').filter { it.isNotEmpty() }
                repairSyllables = loaded.takeIf {it.isNotEmpty()}?.let {SpellingAssist.SyllableIndex(it)}
                syllables = loaded
                sylSet = HashSet(syllables)
                val prefixes=buildSet {
                    for(s in sylSet) for(n in 1..s.length) add(s.take(n))
                }
                // Display hints only. No dictionary search on the input thread.
                val swaps=buildSet {
                    for(s in sylSet)if(s.length in 3..6)for(i in 0 until s.lastIndex) {
                        val variant=s.substring(0,i)+s[i+1]+s[i]+s.substring(i+2)
                        if(variant !in prefixes)add(variant)
                    }
                }
                displayTable=DisplayTable(sylSet,prefixes,swaps)
                br.forEachLine { line ->
                    val a = line.indexOf(' ')
                    val b = line.indexOf(' ', a + 1)
                    if (a > 0 && b > a) {
                        val syl = line.substring(0, a).split('\'').toTypedArray()
                        list.add(Entry(syl, line.substring(a + 1, b), line.substring(b + 1).trim().toIntOrNull() ?: 0))
                    }
                }
            }
            userFile = uf
            if (uf != null && uf.exists()) {
                runCatching {
                    uf.forEachLine { line ->
                        val f = line.split('\t')
                        if (f.size < 4) return@forEachLine
                        val cnt = f[3].toIntOrNull() ?: return@forEachLine
                        if (f[0] == "P") {
                            val e = Entry(f[2].split('\'').toTypedArray(), f[1], 40, user = true)
                            userWords.add(e)
                            list.add(e)
                            userFreq[e.key] = cnt
                            lastSelected[e.key]=f.getOrNull(4)?.toLongOrNull() ?: 0L
                        } else {
                            userFreq["${f[1]}\t${f[2]}"] = cnt
                            lastSelected["${f[1]}\t${f[2]}"]=f.getOrNull(4)?.toLongOrNull() ?: 0L
                        }
                    }
                }
            }
            // 单字读音：同一个字取分数最高的读音
            val best = HashMap<Char, Entry>()
            for (e in list) if (e.w.length == 1) {
                val old = best[e.w[0]]
                if (old == null || e.sc > old.sc) best[e.w[0]] = e
            } else words.add(e.w)
            for ((ch, e) in best) charPy[ch] = e.p
            val bestPhrase=HashMap<String,Entry>()
            for(e in list)if(e.w.length>1 && (bestPhrase[e.w]?.sc ?: Int.MIN_VALUE)<e.sc)bestPhrase[e.w]=e
            for((word,entry) in bestPhrase) {
                phrasePy[word]=entry.syl.joinToString(" ")
                if(entry.user)personalReadingMetadata.add(word)
            }
            list.sortWith(compareBy<Entry> { it.p }.thenByDescending { it.sc })
            sorted = list.toTypedArray()
            PhraseAbbreviations.indexDictionary(sorted)
            for (e in sorted) {
                exact.getOrPut(e.p) { ArrayList(2) }.add(e)
                if (e.w.length > 1) {
                    initials.getOrPut(e.ini) { ArrayList(4) }.add(e)
                    byHead.getOrPut(e.w[0]) { ArrayList(8) }.add(e)
                }
            }
            val bySc = Comparator<Entry> { x, y -> y.sc - x.sc }
            exact.values.forEach { it.sortWith(bySc) }
            initials.values.forEach { it.sortWith(bySc) }
            for ((k, v) in byHead) {
                v.sortWith(bySc)
                if (v.size > 800) byHead[k] = ArrayList(v.subList(0, 800))
            }
            rebuildRanges(buildCorrections=!deferCorrections)
            spellingRevision++
            ready = true
        }
    }

    private fun boost(e: Entry): Float {
        if(!learningEnabled)return 0f
        val c = userFreq[e.key] ?: return 0f
        return min(28f, 7f * log2(1f + c))
    }

    private fun lowerBound(s: String): Int {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid].p < s) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** 键序列 → 字母集合列表和分词位置 */
    fun split(keys: List<String>): Pair<List<String>, List<Int>> {
        val sets = ArrayList<String>()
        val marks = ArrayList<Int>()
        for (k in keys) {
            if (k == "'") { if (sets.isNotEmpty() && marks.lastOrNull() != sets.size) marks.add(sets.size) } else sets.add(k)
        }
        return sets to marks
    }

    /** 兼容旧接口：字符串里的 ' 是分词符 */
    fun splitMarks(raw: String): Pair<String, List<Int>> {
        val (sets, marks) = split(raw.map { it.toString() })
        return sets.joinToString("") to marks
    }

    private fun fitsMarks(e: Entry, k: Int, marks: List<Int>): Boolean {
        if (marks.isEmpty()) return true
        for (m in marks) {
            if (m >= k) continue
            var acc = 0
            var ok = false
            for (x in e.syl) { acc += x.length; if (acc == m) { ok = true; break }; if (acc > m) break }
            if (!ok) return false
        }
        return true
    }

    private fun fitsSets(p: String, sets: List<String>, k: Int): Boolean {
        for (i in 0 until k) if (sets[i].indexOf(p[i]) < 0) return false
        return true
    }

    fun candidates(raw: String, abbr: Boolean = true): List<Cand> = candidates(raw.map { it.toString() }, abbr)

    private fun isTypedInitial(token:String) =
        token.length==1 && token[0] in "bpmfdtnlgkhjqxrzcsyw" || token in listOf("zh","ch","sh")

    internal fun isCompleteSyllable(token:String) = token in sylSet && !isTypedInitial(token)

    /** First paint only. A long inferred phrase can precede a common full
     * word until the native repair pages finish. */
    internal fun earlySwap(keys:List<String>,raw:String,page:List<Cand>):Cand? {
        val head=page.firstOrNull() ?: return null
        if(SpellingAssist.correctionFlags and 2==0 || raw.length !in 5..12 ||
            keys.size!=raw.length || keys.any {it.length!=1 || it[0] !in 'a'..'z'} ||
            head.n!=raw.length || head.w.length<4 || head.e!=null || head.fuzzy ||
            head.py.isNullOrEmpty() || head.py.replace(" ","")==raw)return null
        // A corrected native phrase is normally left alone. A repeated
        // syllable supplies extra evidence: the first half is already exact
        // and one adjacent swap restores its copy in the second half.
        val repeated=head.correction
        if(repeated) {
            val source=head.nativeChoice ?: return null
            if(head.abbr || source.schema!="fcitx/pinyin" || source.raw!=raw || source.source!=raw ||
                !swappedRepeat(raw))return null
        }
        if(fixedSwapWord(head.w))return null
        val parts=streamingDisplay(keys).split('\'')
        if(!repeated && (parts.count(::isTypedInitial)<2 || parts.none {it.length>=2 && isCompleteSyllable(it)}))return null
        val spelling=SpellingAssist.transpositions(raw).singleOrNull {spellingFrequency(it)>0} ?: return null
        val entry=uniqueSwapEntry(raw,spelling,repeated) ?: return null
        if(repeated && (entry.syl.size!=2 || !isReduplication(entry) || !raw.startsWith(entry.syl[0])))return null
        val reading=entry.syl.joinToString(" ")
        // An inferred extra syllable after this very word isn't a competing
        // one-swap spelling. Leave that longer suggestion in its own slot.
        if(page.any {c->
            if(c.n!=raw.length)return@any false
            if(c.e!=null || c.py?.replace(" ","")==raw)return@any true
            if(repeated)return@any c.fuzzy || c.abbr || (!c.correction && !c.py.isNullOrBlank()) ||
                fixedSwapWord(c.w)
            val extendsSwap=c.correction && !c.fuzzy && c.w.length>entry.w.length &&
                c.w.startsWith(entry.w) && c.py?.startsWith("$reading ")==true
            c.correction && !extendsSwap && fixedSwapWord(c.w)
        })return null
        // A native correction with the same text can consume only a prefix.
        // Replace only that weaker reading, never a literal or a full choice.
        if(entry.syl.size>=head.w.length || page.any {it.w==entry.w &&
                (it.n>=raw.length || !it.correction || it.py!=reading || it.e!=null)})return null
        return Cand(entry.w,raw.length,entry,entry.sc.toFloat(),py=reading,
            inputDisplay=parts.joinToString("'"),correction=true)
    }

    // The native first page can expand an ambiguous boundary into a longer
    // correction. Prefer a single transposition across that boundary only
    // with a clearly stronger, unambiguous full dictionary match. This is
    // a first-paint hint only, never an input to final scoring.
    internal fun earlyBoundarySwap(keys:List<String>,raw:String,page:List<Cand>):Cand? {
        if(SpellingAssist.correctionFlags and 2==0 || raw.length !in 5..12 || keys.size!=raw.length ||
            raw.any {it !in 'a'..'z'})return null
        val head=page.firstOrNull() ?: return null
        val reading=head.py ?: return null
        if(!head.correction || head.abbr || head.fuzzy || head.e!=null || head.n!=raw.length ||
            head.w.length!=2 || reading.replace(" ","").length<=raw.length ||
            head.nativeChoice?.schema!="fcitx/pinyin" || head.nativeChoice.source!=raw)return null
        if(page.any {it.n==raw.length && (it.e!=null || it.py?.replace(" ","")==raw)})return null
        val score=spellingWordFrequency(reading.replace(" ",""),head.w)
        var best:Entry?=null
        for(cut in 2..raw.length-2) {
            val left=raw.substring(0,cut-1)+raw[cut]
            if(!isCompleteSyllable(left))continue
            val right=raw[cut-1]+raw.substring(cut+1)
            if(!isCompleteSyllable(right))continue
            val entry=uniqueSwapEntry(raw,left+right,false) ?: continue
            if(entry.syl.size!=2 || entry.syl[0]!=left || entry.syl[1]!=right ||
                entry.sc<60 || entry.sc<score+10)continue
            if(best!=null)return null
            best=entry
        }
        val entry=best ?: return null
        if(page.any {it.w==entry.w})return null
        return Cand(entry.w,raw.length,entry,entry.sc.toFloat(),py=entry.syl.joinToString(" "),correction=true)
    }

    // If the decoder split a mistyped last syllable into two, show one
    // verified dictionary alternative without displacing the native leader.
    internal fun earlyCompoundAlternative(keys:List<String>,raw:String,page:List<Cand>,
                                          current:()->Boolean):Cand? {
        if(!FcitxEngine.retainedCompoundBackstop || SpellingAssist.correctionFlags and 2==0 ||
            raw.length !in 7..24 || keys.size!=raw.length || keys.any {it.length!=1 || it[0] !in 'a'..'z'})return null
        val first=page.firstOrNull() ?: return null
        val source=first.nativeChoice ?: return null
        if(first.n!=raw.length || first.w.length !in 5..7 || first.e!=null || first.abbr ||
            first.correction || first.fuzzy || source.schema!="fcitx/pinyin" ||
            source.raw!=raw || source.source!=raw)return null
        val parts=first.py?.split(' ') ?: return null
        if(parts.size!=first.w.length || parts.joinToString("")==raw)return null
        val prefix=parts.dropLast(2).joinToString("")
        if(!raw.startsWith(prefix) || raw.length-prefix.length !in 3..6 ||
            isCompleteSyllable(raw.drop(prefix.length)))return null
        if(page.any {it.n==raw.length && (it.e!=null || it.abbr || it.fuzzy ||
                it.py?.replace(" ","")==raw || knownWord(it.w))})return null
        val spelling=SpellingAssist.transpositions(raw).singleOrNull {
            it.startsWith(prefix) && isCompleteSyllable(it.drop(prefix.length))
        } ?: return null
        val hit=retainedCompoundCandidates(spelling,current).singleOrNull() ?: return null
        if(hit.py!=(parts.dropLast(2)+spelling.drop(prefix.length)).joinToString(" ") ||
            page.any {it.w==hit.w})return null
        return Cand(hit.w,raw.length,null,hit.score,py=hit.py,correction=true)
    }

    private fun swappedRepeat(raw:String):Boolean {
        if(raw.length%2!=0)return false
        val mid=raw.length/2
        val i=(0 until mid).firstOrNull {raw[it]!=raw[mid+it]} ?: return false
        return i+1<mid && raw[i]==raw[mid+i+1] && raw[i+1]==raw[mid+i] &&
            raw.regionMatches(i+2,raw,mid+i+2,mid-i-2) &&
            isCompleteSyllable(raw.take(mid)) && !isCompleteSyllable(raw.drop(mid))
    }

    // An actual personal match is protected by c.e above. A synthesized
    // phrase merely sharing its text must not become fixed dictionary evidence.
    @Synchronized private fun fixedSwapWord(word:String)=
        word in words && word !in personalReadingMetadata

    @Synchronized private fun uniqueSwapEntry(raw:String,spelling:String,repeated:Boolean):Entry? {
        if(!exact[raw].isNullOrEmpty())return null
        // The same spelling bucket can contain learned homophones. Neither
        // promote them nor discard an unrelated, unambiguous built-in word.
        val entries=exact[spelling]?.filterNot {it.user} ?: return null
        val score=entries.maxOfOrNull {it.sc} ?: return null
        if(score<49)return null
        // A repeated spelling alone cannot disambiguate close homophones
        // (想想 / 想象). Defer these to the sentence decoder.
        if(repeated && entries.count {score-it.sc<10}!=1)return null
        return entries.singleOrNull {it.sc==score}?.takeIf {it.syl.size in 2..3 &&
            it.w.length==it.syl.size && it.w.all {ch->ch in '一'..'鿿'} && it.syl.all(::isCompleteSyllable)}
    }

    /** Use the small retained single-character bucket only when a decoder
     * cannot fill the first four slots. Never synthesize a learned entry. */
    @Synchronized internal fun fixedSingles(raw:String):List<Cand> =
        exact[raw].orEmpty().asSequence().filter { !it.user && it.syl.size==1 &&
            it.w.length==1 && it.w[0] in '一'..'鿿' }.take(4)
            .map { Cand(it.w,raw.length,it,it.sc.toFloat(),py=raw) }.toList()

    private fun isReduplication(entry:Entry) =
        entry.syl.size in 2..8 && entry.w.length == entry.syl.size &&
            entry.w.all { it == entry.w[0] } && entry.syl.all { it == entry.syl[0] }

    /** Extend dictionary reduplications past the length stored in the lexicon. */
    @Synchronized
    fun repeatedInitialCandidates(raw:String):List<Cand> {
        if(raw.length<5 || !isTypedInitial(raw.take(1)) || raw.any {it!=raw[0]})return emptyList()
        val seeds=(min(8,raw.length) downTo 2).asSequence().flatMap {length->initials[raw.take(length)].orEmpty().asSequence()}
            .filter(::isReduplication)
            .distinctBy {it.w[0]}.take(4).toList()
        return seeds.map {entry->
            Cand(entry.w.take(1).repeat(raw.length),raw.length,null,entry.sc.toFloat(),
                abbr=true,py=List(raw.length) {entry.syl[0]}.joinToString(" "))
        }
    }

    /** A fuzzy n/l search can prune the literal two-syllable phrase on both
     * native pages. Only use a unique common fixed entry for these boundaries.
     * Never infer a split across an explicit separator or use personal weights. */
    @Synchronized internal fun exactNlPair(raw:String,parts:List<String>):Cand? {
        if(parts.size!=2 || parts.any {!isCompleteSyllable(it) || it.first() !in "nl"})return null
        val letters=parts[0]+parts[1]
        if(raw!=letters && raw!=parts[0]+"'"+parts[1])return null
        val e=exact[letters]?.singleOrNull {
            !it.user && it.sc>=49 && it.syl.size==2 && it.syl[0]==parts[0] && it.syl[1]==parts[1] &&
                it.w.length==2 && it.w.all {ch->ch in '一'..'鿿'}
        } ?: return null
        return Cand(e.w,letters.length,e,e.sc.toFloat(),py=parts.joinToString(" "))
    }

    /** Match a two-syllable word while its second syllable is still being typed. */
    @Synchronized
    fun trailingSyllableCandidates(raw: String): List<Cand> {
        val letters = raw.replace("'", "")
        if (letters.length !in 2..11 || raw.count { it == '\'' } > 1) return emptyList()
        val candidates = ArrayList<Cand>()
        for (split in minOf(6, letters.lastIndex) downTo 1) {
            if ('\'' in raw && raw.indexOf('\'') != split) continue
            val first = letters.substring(0, split)
            val tail = letters.substring(split)
            if (first !in sylSet || !isTypedInitial(tail.take(1))) continue
            val bucket = initials[first.take(1) + tail.take(1)].orEmpty()
            for (entry in bucket) {
                if (entry.syl.size != 2 || entry.syl[0] != first) continue
                val last = entry.syl[1]
                if (last.length <= tail.length || !last.startsWith(tail)) continue
                candidates.add(Cand(entry.w, letters.length, entry, entry.sc + boost(entry),
                    abbr = true, py = entry.syl.joinToString(" ")))
            }
        }
        return candidates.sortedByDescending { it.score }.distinctBy { it.w }.take(6)
    }

    /** Bounded dictionary coverage for pure initials omitted by native beam pruning.
     * This is an optional suffix of the native page, never a first-word override.
     */
    @Synchronized
    fun initialCoverageCandidates(tokens:List<String>,limit:Int,current:()->Boolean):List<Cand> {
        if(!ready || tokens.size !in 2..6 || tokens.any {!isTypedInitial(it)})return emptyList()
        val count=tokens.sumOf {it.length}
        return initials[tokens.joinToString("") {it.take(1)}].orEmpty().asSequence()
            .filter {entry ->
                if(!current())throw java.util.concurrent.CancellationException()
                entry.syl.size==tokens.size && tokens.indices.all {entry.syl[it].startsWith(tokens[it])}
            }
            .map {entry ->Cand(entry.w,count,entry,entry.sc+boost(entry),abbr=true,py=entry.syl.joinToString(" "))}
            .sortedByDescending {it.score}.distinctBy {it.w}.take(limit).toList()
    }

    /** Keep the longest verified prefix when the remaining keys cannot yet form a word. */
    @Synchronized
    fun mixedSyllableCandidates(tokens:List<String>,current:()->Boolean):List<Cand> {
        if(ready && tokens.size==2 && tokens.any(::isTypedInitial)) {
            val count=tokens.sumOf {it.length}
            return initials[tokens.joinToString("") {it.take(1)}].orEmpty().asSequence()
                .filter {entry ->
                    if(!current())throw java.util.concurrent.CancellationException()
                    tokens.indices.all {i ->
                        entry.syl[i]==tokens[i] || isTypedInitial(tokens[i]) && entry.syl[i].startsWith(tokens[i])
                    }
                }
                .map {entry -> Cand(entry.w,count,entry,entry.sc+boost(entry),abbr=true,py=entry.syl.joinToString(" "))}
                .sortedByDescending {it.score}.distinctBy {it.w}.take(6).toList()
        }
        if(!ready || tokens.size<3 || tokens.all(::isCompleteSyllable) || tokens.none(::isCompleteSyllable))return emptyList()
        data class Path(val text:String,val reading:String,val score:Float,val abbreviated:Boolean,val corrections:Int)
        val paths=Array(tokens.size+1) {emptyList<Path>()}
        paths[0]=listOf(Path("","",0f,false,0))
        for(start in tokens.indices) {
            if(!current())throw java.util.concurrent.CancellationException()
            if(paths[start].isEmpty())continue
            for(end in start+1..min(tokens.size,start+6)) {
                val segment=tokens.subList(start,end)
                val abbreviated=segment.any {!isCompleteSyllable(it)}
                if(abbreviated && end==start+1)continue
                val canCorrect=SpellingAssist.correctionFlags!=0 && abbreviated
                val matches=ArrayList<Pair<Entry,Int>>()
                fun lookup(parts:List<String>,skipped:Int=0) {
                    // An exact syllable in the same word anchors a spelling repair.
                    // Repairing one abbreviated sound to justify another is too speculative.
                    val canRepair=canCorrect && parts.any {it.length>1 && it in sylSet}
                    val entries=if(abbreviated)initials[parts.joinToString("") {it.take(1)}].orEmpty()
                        else exact[parts.joinToString("")].orEmpty()
                    if(entries.isEmpty())return
                    var direct=0
                    var repaired=0
                    for(entry in entries) {
                        if(!current())throw java.util.concurrent.CancellationException()
                        if(entry.syl.size!=parts.size)continue
                        var edits=skipped
                        var valid=true
                        for(i in parts.indices) {
                            val typed=parts[i]
                            val sound=entry.syl[i]
                            if(typed==sound || sound.startsWith(typed) && (isTypedInitial(typed) ||
                                    i==parts.lastIndex && end==tokens.size && typed !in sylSet))continue
                            if(canRepair && edits==0 && typed.length>=2 && typed !in sylSet &&
                                SpellingAssist.singleTokenCorrection(typed,sound)) {edits++;continue}
                            valid=false
                            break
                        }
                        if(valid) {
                            if(edits>skipped && repaired>=4)continue
                            matches.add(entry to edits)
                            if(edits>skipped)repaired++ else if(++direct>=4)break
                        }
                    }
                }
                lookup(segment)
                if(matches.none {it.second==0} && canCorrect && SpellingAssist.correctionFlags and 4!=0 && segment.size>=4) {
                    for(skip in 1 until segment.lastIndex) {
                        if(segment[skip].length in 2..3)lookup(segment.filterIndexed {i,_->i!=skip},1)
                    }
                }
                if(matches.isEmpty())continue
                val next=paths[start].flatMap {path->matches.mapNotNull {(entry,edits)->
                    val corrections=path.corrections+edits
                    // Do not chain unrelated spelling repairs into an invented
                    // sentence. The unverified suffix remains in composition.
                    if(corrections>1)return@mapNotNull null
                    // Center frequency per syllable so a longer but less common
                    // reading cannot win solely by inserting extra characters.
                    Path(path.text+entry.w,(path.reading+" "+entry.syl.joinToString(" ")).trim(),
                        path.score+(entry.sc+boost(entry)-72f)*entry.syl.size-24-24*edits,
                        path.abbreviated || abbreviated,corrections)
                }}
                paths[end]=(paths[end]+next).sortedByDescending {it.score}.distinctBy {it.text}.take(4)
            }
        }
        val end=(tokens.size downTo 2).firstOrNull {i->paths[i].any {it.abbreviated}} ?: return emptyList()
        val count=tokens.take(end).sumOf {it.length}
        return paths[end].filter {it.abbreviated}.map {
            Cand(it.text,count,null,it.score,abbr=true,py=it.reading,correction=it.corrections>0)
        }
    }

    /** 打开的模糊音规则（Prefs.FUZZY_RULES 的 id） */
    @Volatile
    var fuzzyRules: Set<String> = emptySet()

    private val INITIAL_PAIRS = mapOf(
        "z-zh" to ("z" to "zh"), "c-ch" to ("c" to "ch"), "s-sh" to ("s" to "sh"),
        "n-l" to ("n" to "l"), "f-h" to ("f" to "h"), "r-l" to ("r" to "l"),
    )
    private val FINAL_PAIRS = mapOf(
        "an-ang" to ("an" to "ang"), "en-eng" to ("en" to "eng"), "in-ing" to ("in" to "ing"),
        "ian-iang" to ("ian" to "iang"), "uan-uang" to ("uan" to "uang"),
        Prefs.FUZZY_V_U to ("v" to "u"),
    )

    private fun initialOf(x: String): String = when {
        x.length >= 2 && x[1] == 'h' && x[0] in "zcs" -> x.substring(0, 2)
        x.isNotEmpty() && x[0] !in "aeiouv" -> x.substring(0, 1)
        else -> ""
    }

    /** 一个音节按打开的模糊音规则能换成的读音（含自己）；最后一个音节可以是半截 */
    fun syllableVariants(x: String, partial: Boolean, rules: Set<String> = fuzzyRules): List<String> {
        val ini = initialOf(x)
        val fin = x.substring(ini.length)
        val inis = linkedSetOf(ini)
        val fins = linkedSetOf(fin)
        for ((id, ab) in INITIAL_PAIRS) if (id in rules) {
            if (ini == ab.first) inis.add(ab.second) else if (ini == ab.second) inis.add(ab.first)
        }
        for ((id, ab) in FINAL_PAIRS) if (id in rules) {
            if (fin == ab.first) fins.add(ab.second) else if (fin == ab.second) fins.add(ab.first)
        }
        if(Prefs.FUZZY_V_U in rules) {
            fins.toList().forEach {f->fins.add(f.replace('v','u'));fins.add(f.replace('u','v'))}
        }
        val out = ArrayList<String>()
        for (i in inis) for (f in fins) {
            val v = i + f
            if (v == x || v in sylSet || (partial && syllables.any { it.startsWith(v) })) out.add(v)
        }
        return out
    }

    @Synchronized
    fun candidates(keys: List<String>, abbr: Boolean = true, fuzzy: Boolean = true): List<Cand> {
        val rules=fuzzyRules
        val cacheKey=keys.joinToString("|")+"/$abbr/$fuzzy/"+rules.sorted().joinToString(",")
        candidateCache[cacheKey]?.let {return it}
        val base=core(keys,abbr,fuzzy)
        val (sets,marks)=split(keys)
        val result=if(rules.isEmpty() || !ready || sets.isEmpty() || sets.any {it.length!=1}) base
            else withFuzzy(sets,base,abbr,rules,marks)
        if(ready) candidateCache[cacheKey]=result
        return result
    }

    /** 模糊音：把输入切成音节，每个音节换成能对应的读音，拼出几种别的输入再查，结果按原输入的长度折算 */
    private fun withFuzzy(sets: List<String>, base: List<Cand>, abbr: Boolean, rules: Set<String>, marks: List<Int>): List<Cand> {
        val n = sets.size
        val cuts=listOf(0)+marks.filter {it in 1 until n}+n
        val syl=cuts.zipWithNext().flatMap {(a,b)->decode(sets.subList(a,b))}
        if (syl.joinToString("").length != n) return base
        val alts = syl.mapIndexed { i, x -> syllableVariants(x, i == syl.lastIndex, rules) }
        if (alts.all { it.size <= 1 }) return base
        val origBounds = IntArray(syl.size + 1).also { b -> syl.forEachIndexed { i, x -> b[i + 1] = b[i] + x.length } }
        var beam=listOf(syl to 0)
        for(i in alts.indices) {
            beam=beam.flatMap { (value,cost) -> alts[i].map { alt ->
                value.toMutableList().apply {this[i]=alt}.toList() to (cost+if(alt==syl[i]) 0 else 1)
            }}.filter {it.second<=3}.sortedBy {it.second}.take(65)
        }
        val combos=beam.filter {it.second>0}.map {it.first}
        val fz = ArrayList<Cand>()
        val completeFuzzy=HashSet<Cand>()
        for (combo in combos) {
            val varBounds = IntArray(combo.size + 1).also { b -> combo.forEachIndexed { i, x -> b[i + 1] = b[i] + x.length } }
            val v = combo.joinToString("")
            val variantMarks=marks.mapNotNull {mark->origBounds.indexOf(mark).takeIf {it>=0}?.let {varBounds[it]}}
            val variantKeys=ArrayList<String>()
            v.forEachIndexed {index,ch -> if(index in variantMarks) variantKeys.add("'");variantKeys.add(ch.toString())}
            for (c in core(variantKeys, abbr, fuzzy = false).take(40)) {
                val e = c.e ?: continue
                if (c.sentence || c.abbr || c.fix) continue
                val j = varBounds.indexOf(c.n)
                if (j <= 0) continue
                val candidate=Cand(c.w,origBounds[j],e,c.score-3f*combo.indices.count {combo[it]!=syl[it]},fuzzy=true)
                fz.add(candidate)
                if(candidate.n==n && e.p.length==c.n) completeFuzzy.add(candidate)
            }
        }
        if (fz.isEmpty()) return base
        fz.sortByDescending { it.score }
        // 整个输入都对上的词（原读音和模糊读音）放一起按分数排最前；拼出来的整句只在没有模糊整词时保留
        val baseFull = base.filter { it.n == n && !it.abbr && !it.fix && !it.sentence && it.e != null && it.e.p.length == n }
        val fzFull = fz.filter { it in completeFuzzy }
        val full = (baseFull + fzFull).sortedByDescending { it.score }
        val sentences = if (fzFull.isEmpty()) base.filter { it.sentence } else emptyList()
        val fixes=base.filter {it.fix}
        val rest = base.filterNot { it in baseFull || it.sentence || it.fix }
        val merged = full.take(8) + fixes.take(6) + sentences + rest.take(4) + fz.filterNot {it in completeFuzzy}.take(12) + rest.drop(4) + full.drop(8)
        val seen = HashSet<String>()
        return merged.filter { seen.add(it.w) }
    }

    private fun core(keys: List<String>, abbr: Boolean, fuzzy: Boolean): List<Cand> {
        val (sets, marks) = split(keys)
        val n = sets.size
        if (n == 0) return emptyList()
        val single = sets.all { it.length == 1 }
        if (!ready) return listOf(Cand(sets.joinToString("") { it.take(1) }, n, null, 0f))
        val a = ArrayList<Cand>()
        val b = ArrayList<Cand>()
        val c = ArrayList<Cand>()
        if (single) {
            val s = sets.joinToString("")
            var i = lowerBound(s)
            while (i < sorted.size && sorted[i].p.startsWith(s)) {
                val e = sorted[i]
                val l = e.p.length
                if (fitsMarks(e, n, marks)) a.add(Cand(e.w, n, e, e.sc + boost(e) + if (l == n) 6f else -(l - n) * 0.8f))
                i++
            }
            if (abbr && marks.isEmpty() && n in 2..8) initials[s]?.let { list ->
                // 自己打过的词（自造词）简拼时排前面：打过 xiaxingyue 的“夏星月”，之后 xxy 就是它
                for (e in list.take(60)) a.add(Cand(e.w, n, e, e.sc + boost(e) - 6f + (if (e.user) 24f else 0f), abbr = true))
            }
            for (k in n - 1 downTo 1) {
                exact[s.substring(0, k)]?.let { list ->
                    for (e in list.take(40)) if (fitsMarks(e, k, marks)) b.add(Cand(e.w, k, e, e.sc + boost(e) + k * 16f))
                }
            }
            // 没有正好对上的字词时：拼一个整句候选（你+还），再给纠错候选
            if (marks.isEmpty() && n >= 3) {
                if(a.none { it.e != null && it.e.p.length == n && !it.abbr }) sentence(s)?.let { a.add(it) }
                // A typo can itself spell a real word; retain that exact word first,
                // but still offer nearby alternatives instead of hiding correction.
                if (fuzzy && n >= 3) c.addAll(corrections(s))
            }
        } else {
            // 14 键、九键：一个键多个字母，按首键的每个字母在有序表里扫一段
            val prefixes=ArrayList<String>()
            fun buildPrefix(index:Int,prefix:String) {
                if(index==min(3,n)) {prefixes.add(prefix);return}
                for(ch in sets[index]) if(prefixRanges.containsKey(prefix+ch)) buildPrefix(index+1,prefix+ch)
            }
            buildPrefix(0,"")
            for(prefix in prefixes) for(i in (prefixRanges[prefix] ?: IntRange.EMPTY)) {
                val e=rangeEntries[i];val l=e.p.length
                if(l>=n) {
                    if(fitsSets(e.p,sets,n) && fitsMarks(e,n,marks)) a.add(Cand(e.w,n,e,e.sc+boost(e)+if(l==n) 6f else -(l-n)*.8f))
                } else if(fitsSets(e.p,sets,l) && fitsMarks(e,l,marks)) b.add(Cand(e.w,l,e,e.sc+boost(e)+l*16f))
            }
            for(e in rangeExtras) {
                val l=e.p.length
                if(l>=n && fitsSets(e.p,sets,n) && fitsMarks(e,n,marks)) a.add(Cand(e.w,n,e,e.sc+boost(e)+if(l==n) 6f else -(l-n)*.8f))
                else if(l<n && fitsSets(e.p,sets,l) && fitsMarks(e,l,marks)) b.add(Cand(e.w,l,e,e.sc+boost(e)+l*16f))
            }
            // Entries shorter than the indexed prefix are valid partial candidates.
            if(n>1) for(length in 1 until min(3,n)) {
                fun short(index:Int,prefix:String) {
                    if(index==length) {exact[prefix]?.take(40)?.forEach {e -> if(fitsMarks(e,length,marks)) b.add(Cand(e.w,length,e,e.sc+boost(e)+length*16f))};return}
                    for(ch in sets[index]) short(index+1,prefix+ch)
                }
                short(0,"")
            }
        }
        a.sortWith(compareByDescending<Cand> { if(n==1 && it.e?.w?.length==1) 1 else 0 }.thenByDescending {it.score})
        b.sortByDescending { it.score }
        c.sortByDescending { it.score }
        val out = ArrayList<Cand>()
        val seen = HashSet<String>()
        // 纠错的排在完全匹配的前几个之后
        val exactWords=a.filter {it.e!=null && it.e.p.length==n && !it.abbr && !it.sentence}
        val remaining=a.filterNot {it in exactWords}.take(150)
        for(x in exactWords) if(seen.add(x.w)) out.add(x)
        for(x in c.take(6)) if(seen.add(x.w)) out.add(x)
        for(x in remaining) if(seen.add(x.w)) out.add(x)
        for (x in b.take(100)) if (seen.add(x.w)) out.add(x)
        if (out.isEmpty()) out.add(Cand(decode(sets).joinToString(""), n, null, 0f))
        return out
    }

    /** 整句：从左到右每次取能对上的最长、最常用的词，拼成一句；有一段对不上就放弃 */
    private fun sentence(s: String): Cand? {
        val syl = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        var parts = 0
        var score = 0f
        while (i < s.length) {
            var found: Entry? = null
            for (k in min(12, s.length - i) downTo 1) {
                val e = exact[s.substring(i, i + k)]?.maxByOrNull { it.sc + boost(it) } ?: continue
                found = e
                break
            }
            val e = found ?: return null
            sb.append(e.w)
            syl.addAll(e.syl)
            score += e.sc
            i += e.p.length
            parts++
        }
        if (parts < 2) return null
        val entry = Entry(syl.toTypedArray(), sb.toString(), (score / parts).toInt(), user = true)
        return Cand(entry.w, s.length, entry, 200f, sentence = true)
    }

    /** 候选召回与有权重的编辑距离分开：漏打、多打、邻键及颠倒，长词最多两处。 */
    private fun corrections(s: String): List<Cand> {
        if(nativeOnly)return emptyList()
        val index=corrector ?: PinyinCorrection(sorted.map {it.p}).also {corrector=it}
        val out=ArrayList<Cand>()
        for (match in index.lookup(s)) {
            for (e in exact[match.spelling].orEmpty().take(10)) {
                val singlePenalty=if(e.w.length==1 && match.penalty>7f) 18f else 0f
                out.add(Cand(e.w,s.length,e,e.sc+boost(e)-match.penalty-singlePenalty,
                    py=e.syl.joinToString(" "),mask=spaced(match.mask,e.syl)))
            }
        }
        return out.sortedByDescending {it.score}.distinctBy {it.w}.take(12)
    }

    /** 把按字母的 mask 展开成带空格的拼音（音节间一个空格）的 mask */
    private fun spaced(mask: BooleanArray, syl: Array<String>): BooleanArray {
        val out = ArrayList<Boolean>()
        var k = 0
        for ((si, x) in syl.withIndex()) {
            if (si > 0) out.add(false)
            repeat(x.length) { out.add(mask.getOrElse(k++) { false }) }
        }
        return out.toBooleanArray()
    }

    /** 把字母集合序列切成音节（九键、14 键会选最可能的字母），最后一段可以是半个音节 */
    fun decode(sets: List<String>): List<String> {
        val n = sets.size
        val fail = BooleanArray(n + 1)
        val bySyl = syllables
        fun match(x: String, i: Int, len: Int): Boolean {
            for (j in 0 until len) if (sets[i + j].indexOf(x[j]) < 0) return false
            return true
        }
        fun dfs(i: Int): List<String>? {
            if (i == n) return emptyList()
            if (fail[i]) return null
            val rem = n - i
            for (len in min(6, rem) downTo 1) {
                for (x in bySyl) {
                    if (x.length != len || !match(x, i, len)) continue
                    val r = dfs(i + len)
                    if (r != null) return listOf(x) + r
                }
            }
            for (x in bySyl) if (x.length > rem && match(x, i, rem)) return listOf(x.substring(0, rem))
            fail[i] = true
            return null
        }
        return dfs(0) ?: listOf(sets.joinToString("") { it.take(1) })
    }

    fun decode(s: String): List<String> = decode(s.map { it.toString() })

    /** 输入框里显示的拼音，音节之间加 ' */
    fun display(keys: List<String>, top: Cand?): String {
        val (sets, marks) = split(keys)
        if (sets.isEmpty()) return if (keys.isEmpty()) "" else "'"
        val out = ArrayList<String>()
        var pos = 0
        if (top?.e != null && top.abbr) {
            sets.forEach { out.add(it.take(1)) }
            pos = sets.size
        } else if (top?.e != null && !top.fix && !top.fuzzy) {
            var acc = 0
            for (x in top.e.syl) {
                if (acc >= top.n) break
                val take = min(x.length, top.n - acc)
                out.add(x.substring(0, take))
                acc += take
            }
            pos = min(top.n, sets.size)
        }
        if (pos < sets.size) {
            val cuts = (listOf(pos) + marks.filter { it > pos } + sets.size).distinct()
            for (j in 0 until cuts.size - 1) out.addAll(displaySyllables(sets.subList(cuts[j], cuts[j + 1])))
        }
        val text = out.joinToString("'")
        return if (keys.lastOrNull() == "'") "$text'" else text
    }

    /** Re-evaluate ambiguous boundaries as letters arrive, preserving the literal keys. */
    fun streamingDisplay(keys: List<String>): String {
        if (keys.any { it.length != 1 }) return display(keys,null)
        return streamingDisplay(keys.joinToString(""))
    }

    fun display(raw: String, top: Cand?): String = display(raw.map { it.toString() }, top)

    /** 显示分隔不依赖异步候选；完整音节优先，也允许连续声母简拼 n'h'y。 */
    private fun displaySyllables(sets: List<String>): List<String> {
        val decoded = decode(sets)
        if (decoded.size != 1 || decoded[0] in syllables || sets.size <= 1) return decoded
        val failed = HashSet<Int>()
        fun walk(i: Int): List<String>? {
            if (i == sets.size) return emptyList()
            if (i in failed) return null
            for (len in min(6, sets.size - i) downTo 1) {
                for (syl in syllables) {
                    if (syl.length != len || syl.indices.any { syl[it] !in sets[i + it] }) continue
                    val tail = walk(i + len) ?: continue
                    return listOf(syl) + tail
                }
            }
            // zh/ch/sh 是一个声母；其他声母只占一个按键。
            for (initial in DISPLAY_INITIALS) {
                if (i + initial.length > sets.size || initial.indices.any { initial[it] !in sets[i + it] }) continue
                val tail = walk(i + initial.length) ?: continue
                return listOf(initial) + tail
            }
            failed.add(i)
            return null
        }
        return walk(0) ?: decoded
    }

    private val DISPLAY_INITIALS = listOf("zh", "ch", "sh") + "bpmfdtnlgkhjqxrzcsyw".map { it.toString() }

    /** 上屏后的联想：以刚上屏的词开头的常用词，取后半截 */
    fun assoc(w: String): List<String> {
        if (!ready || w.isEmpty() || w.last() !in '一'..'鿿') return emptyList()
        val out = LinkedHashSet<String>()
        fun add(prefix: String) {
            if (nativeOnly) {
                val candidates = userWords.asSequence().map { it.w } + associationWords[prefix[0]].orEmpty().asSequence()
                for (word in candidates) {
                    if (out.size >= 12) return
                    if (word.length > prefix.length && word.startsWith(prefix)) out.add(word.substring(prefix.length))
                }
                return
            }
            for (e in byHead[prefix[0]] ?: return) {
                if (out.size >= 12) return
                if (e.w.length > prefix.length && e.w.startsWith(prefix)) out.add(e.w.substring(prefix.length))
            }
        }
        add(w)
        if (out.size < 6 && w.length > 1) add(w.last().toString())
        return out.toList()
    }

    /** 每个字的拼音，空格隔开；认不出的字照原样 */
    fun pinyinOf(text: String): String = phrasePy[text] ?: segment(text).joinToString(" ") {part->
        phrasePy[part] ?: part.map {ch->charPy[ch] ?: ch.toString()}.joinToString(" ")
    }

    /** 分词：汉字按词库正向最大匹配（最长 6 个字），英文、数字成段，标点单独 */
    fun segment(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch in '一'..'鿿' -> {
                    var len = min(6, text.length - i)
                    while (len > 1) {
                        val sub = text.substring(i, i + len)
                        if (sub.all { it in '一'..'鿿' } && sub in words) break
                        len--
                    }
                    out.add(text.substring(i, i + len)); i += len
                }
                ch.isLetterOrDigit() -> {
                    var j = i
                    while (j < text.length && (text[j].isLetterOrDigit() && text[j] !in '一'..'鿿' || text[j] == '.' && j + 1 < text.length && text[j + 1].isDigit())) j++
                    out.add(text.substring(i, j)); i = j
                }
                ch.isWhitespace() -> i++
                else -> { out.add(ch.toString()); i++ }
            }
        }
        return out
    }

    @Synchronized
    fun recordPick(e: Entry) {
        candidateCache.clear()
        userFreq[e.key] = ((userFreq[e.key] ?: 0) + 1).coerceAtMost(1000000)
        lastSelected[e.key]=System.currentTimeMillis()
        while(userFreq.size>4096) {
            val oldest=userFreq.keys.minByOrNull {lastSelected[it] ?: 0L} ?: break
            userFreq.remove(oldest);lastSelected.remove(oldest);userWords.removeAll {it.key==oldest}
        }
        dirty = true
    }

    /** 分几次选出来的一整句，记成一个新词 */
    @Synchronized
    fun learnPhrase(w: String, syl: List<String>) {
        if (!ready || w.isEmpty() || w.codePointCount(0,w.length)>64 || syl.size != w.codePointCount(0,w.length)) return
        val p = syl.joinToString("")
        if (nativeOnly) {
            val existing = userWords.firstOrNull { it.p == p && it.w == w }
            if (existing != null) { recordPick(existing); return }
            val entry = Entry(syl.toTypedArray(), w, 40, user = true)
            userWords.add(entry); words.add(w); recordPick(entry)
            return
        }
        exact[p]?.firstOrNull { it.w == w }?.let { recordPick(it); return }
        val e = Entry(syl.toTypedArray(), w, 40, user = true)
        userWords.add(e)
        words.add(w)
        exact.getOrPut(p) { ArrayList(2) }.add(0, e)
        initials.getOrPut(e.ini) { ArrayList(4) }.add(0, e)
        byHead.getOrPut(e.w[0]) { ArrayList(8) }.add(0, e)
        val i = lowerBound(p)
        sorted = (sorted.copyOfRange(0, i) + e + sorted.copyOfRange(i, sorted.size))
        rangeExtras.add(e)
        corrector?.learn(p)
        candidateCache.clear()
        recordPick(e)
    }

    @Synchronized fun save() {
        val f = userFile ?: return
        if (!dirty) return
        dirty = false
        val text = backupText()
        userWriter.execute {runCatching {
            val atomic=android.util.AtomicFile(f);val out=atomic.startWrite()
            try {out.write(text.toByteArray());atomic.finishWrite(out)}catch(t:Throwable){atomic.failWrite(out);throw t}
        }}
    }

    private val userWriter=java.util.concurrent.Executors.newSingleThreadExecutor {Thread(it,"KongyeUserSave")}
    @Synchronized fun flushUserWrites(){userWriter.submit {}.get(5,java.util.concurrent.TimeUnit.SECONDS)}
    @Synchronized fun backupText():String=buildString {
        val phrases=HashSet<String>()
        for(e in userWords){phrases.add(e.key);append("P\t").append(e.w).append('\t').append(e.syl.joinToString("'")).append('\t').append(userFreq[e.key] ?: 1).append('\t').append(lastSelected[e.key] ?: 0L).append('\n')}
        for((key,value) in userFreq)if(key !in phrases)append("F\t").append(key).append('\t').append(value).append('\t').append(lastSelected[key] ?: 0L).append('\n')
    }
    @Synchronized fun restoreBackupText(ctx:Context,text:String) {
        userWriter.submit {}.get(5,java.util.concurrent.TimeUnit.SECONDS)
        clearUser(ctx)
        for(line in text.lineSequence()) {
            val f=line.split('\t');if(f.size !in 4..5)continue
            val count=f[3].toIntOrNull()?.coerceIn(1,100000000) ?: continue
            if(f[0]=="P") {
                val syllables=f[2].split("'");if(syllables.any {it.isEmpty()})continue
                learnPhrase(f[1],syllables);userFreq[f[1]+"\t"+syllables.joinToString("")]=count
            } else if(f[0]=="F")userFreq[f[1]+"\t"+f[2]]=count
            val code=if(f[0]=="P")f[2].replace("'","") else f[2]
            lastSelected[f[1]+"\t"+code]=f.getOrNull(4)?.toLongOrNull() ?: 0L
        }
        userFile=File(ctx.filesDir,"user_lexicon.txt");dirty=true;save()
        userWriter.submit {}.get(5,java.util.concurrent.TimeUnit.SECONDS)
        check(userFile?.readText()==backupText()) {"无法保存恢复的学习记录"}
    }

    /** 清除学习记录（选词次数和自造词） */
    @Synchronized
    fun clearUser(ctx: Context) {
        userWriter.submit {}.get(5,java.util.concurrent.TimeUnit.SECONDS)
        candidateCache.clear()
        synchronized(this) {
            if (ready && userWords.isNotEmpty()) {
                val gone = userWords.toHashSet()
                exact.values.forEach { it.removeAll(gone) }
                initials.values.forEach { it.removeAll(gone) }
                byHead.values.forEach { it.removeAll(gone) }
                sorted = sorted.filter { it !in gone }.toTypedArray()
                if (!nativeOnly) rebuildRanges()
            }
            userWords.clear()
            userFreq.clear();lastSelected.clear()
            dirty = false
        }
        File(ctx.filesDir, "user_lexicon.txt").delete()
    }

    fun userCount(): Int = userFreq.size
}
