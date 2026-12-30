package com.kongye.keyboard

import android.content.Context

/** Test-only mirror of EnglishInput's page assembly. Replace only the three
 * lookup operations. Keep the original object and its maps untouched. */
internal class UnifiedEnglishPages(
    private val ctx: Context, private val index: UnifiedEnglishIndex,
    private val common: List<String>, private val names: Map<String,String>,
    private val contractions: List<String>
) {
    fun candidates(raw:String,checkCorrection:Boolean=true):List<Cand> {
        val lower=raw.lowercase()
        val prefix=index.prefix(lower)
        val words=LinkedHashSet<String>();words.add(raw)
        if(lower=="i") words.add("I")
        words.addAll(prefix.take(4))
        val matchingContractions=if(lower.isEmpty())emptyList()
            else contractions.filter {it.lowercase().replace("'","").startsWith(lower)}
        words.addAll(matchingContractions)
        words.addAll(prefix.drop(4))
        if(checkCorrection && lower.length>=3 && V3Prefs.enabled(ctx,V3Prefs.EN_CORRECT)) {
            val nearby=index.nearby(lower)
            if(prefix.isEmpty() && matchingContractions.isEmpty() && nearby.isNotEmpty()) {
                words.clear();words.addAll(nearby);words.add(raw)
            } else words.addAll(nearby)
        }
        return words.take(20).map {word->
            val display=when {
                raw.length>1 && raw.all {it.isUpperCase()} -> word.uppercase()
                raw.firstOrNull()?.isUpperCase()==true -> word.replaceFirstChar {it.uppercase()}
                else -> word
            }
            Cand(display,raw.length,null,0f)
        }.distinctBy {it.w}
    }
    fun mixed(raw:String,base:List<Cand>):List<Cand> {
        if(!V3Prefs.enabled(ctx,V3Prefs.MIXED) || raw.any {it !in 'a'..'z'})return emptyList()
        return base.filter {it.n in 2 until raw.length-2 && it.w.any {ch->ch in '一'..'鿿'}}
            .filter {it.py?.replace(" ","")?.replace("'","")==raw.take(it.n)}
            .sortedWith(Comparator { a, b -> b.n - a.n }).mapNotNull {prefix->
                val tail=raw.drop(prefix.n)
                if(tail !in index)null else Cand(prefix.w+tail,raw.length,null,prefix.score)
            }.distinctBy {it.w}.take(2)
    }
    /** Exact English words are offered independently of Chinese/English mixed input. */
    fun recognize(raw: String, base: List<Cand>): List<Cand> {
        if (!V3Prefs.enabled(ctx, V3Prefs.RECOGNIZE_ENGLISH, true) ||
            raw.length < 2 || raw.any { it !in 'a'..'z' }) return base
        if (raw !in index) return base
        val word = names[raw] ?: raw
        val candidate = Cand(word, raw.length, null, 0f,inputDisplay=raw)
        val result = base.filterNot { it.w == word && it.n == raw.length }.toMutableList()
        // A complete pinyin spelling may also be an English word (fan, man,
        // can...). Keep a block of four whole single characters together.
        // Other complete spellings still reserve three Chinese choices.
        val pinyin = Lexicon.decode(raw)
        val completePinyin = pinyin.joinToString("") == raw &&
            pinyin.all { it in Lexicon.pinyinSyllables() }
        val chineseEnd = if(completePinyin) result.indices.filter {index->
            val c=result[index]
            c.n==raw.length && !c.correction &&
                c.py.orEmpty().replace(" ","").replace("'","")==raw &&
                c.w.codePoints().anyMatch {Character.UnicodeScript.of(it)==Character.UnicodeScript.HAN}
        }.take(3).lastOrNull()?.plus(1) else null
        val position = if (raw.length in 3..6 && result.size>=4 && (0..3).all {PinyinEngine.exactSingle(raw,result[it])}) 4
            else if (raw !in names && raw !in common && result.firstOrNull()?.let {EnglishInput.fullAndInitial(raw,it)}==true) 1
            else if (raw in names || raw.length >= 3 && !completePinyin) 0
            else maxOf(minOf(1,result.size),chineseEnd ?: 0)
        result.add(position, candidate)
        return result
    }
}
