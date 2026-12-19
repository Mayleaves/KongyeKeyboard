package com.kongye.keyboard

import android.content.Context
import org.json.JSONArray

/** Exact whole-input associations. They never change normal word ranking,
 * participate in spelling correction or train the user's Chinese dictionary.
 */
object PinyinExpressions {
    // Place exact number symbols after English recognition and expansion have
    // merged their rows. They are independent of emoji and the four-item cap.
    private val numberPairs=mapOf(
        "yi" to "①Ⅰ", "er" to "②Ⅱ", "san" to "③Ⅲ", "si" to "④Ⅳ", "wu" to "⑤Ⅴ",
        "liu" to "⑥Ⅵ", "qi" to "⑦Ⅶ", "ba" to "⑧Ⅷ", "jiu" to "⑨Ⅸ", "shi" to "⑩Ⅹ"
    )
    internal fun withNumberSymbols(raw:String,words:List<Cand>):List<Cand> {
        val pair=numberPairs[raw] ?: return words
        if(words.isEmpty())return words
        val circle=pair[0].toString()
        val roman=pair[1].toString()
        // Expanded pages may already carry the ordinary row. Keep exactly one
        // copy of each symbol, with no reading or native learning provenance.
        val result=ArrayList<Cand>(words.size+2)
        for(c in words)if(c.w!=circle && c.w!=roman)result.add(c)
        val at=minOf(4,result.size)
        result.add(at,Cand(circle,raw.length,null,-50f))
        result.add(at+1,Cand(roman,raw.length,null,-50f))
        return result
    }

    private class Expression(val text:String,val label:String)
    private var byCode:Map<String,List<Expression>> = emptyMap()
    private var byWord:Map<String,List<Expression>> = emptyMap()
    @Synchronized fun load(ctx:Context) {
        if(byWord.isNotEmpty()) return
        val codes=LinkedHashMap<String,MutableList<Expression>>()
        val words=LinkedHashMap<String,List<Expression>>()
        ctx.assets.open("pinyin-expressions.tsv").bufferedReader().useLines {lines -> lines.forEach {line ->
            val fields=line.split('\t')
            if(fields.size==3) {
                val json=JSONArray(fields[2])
                val items=(0 until json.length()).map {Expression(json.getString(it),fields[0])}
                words[fields[0]]=items
                for(code in fields[1].split(',')) codes.getOrPut(code) {ArrayList()}.addAll(items)
            }
        } }
        byWord=words;byCode=codes
    }
    fun insert(candidates:List<Cand>,keys:List<String>):List<Cand> {
        val length=keys.count {it!="'"}
        if(length<2) return candidates
        val exact=if(keys.all {it.length==1}) byCode[keys.joinToString("").replace("'","")].orEmpty() else emptyList()
        val recognized=candidates.asSequence().filter {it.n==length && !it.correction}.take(12)
            .flatMap {byWord[it.w].orEmpty().asSequence()}.toList()
        val expressions=(exact+recognized).distinctBy {it.text}.filter {item -> candidates.none {it.w==item.text}}.take(4)
        if(expressions.isEmpty()) return candidates
        val at=minOf(4,candidates.size)
        val matches=expressions.map {Cand(it.text,length,null,-50f)}
        return candidates.take(at)+matches+candidates.drop(at)
    }
}
