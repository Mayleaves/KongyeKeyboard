package com.kongye.keyboard

import android.content.Context

/** Whole phrases missing from the native initial beam. Do not manufacture
 * arbitrary pairs of dictionary words or change the full-spelling decoder. */
internal object PhraseAbbreviations {
    private class Form(val entry:Entry,val boundaries:List<Int>)
    @Volatile private var index:Map<String,List<Form>> = emptyMap()
    @Volatile private var dictionary:Map<String,List<Entry>> = emptyMap()
    @Volatile private var extras:Map<String,List<Entry>> = emptyMap()

    // Reuse common fixed phrases. Also retain lower-frequency long phrases
    // whose adjacent initials can be misread as a single digraph (s+h, etc.).
    fun indexDictionary(entries:Array<Entry>) {
        dictionary=entries.asSequence().filter {e->
            !e.user && e.syl.size in 3..6 && e.syl.size==e.w.length &&
                (e.sc>=49 || e.syl.size>=4 && e.sc>=40 &&
                    ("sh" in e.ini || "zh" in e.ini || "ch" in e.ini))
        }.groupBy {it.ini.take(2)}
    }

    private fun matches(raw:String,parts:Array<String>,i:Int=0,at:Int=0):Boolean {
        if(i==parts.size)return at==raw.length
        val start=if(i>0 && raw.getOrNull(at)=='\'')at+1 else at
        val s=parts[i]
        if(raw.getOrNull(start)!=s[0])return false
        return matches(raw,parts,i+1,start+1) ||
            s.length>1 && raw.startsWith(s,start) && matches(raw,parts,i+1,start+s.length)
    }

    private fun lookup(raw:String,code:String):Entry? {
        var best:Entry?=null
        val extraBuckets=extras
        val fixedBuckets=dictionary
        // The second initial follows either one letter or a full first
        // syllable. No global scan or dependence on the display segmentation.
        for(pos in 1..minOf(6,code.length-2)) {
            if(pos>1 && !Lexicon.isCompleteSyllable(code.take(pos)))continue
            val key="${code[0]}${code[pos]}"
            for(e in extraBuckets[key].orEmpty()) {
                if(code.length>=e.syl.size && code.length<e.p.length && matches(raw,e.syl))return e
            }
            for(e in fixedBuckets[key].orEmpty()) {
                if(code.length<e.syl.size || code.length>=e.p.length || e.sc<=(best?.sc ?: -1))continue
                if(matches(raw,e.syl))best=e
            }
        }
        return best
    }

    private fun alternative(raw:String,code:String,page:List<Cand>):List<Cand> {
        if(code.length !in 3..35 || Lexicon.isCompleteSyllable(code))return page
        val e=lookup(raw,code) ?: return page
        // A mixed abbreviation can itself spell a common word (dan shi vs
        // d'an'shi). Do not displace the original full-spelling choices.
        for(i in 0 until minOf(3,page.size)) {
            val c=page[i]
            if(c.n==code.length && !c.correction && !c.fuzzy &&
                c.py?.replace(" ","")==code)return page
        }
        val at=page.indexOfFirst {it.w==e.w}
        if(at in 0..2)return page
        val c=Cand(e.w,code.length,e,0f,abbr=true,py=e.syl.joinToString(" "))
        return page.toMutableList().apply {
            if(at>=0)removeAt(at)
            add(minOf(1,size),c)
        }
    }

    @Synchronized fun load(ctx:Context) {
        if(index.isNotEmpty())return
        val forms=HashMap<String,MutableList<Form>>()
        ctx.assets.open("phrase-abbreviations.tsv").bufferedReader().useLines { lines->
            for(line in lines.filter {it.isNotBlank()}) {
                val (word,reading)=line.split('\t')
                val parts=reading.split(' ')
                require(parts.size in 3..6 && parts.size==word.codePointCount(0,word.length) &&
                    parts.all {s->s.isNotEmpty() && s.all {it in 'a'..'z'}})
                val entry=Entry(parts.toTypedArray(),word,0)
                // At most 63 forms per entry. A typed separator must coincide
                // with a boundary in this particular full/initial combination.
                for(mask in 0 until ((1 shl parts.size)-1)) {
                    val tokens=parts.mapIndexed {i,s->if(mask and (1 shl i)==0)s.take(1) else s}
                    val code=tokens.joinToString("")
                    if(code==entry.p)continue
                    val ends=tokens.runningFold(0) {at,s->at+s.length}.drop(1).dropLast(1)
                    forms.getOrPut(code){ArrayList()}.add(Form(entry,ends))
                }
            }
        }
        extras=ctx.assets.open("phrase-alternatives.tsv").bufferedReader().useLines {lines->
            lines.filter {it.isNotBlank()}.map {line->
                val (word,reading)=line.split('\t')
                val parts=reading.split(' ')
                require(parts.size in 3..6 && parts.size==word.length &&
                    parts.all {s->s.isNotEmpty() && s.all {it in 'a'..'z'}})
                Entry(parts.toTypedArray(),word,0)
            }.groupBy {it.ini.take(2)}
        }
        index=forms
    }

    fun include(raw:String,page:List<Cand>):List<Cand> {
        if(raw.length !in 3..41)return page
        val marked='\'' in raw
        val code=if(marked)raw.replace("'","") else raw
        if(marked && (raw.startsWith("'") || raw.endsWith("'") || "''" in raw))return page
        val forms=index[code] ?: return alternative(raw,code,page)
        val marks=if(marked)Lexicon.splitMarks(raw).second else emptyList()
        val entries=forms.asSequence().filter {it.boundaries.containsAll(marks)}
            .map {it.entry}.distinctBy {it.w}.take(3).toList()
        if(entries.isEmpty())return page
        val choices=entries.map {e->Cand(e.w,code.length,e,0f,abbr=true,py=e.syl.joinToString(" "))}
        val rest=page.filterNot {c->entries.any {it.w==c.w}}
        // Keep an existing dictionary match or literal full reading ahead
        // of abbreviations. Personal choices are merged by the caller.
        val first=rest.firstOrNull()
        val keep=first!=null && first.n==code.length && !first.correction &&
            (first.py?.replace(" ","")==code || Lexicon.knownWord(first.w))
        return if(keep)rest.take(1)+choices+rest.drop(1) else choices+rest
    }
}
