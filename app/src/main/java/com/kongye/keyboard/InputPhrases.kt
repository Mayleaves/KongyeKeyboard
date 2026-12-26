package com.kongye.keyboard

import android.content.Context

/** Small explicit additions to the bundled vocabulary, independent of native
 * frequency tables. Literal letter/Chinese names use exact input only. */
internal object InputPhrases {
    private data class Phrase(val word:String,val code:String,val reading:String?,val abbreviated:Boolean=false)
    @Volatile private var entries:Map<String,List<Phrase>> = emptyMap()
    private var byLength:Map<Int,List<Phrase>> = emptyMap()

    @Synchronized fun load(ctx:Context) {
        if(entries.isNotEmpty())return
        val phrases=ctx.assets.open("input-phrases.tsv").bufferedReader().useLines {lines->
            lines.filter {it.isNotBlank()}.flatMap {line->
                val fields=line.split('\t')
                require(fields.size in 3..4)
                val (word,code,py)=fields
                require(word.isNotBlank() && code.length in 2..32 && code.all {it in 'a'..'z'})
                val reading=py.takeUnless {it=="-"}
                require(reading==null || reading.replace(" ","")==code &&
                    reading.split(' ').all {Lexicon.isCompleteSyllable(it)} &&
                    reading.split(' ').size==word.codePointCount(0,word.length))
                // Literal names may list exact abbreviated spellings in the last
                // column. Never infer a syllable or a typo from the Latin prefix.
                val aliases=fields.getOrNull(3)?.split(',').orEmpty()
                require(aliases.isEmpty() || reading==null && aliases.distinct().size==aliases.size &&
                    aliases.all {alias->alias.length in 2 until code.length && alias.all {it in 'a'..'z'}})
                listOf(Phrase(word,code,reading))+aliases.map {Phrase(word,it,null,abbreviated=true)}
            }.toList()
        }
        require(phrases.size<=128)
        byLength=phrases.filter {it.reading!=null}.groupBy {it.code.length}
        entries=phrases.groupBy {it.code}
    }

    fun include(keys:List<String>,page:List<Cand>,abbr:Boolean=true):List<Cand> {
        // Grouped keys and explicit separators keep their original interpretation.
        if(keys.size !in 2..32 || keys.any {it.length!=1 || it[0] !in 'a'..'z'})return page
        val raw=keys.joinToString("")
        val matched=entries[raw].orEmpty()
        val exact=if(abbr || matched.isEmpty())matched else matched.filterNot {it.abbreviated}
        val found=if(exact.isNotEmpty())exact else {
            if(SpellingAssist.correctionFlags and 1==0)return page
            byLength[raw.length].orEmpty().filter {p->
                raw.indices.count {raw[it]!=p.code[it]}==1 &&
                    SpellingAssist.repairDistance(raw,p.code)==1
            }.take(2)
        }
        if(found.isEmpty())return page
        val additions=found.map {p->
            val corrected=p.code!=raw
            page.firstOrNull {it.w==p.word && it.n==raw.length} ?: Cand(
                p.word,raw.length,null,-50f,abbr=p.abbreviated,py=p.reading,
                mask=if(corrected)SpellingAssist.feedback(raw,p.reading!!).errors else null,
                correction=corrected
            )
        }
        val words=additions.map {it.w}.toSet()
        // Keep personal/native leaders and expose the requested vocabulary next.
        if(page.firstOrNull()?.let {it.w in words && it.n==raw.length}==true)return page
        val rest=page.filterNot {it.w in words && it.n==raw.length}
        return rest.take(1)+additions+rest.drop(1)
    }
}
