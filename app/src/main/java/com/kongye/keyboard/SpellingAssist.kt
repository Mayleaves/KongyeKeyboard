package com.kongye.keyboard

import kotlin.math.*

/** Bounded spelling-lattice repairs. The Chinese words and their order come from libime. */
object SpellingAssist {
    data class Feedback(val errors:BooleanArray,val swaps:List<Int>)
    data class Edit(val kind:Int,val from:String,val to:String)
    /** Derive error totals only from aligned selected readings, excluding valid abbreviations/fuzzy pairs. */
    fun edits(raw:String,reading:String):List<Edit> {
        val result=ArrayList<Edit>()
        for(g in align(raw,reading) ?: return emptyList()) {
            val a=g.typed;val b=g.expected
            if(umlautAlias(a,b) || fuzzyEquivalent(a,b) || a==b.take(1) || (a in listOf("zh","ch","sh") && b.startsWith(a)))continue
            val d=Array(a.length+1){IntArray(b.length+1)}
            for(i in 0..a.length)d[i][0]=i
            for(j in 0..b.length)d[0][j]=j
            for(i in 1..a.length)for(j in 1..b.length) {
                d[i][j]=min(d[i-1][j-1]+if(a[i-1]==b[j-1])0 else 1,min(d[i-1][j]+1,d[i][j-1]+1))
                if(i>1 && j>1 && a[i-1]==b[j-2] && a[i-2]==b[j-1])d[i][j]=min(d[i][j],d[i-2][j-2]+1)
            }
            var i=a.length;var j=b.length
            while(i>0 || j>0) {
                if(i>0 && j>0 && a[i-1]==b[j-1] && d[i][j]==d[i-1][j-1]) {i--;j--}
                else if(i>1 && j>1 && a[i-1]==b[j-2] && a[i-2]==b[j-1] && d[i][j]==d[i-2][j-2]+1) {result.add(Edit(3,a.substring(i-2,i),b.substring(j-2,j)));i-=2;j-=2}
                else if(i>0 && j>0 && d[i][j]==d[i-1][j-1]+1) {result.add(Edit(0,a[i-1].toString(),b[j-1].toString()));i--;j--}
                else if(i>0 && d[i][j]==d[i-1][j]+1) {result.add(Edit(2,a[i-1].toString(),""));i--}
                else {result.add(Edit(1,"",b[j-1].toString()));j--}
            }
        }
        return result
    }
    /** Immutable after dictionary load. Both repair paths traverse only matching
     * prefixes. The DP costs, length limits and candidate tie order stay intact. */
    internal class SyllableIndex(sounds:List<String>) {
        private class Node {
            val next=arrayOfNulls<Node>(26)
            var terminal=false
        }
        private val root=Node()
        init {
            for(sound in sounds) {
                // Both callers accept lower-case ASCII only.
                if(sound.isEmpty() || sound.any {it !in 'a'..'z'})continue
                var node=root
                for(c in sound) {
                    val slot=c-'a'
                    node=node.next[slot] ?: Node().also {node.next[slot]=it}
                }
                node.terminal=true
            }
        }
        private inline fun ends(s:String,start:Int,limit:Int,visit:(Int)->Unit) {
            var node=root
            for(j in start until limit) {
                node=node.next[s[j]-'a'] ?: break
                if(node.terminal)visit(j+1)
            }
        }
        fun quality(raw:String):Float {
            val dp=FloatArray(raw.length+1){1000f};dp[0]=0f
            for(i in raw.indices) {
                dp[i+1]=min(dp[i+1],dp[i]+if(raw[i] in "bpmfdtnlgkhjqxrzcsyw") .3f else 3.4f)
                ends(raw,i,raw.length) {end->dp[end]=min(dp[end],dp[i]+.08f)}
            }
            return dp.last()
        }
        fun score(word:String):Int {
            val dp=IntArray(word.length+1){10000};dp[0]=0
            for(i in word.indices)if(dp[i]<10000) {
                ends(word,i,min(i+6,word.length)) {end->
                    dp[end]=min(dp[end],dp[i]+10+if(end==i+1)8 else 0)
                }
            }
            return dp.last()
        }
    }
    fun transpositions(raw:String):List<String> {
        if(raw.length !in 4..40 || raw.any {it !in 'a'..'z'}) return emptyList()
        val index=Lexicon.repairSyllables ?: return emptyList()
        val old=index.quality(raw)
        return (0 until raw.lastIndex).filter {raw[it]!=raw[it+1]}.map {i ->
            raw.substring(0,i)+raw[i+1]+raw[i]+raw.substring(i+2)
        }.distinct().map {it to index.quality(it)}.filter {it.second+.05f<old}
            .sortedBy {it.second}.take(2).map {it.first}
    }
    private fun plain(s:String)=s.lowercase().replace("ü","v").filter {it in 'a'..'z'}
    private fun umlautAlias(input:String,target:String)=target in listOf("nve","lve")&&input==target.replace('v','u')
    /** Minimal Damerau distance through full/initial syllable paths. This is
     * used only to reject a repair that contradicts the native sentence model. */
    fun wordCost(raw:String,reading:String):Int {
        val input=plain(raw)
        val syllables=reading.split(' ', '\'').map(::plain).filter {it.isNotEmpty()}
        if(input.isEmpty() || syllables.isEmpty()) return 1000
        val keyboard=buildMap<Char,Pair<Float,Int>> {
            listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed {row,keys ->
                keys.forEachIndexed {x,c ->put(c,(x+when(row) {1->.5f;2->1.5f;else->0f}) to row)}
            }
        }
        fun substitution(a:Char,b:Char):Int {
            if(a==b) return 0
            val p=keyboard[a];val q=keyboard[b]
            return if(p!=null && q!=null && abs(p.first-q.first)<=1.25f && abs(p.second-q.second)<=1) 8 else 14
        }
        fun edits(a:String,b:String):Int {
            val w=b.length+1;val d=IntArray((a.length+1)*w)
            for(i in 0..a.length) d[i*w]=i*12
            for(j in 0..b.length) d[j]=j*12
            for(i in 1..a.length) for(j in 1..b.length) {
                val at=i*w+j
                d[at]=min(d[at-w-1]+substitution(a[i-1],b[j-1]),min(d[at-w]+12,d[at-1]+12))
                if(i>1 && j>1 && a[i-1]==b[j-2] && a[i-2]==b[j-1]) d[at]=min(d[at],d[at-2*w-2]+7)
            }
            return d.last()
        }
        var prev=IntArray(input.length+1) {1000};prev[0]=0
        for(syl in syllables) {
            val next=IntArray(input.length+1) {1000}
            for(at in input.indices) if(prev[at]<1000) {
                if(input[at]==syl.first()) next[at+1]=min(next[at+1],prev[at])
                if(syl.take(2) in listOf("zh","ch","sh") && input.startsWith(syl.take(2),at)) next[at+2]=min(next[at+2],prev[at])
                for(length in 1..min(syl.length+2,input.length-at)) {
                    val cost=edits(input.substring(at,at+length),syl)
                    if(cost<=24) next[at+length]=min(next[at+length],prev[at]+cost)
                }
            }
            prev=next
        }
        return prev.last()
    }
    private data class Aligned(val typed:String,val expected:String)

    private fun align(raw:String,reading:String):List<Aligned>? {
        val input=plain(raw)
        val syllables=reading.split(' ', '\'').map(::plain).filter {it.isNotEmpty()}
        if(input.isEmpty() || input.length>128 || syllables.isEmpty()) return null
        // The exact path has zero cost. Every other path costs at least one.
        if(syllables.joinToString("")==input) return syllables.map { Aligned(it,it) }
        fun distance(a:String,b:String):Int {
            val width=b.length+1
            val dp=IntArray((a.length+1)*width)
            for(i in 0..a.length) dp[i*width]=i
            for(j in 0..b.length) dp[j]=j
            for(i in 1..a.length) for(j in 1..b.length) {
                val at=i*width+j
                dp[at]=min(dp[at-width-1]+if(a[i-1]==b[j-1])0 else 1,min(dp[at-width]+1,dp[at-1]+1))
                if(i>1 && j>1 && a[i-1]==b[j-2] && a[i-2]==b[j-1]) dp[at]=min(dp[at],dp[at-2*width-2]+1)
            }
            return dp.last()
        }
        val costs=Array(syllables.size+1) {IntArray(input.length+1) {9999}}
        val previous=Array(syllables.size+1) {IntArray(input.length+1) {-1}}
        costs[0][0]=0
        for(t in syllables.indices) for(at in input.indices) {
            // All costs are non-negative and a final cost >= 300 is rejected.
            if(costs[t][at]>=300) continue
            val expected=syllables[t]
            for(length in 1..min(expected.length+2,input.length-at)) {
                val part=input.substring(at,at+length)
                val abbreviated=part==expected.take(1) || (part in listOf("zh","ch","sh") && expected.startsWith(part))
                val edits=if(abbreviated)0 else distance(part,expected)
                if(edits>2) continue
                val cost=costs[t][at]+edits*100+if(part==expected)0 else if(abbreviated)1 else abs(length-expected.length)
                if(cost<costs[t+1][at+length]) {
                    costs[t+1][at+length]=cost
                    previous[t+1][at+length]=at
                }
            }
        }
        if(costs.last().last()>=300) return null
        val result=ArrayList<Aligned>()
        var end=input.length
        for(t in syllables.size downTo 1) {
            val at=previous[t][end]
            if(at<0)return null
            result.add(Aligned(input.substring(at,end),syllables[t-1]));end=at
        }
        return result.reversed()
    }

    @Volatile var correctionFlags=15
    @Volatile internal var lowFrequencyFallback=true
    @Volatile internal var singleOperationPriority=true

    /** Probe one edit at an unresolved interior syllable. Leave the other
     * syllables intact, including any valid initials in the same sentence. */
    fun sentenceVariants(raw: String, parts: List<String>, current: () -> Boolean): List<String> {
        if (correctionFlags == 0 || raw.length !in 5..32 || parts.size < 3 ||
            parts.joinToString("") != raw || raw.any { it !in 'a'..'z' }) return emptyList()
        val sounds = Lexicon.pinyinSyllables().toHashSet()
        val broken = parts.filter { it !in sounds }
        if (broken.size !in 1..3 || parts.dropLast(1).none { it !in sounds }) return emptyList()
        val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val variants = linkedSetOf<String>()
        var pos = 0
        for (part in parts.dropLast(1)) {
            if (part.length == 1 && part !in sounds) {
                val key = raw[pos]
                val row = rows.indexOfFirst { key in it }
                val x = rows[row].indexOf(key) + row * 0.5
                if (correctionFlags and 1 != 0) for ((r, keys) in rows.withIndex()) {
                    if (abs(row - r) > 1) continue
                    for ((col, near) in keys.withIndex()) if (near != key && abs(col + r * 0.5 - x) <= 1.5)
                        variants.add(raw.replaceRange(pos, pos + 1, near.toString()))
                }
                if (correctionFlags and 4 != 0) variants.add(raw.removeRange(pos, pos + 1))
            }
            pos += part.length
        }
        fun penalty(tokens: List<String>) = tokens.fold(0) { total, t ->
            total + when { t in sounds -> 1; t.length == 1 && t[0] in "bpmfdtnlgkhjqxrzcsyw" -> 12; else -> 48 }
        }
        val original = penalty(parts)
        return variants.map { spelling ->
            if (!current()) throw java.util.concurrent.CancellationException()
            spelling to penalty(PinyinSegmentation.display(spelling, sounds).split('\''))
        }.filter { it.second < original }.sortedBy { it.second }.take(6).map { it.first }
    }
    internal fun singleTokenCorrection(typed:String,expected:String):Boolean =
        correctionFlags!=0 && typed.firstOrNull()==expected.firstOrNull() && permittedDistance(typed,expected)==1

    fun configure(ctx:android.content.Context) {
        correctionFlags=if(!V3Prefs.enabled(ctx,V3Prefs.CORRECTION_ENABLED))0 else listOf(V3Prefs.CORRECT_NEAR,V3Prefs.CORRECT_SWAP,V3Prefs.CORRECT_EXTRA,V3Prefs.CORRECT_MISSING)
            .mapIndexed {index,key->if(V3Prefs.enabled(ctx,key)) 1 shl index else 0}.fold(0){a,b->a or b}
    }
    fun allows(raw:String,reading:String):Boolean {
        if(correctionFlags==15)return true
        if(matchesTypedReading(raw,reading))return true
        // A swap may cross the parser's provisional boundary (zi'a -> zai).
        // Validate the complete spelling before aligning individual syllables.
        val input=plain(raw);val target=plain(reading)
        if(permittedDistance(input,target)==1)return true
        if(StrictEdits(input,correctionFlags).doubleRepair(target))return true
        val groups=align(raw,reading) ?: return false
        return groups.all {group->
            val a=group.typed;val b=group.expected
            if(fuzzyEquivalent(a,b) || a==b.take(1) || (a in listOf("zh","ch","sh") && b.startsWith(a))) true
            else if(b.startsWith(a)) true
            else {val allowed=permittedDistance(a,b);allowed<=2 && allowed==unrestrictedDistance(a,b)}
        }
    }
    private fun unrestrictedDistance(a:String,b:String):Int {
        val w=b.length+1;val dp=IntArray((a.length+1)*w)
        for(i in 0..a.length)dp[i*w]=i
        for(j in 0..b.length)dp[j]=j
        for(i in 1..a.length)for(j in 1..b.length) {
            dp[i*w+j]=minOf(dp[(i-1)*w+j]+1,dp[i*w+j-1]+1,dp[(i-1)*w+j-1]+if(a[i-1]==b[j-1])0 else 1)
            if(i>1&&j>1&&a[i-1]==b[j-2]&&a[i-2]==b[j-1])dp[i*w+j]=min(dp[i*w+j],dp[(i-2)*w+j-2]+1)
        }
        return dp.last()
    }

    /** Bounded alternatives; native dictionaries still decide the words and ranking. */
    fun repairs(raw:String,current:()->Boolean={true}):List<String> {
        if(correctionFlags==0 || raw.length !in 3..32 || raw.any {it !in 'a'..'z'})return emptyList()
        if(!current())throw java.util.concurrent.CancellationException()
        val key=RepairKey(raw,correctionFlags,Lexicon.spellingRevision,lowFrequencyFallback,singleOperationPriority)
        synchronized(repairCache){repairCache[key]?.let{return it}}
        val result=buildRepairs(raw,current)
        if(!current())throw java.util.concurrent.CancellationException()
        if(key.flags==correctionFlags&&key.revision==Lexicon.spellingRevision&&key.low==lowFrequencyFallback&&key.single==singleOperationPriority)synchronized(repairCache){repairCache[key]=result}
        return result
    }
    private data class RepairKey(val raw:String,val flags:Int,val revision:Int,val low:Boolean,val single:Boolean)
    /** Full spelling cost for ranking already-decoded alternatives, never abbreviation expansion. */
    internal fun repairDistance(raw:String,reading:String):Int =
        StrictEdits(plain(raw),correctionFlags).distance(plain(reading))
    internal fun missingAdjacentSwap(raw:String,reading:String):Boolean =
        correctionFlags and 10==10&&reading.length==raw.length+1&&StrictEdits(raw,correctionFlags).missingSwap(reading)
    private val repairCache=object:LinkedHashMap<RepairKey,List<String>>(8,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<RepairKey,List<String>>?)=size>4
    }
    private fun buildRepairs(raw:String,current:()->Boolean):List<String> {
        val index=Lexicon.repairSyllables
        val variants=LinkedHashSet<String>()
        val singleEdits=HashSet<String>()
        val swaps=if(correctionFlags and 2!=0)transpositions(raw)else emptyList()
        fun neighbors(input: String,direct:Boolean=false) {
            val positions=buildMap<Char,Pair<Float,Int>> {
                listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed {row,keys->
                    keys.forEachIndexed {col,c->put(c,(col+when(row){1->.5f;2->1.5f;else->0f}) to row)}
                }
            }
            for(i in input.indices)for((c,target) in positions) {
                val source=positions.getValue(input[i])
                if(c!=input[i] && abs(source.first-target.first)<=1.25f && abs(source.second-target.second)<=1)
                    (input.substring(0,i)+c+input.substring(i+1)).let{variants.add(it);if(direct)singleEdits.add(it)}
            }
        }
        if(correctionFlags and 1!=0) neighbors(raw,true)
        if(correctionFlags and 3==3) swaps.forEach{neighbors(it)}
        if(correctionFlags and 4!=0)for(i in raw.indices)raw.removeRange(i,i+1).let{variants.add(it);singleEdits.add(it)}
        if(correctionFlags and 8!=0)for(i in 0..raw.length)for(c in 'a'..'z')(raw.substring(0,i)+c+raw.substring(i)).let{variants.add(it);singleEdits.add(it)}
        variants.addAll(swaps);singleEdits.addAll(swaps)
        val single=variants.asSequence().filter {it!=raw}.map {
            if(!current())throw java.util.concurrent.CancellationException()
            it to (index?.score(it) ?: 10000)
        }.filter {it.second<10000}
            // Only at an unretained spelling's existing segmentation tie, don't
            // spend every slot on two edits while discarding a direct edit.
            // Retained dictionary alternatives keep their original tie order.
            .sortedWith(compareByDescending<Pair<String,Int>> {Lexicon.spellingFrequency(it.first)}.thenBy {it.second}
                .thenBy {if(singleOperationPriority&&Lexicon.spellingFrequency(it.first)==0&&it.first !in singleEdits)1 else 0})
            .take(12).map {it.first}.toList()
        if(raw.length !in 4..16)return single
        val matcher=StrictEdits(raw,correctionFlags)
        val compound=if(Lexicon.spellingFrequency(raw)>0)emptyList()else Lexicon.compoundSpellings(raw.length).filter {spelling->
            if(!current())throw java.util.concurrent.CancellationException()
            matcher.doubleRepair(spelling)
        }.sortedByDescending {Lexicon.spellingFrequency(it)}.take(3).toList()
        // Preserve supported one-edit alternatives before adding a few two-edit
        // words. The native query budget stays at twelve, even for mixed errors.
        val ordinary=(single.filter {Lexicon.spellingFrequency(it)>0}+compound+single).distinct().take(12)
        if(!lowFrequencyFallback)return ordinary
        val supported=ordinary.filter {Lexicon.spellingFrequency(it)>0}
        val room=minOf(2,12-supported.size)
        if(room<=0)return ordinary
        val lower=Lexicon.lowFrequencyPool(raw).asSequence().filter {spelling->
            if(!current())throw java.util.concurrent.CancellationException()
            matcher.doubleRepair(spelling)
        }.sortedWith(compareByDescending<String>{Lexicon.lowFrequencySpellingScore(it)}.thenBy {it}).take(room).toList()
        return (supported+lower+ordinary).distinct().take(12)
    }

    /** Banded restricted Damerau distance, reusing three small rows per lookup.
     * Unsupported operations have cost three and cannot enter a two-edit repair. */
    private class StrictEdits(private val input:String,private val flags:Int) {
        private val rows=Array(3){IntArray(input.length+4)}
        fun doubleRepair(target:String)=distance(target)==2&&!oneEditApart(target)
        // A disabled substitution/swap must not reappear disguised as two
        // allowed operations (for example delete+insert with near-key off).
        private fun oneEditApart(target:String):Boolean {
            if(input.length==target.length) {
                var first=-1;var last=-1;var count=0
                for(j in input.indices)if(input[j]!=target[j]) {
                    if(first<0)first=j
                    last=j;count++;if(count>2)return false
                }
                return count<=1||last==first+1&&input[first]==target[last]&&input[last]==target[first]
            }
            if(abs(input.length-target.length)!=1)return false
            val longer=if(input.length>target.length)input else target
            val shorter=if(input.length>target.length)target else input
            var a=0;var b=0;var skipped=false
            while(a<longer.length&&b<shorter.length) {
                if(longer[a]==shorter[b]){a++;b++}
                else {if(skipped)return false;skipped=true;a++}
            }
            return true
        }
        fun distance(target:String):Int {
            val distance=bandedDistance(target)
            if(distance<=2||flags and 2==0)return distance
            // Missing a letter between swapped letters is a real two-operation
            // typo, but restricted Damerau/OSA counts it as three. Verify the
            // skipped-letter + adjacent-swap path without enumerating strings.
            if(target.length==input.length+1&&flags and 8!=0&&swappedAfterSkipping(target,input))return 2
            if(input.length==target.length+1&&flags and 4!=0&&swappedAfterSkipping(input,target))return 2
            return 3
        }
        fun missingSwap(target:String)=target.length==input.length+1&&swappedAfterSkipping(target,input)
        private fun swappedAfterSkipping(longer:String,shorter:String):Boolean {
            for(skip in longer.indices) {
                var first=-1;var last=-1;var count=0
                for(j in shorter.indices)if(shorter[j]!=longer[j+if(j>=skip)1 else 0]) {
                    if(first<0)first=j
                    last=j;count++;if(count>2)break
                }
                if(count==2&&last==first+1&&
                    shorter[first]==longer[last+if(last>=skip)1 else 0]&&
                    shorter[last]==longer[first+if(first>=skip)1 else 0])return true
            }
            return false
        }
        private fun bandedDistance(target:String):Int {
            if(abs(input.length-target.length)>2||target.length>=rows[0].size)return 3
            rows.forEach {it.fill(3)}
            var older=rows[0];var previous=rows[1];var next=rows[2]
            previous[0]=0
            if(flags and 8!=0)for(j in 1..minOf(2,target.length))previous[j]=j
            var previousMin=0
            for(i in 1..input.length) {
                next.fill(3);next[0]=if(flags and 4!=0)minOf(i,3)else 3
                var lowest=next[0]
                for(j in maxOf(1,i-2)..minOf(target.length,i+2)) {
                    val a=input[i-1];val b=target[j-1]
                    val substitution=if(a==b)0 else if(flags and 1!=0&&neighbors(a,b))1 else 3
                    var value=previous[j-1]+substitution
                    if(flags and 4!=0)value=minOf(value,previous[j]+1)
                    if(flags and 8!=0)value=minOf(value,next[j-1]+1)
                    if(flags and 2!=0&&i>1&&j>1&&a==target[j-2]&&input[i-2]==b)value=minOf(value,older[j-2]+1)
                    next[j]=minOf(3,value);lowest=minOf(lowest,next[j])
                }
                // A pending transposition can recover from one blocked row.
                if(lowest>2&&previousMin>2)return 3
                previousMin=lowest
                val spare=older;older=previous;previous=next;next=spare
            }
            return previous[target.length]
        }
        private fun neighbors(a:Char,b:Char):Boolean {
            val p=keyPositions[a] ?: return false;val q=keyPositions[b] ?: return false
            return abs(p.first-q.first)<=1.25f&&abs(p.second-q.second)<=1
        }
    }
    private val keyPositions=buildMap<Char,Pair<Float,Int>> {
        listOf("qwertyuiop","asdfghjkl","zxcvbnm").forEachIndexed{row,keys->
            keys.forEachIndexed{x,c->put(c,(x+when(row){1->.5f;2->1.5f;else->0f})to row)}
        }
    }

    private fun fuzzyEquivalent(input:String,target:String):Boolean {
        var a=input;var b=target
        val rules=Lexicon.fuzzyRules
        for(rule in rules) {
            if(rule == Prefs.FUZZY_V_U) continue
            val pair=rule.split('-');if(pair.size!=2)continue
            val from=pair[1];val to=pair[0]
            if(rule in setOf("z-zh","c-ch","s-sh","n-l","f-h","r-l")) {
                if(a.startsWith(from))a=to+a.removePrefix(from)
                if(b.startsWith(from))b=to+b.removePrefix(from)
            } else {
                if(a.endsWith(from))a=a.removeSuffix(from)+to
                if(b.endsWith(from))b=b.removeSuffix(from)+to
            }
        }
        if(a == b) return true
        return Prefs.FUZZY_V_U in rules && a.replace('v','u')==b.replace('v','u')
    }
    private fun permittedDistance(a:String,b:String):Int {
        val rows=listOf("qwertyuiop","asdfghjkl","zxcvbnm")
        fun near(x:Char,y:Char):Boolean {
            val rx=rows.indexOfFirst {x in it};val ry=rows.indexOfFirst {y in it}
            if(rx<0||ry<0)return false
            val px=rows[rx].indexOf(x)+rx*.5f;val py=rows[ry].indexOf(y)+ry*.5f
            return kotlin.math.abs(rx-ry)<=1 && kotlin.math.abs(px-py)<=1.5f
        }
        val width=b.length+1;val costs=IntArray((a.length+1)*width){1000};costs[0]=0
        for(i in 0..a.length) for(j in 0..b.length) {
            if(i>0 && correctionFlags and 4!=0)costs[i*width+j]=min(costs[i*width+j],costs[(i-1)*width+j]+1)
            if(j>0 && correctionFlags and 8!=0)costs[i*width+j]=min(costs[i*width+j],costs[i*width+j-1]+1)
            if(i>0&&j>0&&(a[i-1]==b[j-1] || correctionFlags and 1!=0 && near(a[i-1],b[j-1])))
                costs[i*width+j]=min(costs[i*width+j],costs[(i-1)*width+j-1]+if(a[i-1]==b[j-1])0 else 1)
            if(i>1&&j>1&&correctionFlags and 2!=0&&a[i-1]==b[j-2]&&a[i-2]==b[j-1])
                costs[i*width+j]=min(costs[i*width+j],costs[(i-2)*width+j-2]+1)
        }
        return costs.last()
    }

    /** Full spelling, abbreviations, unfinished suffixes and configured fuzzy spellings are valid input. */
    fun matchesTypedReading(raw: String, reading: String): Boolean = matchesReading(raw,reading,false)

    /** Personal words must consume every syllable, including fuzzy spellings. */
    fun matchesCompleteReading(raw:String,reading:String):Boolean = matchesReading(raw,reading,true)

    private fun matchesReading(raw: String, reading: String, complete: Boolean): Boolean {
        // Exact plain syllables dominate large homophone pages. Restrict the
        // shortcut to non-empty ASCII so normalized-empty inputs still differ.
        if(raw.isNotEmpty() && raw==reading && raw.all {it in 'a'..'z'})return true
        val input = plain(raw)
        val syllables = reading.split(' ', '\'').map(::plain).filter { it.isNotEmpty() }
        if (input.isEmpty() || syllables.isEmpty()) return !complete
        if(input == syllables.joinToString(""))return true
        var positions = setOf(0)
        for ((index,syllable) in syllables.withIndex()) {
            positions = buildSet {
                for (start in positions) {
                    if(start>=input.length)continue
                    if (input.startsWith(syllable, start)) add(start + syllable.length)
                    if(syllable in listOf("nve","lve")&&input.startsWith(syllable.replace('v','u'),start))
                        add(start+syllable.length)
                    if (input[start] == syllable.first()) add(start + 1)
                    if ((!complete || index==syllables.lastIndex) && syllable.startsWith(input.substring(start))) add(input.length)
                    if (syllable.startsWith("zh") || syllable.startsWith("ch") || syllable.startsWith("sh")) {
                        if (input.startsWith(syllable.take(2), start)) add(start + 2)
                    }
                    if (Lexicon.fuzzyRules.isNotEmpty()) {
                        for (end in start + 1..min(input.length, start + syllable.length + 2)) {
                            if (fuzzyEquivalent(input.substring(start, end), syllable)) add(end)
                        }
                    }
                }
            }
            if (input.length in positions && (!complete || index==syllables.lastIndex)) return true
            if (positions.isEmpty()) return false
        }
        return false
    }

    fun presentation(raw:String,reading:String,fallback:String):String {
        if('\'' !in raw&&umlautAlias(raw,reading))return reading
        val exact = reading.split(' ', '\'').filter { it.isNotEmpty() }
        if (exact.isNotEmpty() && exact.joinToString("") == raw.replace("'", "")) {
            val boundaries = exact.runningFold(0) { at, syllable -> at + syllable.length }.toSet()
            var letters = 0
            if (raw.all { ch -> if (ch == '\'') letters in boundaries else { letters++; true } }) {
                return if('\'' in raw)fallback else exact.joinToString("'")
            }
            return fallback
        }
        val groups=align(raw,reading) ?: return fallback
        if(groups.all {it.typed==it.expected || it.typed==it.expected.take(1) ||
            (it.typed in listOf("zh","ch","sh") && it.expected.startsWith(it.typed))}) return fallback
        return groups.joinToString("'") {it.typed}
    }

    /** A single interpretation of the typed keys supplies both the separators
     * and marks. Offsets always refer to typed letters, never decoded letters. */
    internal class Display(val text:String,val marks:Feedback)

    /** Separators are input keys but do not consume letter offsets. Never
     * suppress or relocate one to make a candidate's reading fit. */
    internal fun manualDisplay(raw:String,first:Cand?,resolved:Boolean,previous:Display?):Display {
        val letters=raw.replace("'","")
        val frame=if(resolved)resolvedDisplay(letters,first,previous) else pendingDisplay(letters,previous)
        val explicit=IntArray(letters.length+1)
        var index=0
        for(ch in raw)if(ch=='\'')explicit[index]++ else index++
        val marks=frame.marks
        val swaps=marks.swaps.filter {explicit[it+1]==0}
        val text=buildString {
            var pos=0
            for(ch in frame.text) {
                if(ch=='\'') {
                    if(explicit[pos]==0)append(ch)
                } else {
                    repeat(explicit[pos++]){append('\'')}
                    append(ch)
                }
            }
            repeat(explicit[pos]){append('\'')}
        }
        return Display(text,if(swaps.size==marks.swaps.size)marks else Feedback(marks.errors,swaps))
    }

    /** A partially consumed head has no authority over the remaining letters. */
    internal fun resolvedDisplay(raw:String,first:Cand?,previous:Display?=null):Display {
        val spelling=first?.py
        if(first==null || spelling.isNullOrBlank() || first.n !in 1..raw.length) {
            return Display(Lexicon.streamingDisplay(raw),noMarks)
        }
        // A prefix candidate can end in the middle of a valid syllable.
        // Its consumption hint must not split that syllable on screen.
        if(Lexicon.isSyllablePrefix(raw) && !Lexicon.isCompleteSyllable(raw))
            return Display(raw,noMarks)
        val source=raw.take(first.n)
        val rest=raw.substring(first.n)
        val exact=spelling.replace(" ","").replace("'","")
        if(first.abbr && !first.correction)return Display(Lexicon.streamingDisplay(raw),noMarks)
        if(rest.isNotEmpty() && exact==source) {
            val last=spelling.substringAfterLast(' ').substringAfterLast('\'')
            if(Lexicon.isSyllablePrefix(last+rest.first()))
                return Display(Lexicon.streamingDisplay(raw),noMarks)
        }
        val suffix=if(rest.isEmpty())"" else "'"+Lexicon.streamingDisplay(rest)
        if(exact==source)return Display(spelling.replace(' ','\'')+suffix,noMarks)
        if(umlautAlias(source,exact))return Display(exact+suffix,noMarks)
        // Compare the complete reading before aligning syllables. A swap
        // straddling a boundary is one operation, not two substitutions.
        if(first.correction && correctionFlags and 2!=0 && source.length==exact.length) {
            val at=source.indices.firstOrNull {source[it]!=exact[it]} ?: -1
            if(at>=0 && at<source.lastIndex && source[at]==exact[at+1] && source[at+1]==exact[at] &&
                source.regionMatches(at+2,exact,at+2,source.length-at-2)) {
                var i=0
                val text=buildString {
                    for(ch in spelling) {
                        if(ch==' ' || ch=='\'')append('\'') else append(source[i++])
                    }
                }
                return Display(text+suffix,Feedback(BooleanArray(source.length),listOf(at)))
            }
        }
        val parts=align(source,spelling) ?: return Display(Lexicon.streamingDisplay(raw),noMarks)
        // A guessed substitution should not split the last exact syllable
        // of the preceding input, e.g. xie'i -> xi'ei -> xie'ixe.
        if(first.correction && parts.size>1 && previous!=null && parts[0].typed==parts[0].expected &&
            parts[1].typed!=parts[1].expected && !isInitial(parts[1])) {
            val literal=previous.text.substringBefore('\'')
            if(literal.length>parts.first().typed.length && raw.startsWith(literal) &&
                Lexicon.isCompleteSyllable(literal))return pendingDisplay(raw,previous)
        }
        val marks=if(correctionFlags==0)noMarks else feedback(parts,source.length)
        val separated=if(first.abbr || parts.all {isInitial(it) || it.typed==it.expected})
            Lexicon.streamingDisplay(raw) else parts.joinToString("'"){it.typed}+suffix
        return Display(separated,marks)
    }

    internal val noMarks=Feedback(BooleanArray(0),emptyList())

    private fun isInitial(g:Aligned)=g.typed==g.expected.take(1) ||
        (g.typed in listOf("zh","ch","sh") && g.expected.startsWith(g.typed))

    // Do not draw temporary separators inside a plausible transposition.
    // Only the open tail may join, never two legal full syllables. Leave the
    // actual error indicator to the decoder once it confirms the reading.
    private fun openTail(raw:String,text:String,marks:Feedback):Display {
        if(correctionFlags and 2!=0 && raw.length>=3 && '\'' in text) {
            var at=text.length
            var start=raw.length
            var incomplete=false
            while(at>0 && raw.length-start<6) {
                val cut=text.lastIndexOf('\'',at-1)+1
                start-=at-cut
                if(raw.length-start>6 || start<0)break
                if(!Lexicon.isCompleteSyllable(text.substring(cut,at)))incomplete=true
                if(incomplete && at<text.length && Lexicon.isSwappedSyllable(raw.substring(start)) &&
                    marks.swaps.none {it+1>=start} &&
                    (start until marks.errors.size).none {marks.errors[it]}) {
                    return Display(text.substring(0,cut)+raw.substring(start),marks)
                }
                at=cut-1
            }
        }
        return Display(text,marks)
    }

    /** Carry whole, unchanged syllables across an append or backspace. The
     * open end is resegmented immediately. A new reading replaces this view. */
    internal fun pendingDisplay(raw:String,previous:Display?):Display {
        if(Lexicon.isSyllablePrefix(raw))return Display(raw,noMarks)
        if(previous==null || raw.isEmpty())return openTail(raw,Lexicon.streamingDisplay(raw),noMarks)
        val marks=previous.marks
        var offset=0
        var kept=0
        var through=0
        val text=previous.text
        while(offset<text.length) {
            val end=text.indexOf('\'',offset).let {if(it<0)text.length else it}
            val size=end-offset
            if(size==0 || !raw.regionMatches(kept,text,offset,size))break
            val next=kept+size
            val corrected=marks.swaps.any { it>=kept && it+1<next } ||
                (kept until min(next,marks.errors.size)).any {marks.errors[it]}
            // Try the longer literal syllable before keeping a boundary, e.g.
            // xi -> xie and jin -> jing. A manual separator never goes here.
            if(next<raw.length && end==text.length && (Lexicon.isSyllablePrefix(raw.substring(kept,next+1)) ||
                    (!corrected && !Lexicon.isCompleteSyllable(raw.substring(kept,next)) &&
                        !(correctionFlags and 2!=0 && Lexicon.isSwappedSyllable(raw.substring(kept,next))))))break
            kept=next
            through=end
            offset=end+1
        }
        if(kept==0)return openTail(raw,Lexicon.streamingDisplay(raw),noMarks)
        val suffix=if(kept==raw.length)"" else "'"+Lexicon.streamingDisplay(raw.substring(kept))
        val retained=if(marks===noMarks || kept>=marks.errors.size)marks
            else Feedback(marks.errors.copyOf(kept),marks.swaps.filter {it+1<kept})
        return openTail(raw,text.substring(0,through)+suffix,retained)
    }

    fun feedback(raw:String,reading:String):Feedback {
        val groups=align(raw,reading) ?: return Feedback(BooleanArray(plain(raw).length),emptyList())
        return feedback(groups,plain(raw).length)
    }

    private fun feedback(groups:List<Aligned>,length:Int):Feedback {
        val errors=BooleanArray(length)
        val swaps=ArrayList<Int>()
        var offset=0
        for((index,group) in groups.withIndex()) {
            val partTyped=group.typed
            if(partTyped==group.expected || isInitial(group) ||
                (index==groups.lastIndex && (group.expected.startsWith(partTyped) ||
                    (Lexicon.isSyllablePrefix(partTyped) && !Lexicon.isCompleteSyllable(partTyped)))) ||
                (Lexicon.fuzzyRules.isNotEmpty() && fuzzyEquivalent(partTyped,group.expected))) {
                offset+=partTyped.length
                continue
            }
            val part=literalFeedback(group.typed,group.expected)
            part.errors.forEachIndexed {index,error ->errors[offset+index]=error}
            swaps.addAll(part.swaps.map {it+offset})
            offset+=group.typed.length
        }
        return Feedback(errors,swaps)
    }
    private fun literalFeedback(raw:String,reading:String):Feedback {
        val input=plain(raw);val tokens=reading.split(' ','\'').map(::plain).filter {it.isNotEmpty()}
        val target=tokens.joinToString("")
        val errors=BooleanArray(input.length)
        if(umlautAlias(input,target))return Feedback(errors,emptyList())
        if(input.isEmpty() || target.isEmpty() || input.length>128) return Feedback(errors,emptyList())
        // Full and mixed-initial spellings are not mistakes.
        var reachable=setOf(0)
        for(t in tokens) {
            reachable=reachable.flatMap {at ->
                buildList {if(input.startsWith(t,at)) add(at+t.length);if(input.getOrNull(at)==t.first()) add(at+1)}
            }.toSet()
        }
        if(input.length in reachable || abs(input.length-target.length)>2) return Feedback(errors,emptyList())
        val w=target.length+1;val dp=IntArray((input.length+1)*w);val steps=ByteArray(dp.size)
        for(i in 1..input.length) {dp[i*w]=i;steps[i*w]=1}
        for(j in 1..target.length) {dp[j]=j;steps[j]=2}
        for(i in 1..input.length) for(j in 1..target.length) {
            val at=i*w+j;var best=dp[at-w-1]+if(input[i-1]==target[j-1]) 0 else 1;var step=0
            if(dp[at-w]+1<best) {best=dp[at-w]+1;step=1}
            if(dp[at-1]+1<best) {best=dp[at-1]+1;step=2}
            if(i>1 && j>1 && input[i-1]==target[j-2] && input[i-2]==target[j-1] && dp[at-2*w-2]+1<=best) {best=dp[at-2*w-2]+1;step=3}
            dp[at]=best;steps[at]=step.toByte()
        }
        if(dp.last()>2) return Feedback(errors,emptyList())
        val swaps=ArrayList<Int>();var i=input.length;var j=target.length
        while(i>0 || j>0) when(steps[i*w+j].toInt()) {
            1 -> {errors[--i]=true}
            2 -> {if(i>0) errors[i-1]=true;j--}
            3 -> {swaps.add(i-2);i-=2;j-=2}
            else -> {if(input[i-1]!=target[j-1]) errors[i-1]=true;i--;j--}
        }
        return Feedback(errors,swaps)
    }
}
