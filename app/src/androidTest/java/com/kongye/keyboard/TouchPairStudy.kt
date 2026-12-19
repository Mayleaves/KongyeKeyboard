package com.kongye.keyboard

import org.json.JSONArray
import org.json.JSONObject

/** Development examples only. The rival word is a label, never an input to the ranker. */
internal object TouchPairStudy {
    data class Trial(val raw:String,val correct:String?,val rival:String,val target:String,
                     val group:String?=null,val thirdPy:String?=null,val thirdWord:String?=null) {
        val index=raw.indices.single {raw[it]!=rival[it]}
        init {
            check(raw.length==rival.length)
            val keyboard=listOf("qwertyuiop","asdfghjkl","zxcvbnm")
            check(keyboard.any {row->raw[index] in row && rival[index] in row &&
                kotlin.math.abs(row.indexOf(raw[index])-row.indexOf(rival[index]))==1})
        }
    }
    // For both legal spellings evaluate the two possible intentions on exactly
    // the same observation. The last eight examples only have a typo label.
    val trials=buildList {
        fun both(a:String,wa:String,b:String,wb:String) {
            add(Trial(a,wa,b,wb))
            add(Trial(b,wb,a,wa))
        }
        both("dan","但","san","三")
        both("kan","看","lan","蓝")
        both("hao","好","gao","高")
        both("shi","是","shu","书")
        both("shui","水","shuo","说")
        both("kaishi","开始","kaishu","楷书")
        both("dushi","都市","dushu","读书")
        both("shijie","世界","shujie","疏解")
        both("shidian","十点","shudian","书店")
        both("fuzhi","复制","guzhi","估值")
        add(Trial("cuesheng",null,"xuesheng","学生"))
        add(Trial("kisuan",null,"jisuan","计算"))
        add(Trial("xhidao",null,"zhidao","知道"))
        add(Trial("zaodhang",null,"zaoshang","早上"))
        add(Trial("zhonggio",null,"zhongguo","中国"))
        add(Trial("kaixim",null,"kaixin","开心"))
        add(Trial("weilau",null,"weilai","未来"))
        add(Trial("mingtiam",null,"mingtian","明天"))
    }
    // Disjoint follow-up, selected before looking at these pages. It asks
    // specifically about competing two-syllable readings, not all typing.
    val followup=buildList {
        fun both(a:String,wa:String,b:String,wb:String) {
            add(Trial(a,wa,b,wb))
            add(Trial(b,wb,a,wa))
        }
        both("jishi","及时","jishu","技术")
        both("zhishi","知识","zhishu","指数")
        both("jiaoshi","教师","jiaoshu","教书")
        both("shangshi","上市","shangshu","上述")
        both("shiguang","时光","shuguang","曙光")
        both("shiwu","食物","shuwu","书屋")
        both("shili","实力","shuli","梳理")
        both("shifa","事发","shufa","书法")
        both("gushi","故事","hushi","护士")
        both("guli","鼓励","huli","护理")
        both("huifu","回复","guifu","贵妇")
        both("haochu","好处","gaochu","高处")
    }
    val positions=listOf("center","toward","away")
    val masks=listOf(15,14,0)
    private fun reading(c:Cand)=c.py.orEmpty().replace(" ","").replace("'","")
    private fun exact(c:Cand,raw:String)=c.n==raw.length && !c.correction && !c.fuzzy && !c.abbr && reading(c)==raw
    private fun rank(page:List<Cand>,word:String?,sound:String):Int =
        page.indexOfFirst {it.w==word && it.n==sound.length && reading(it)==sound}+1
    private fun delta(taps:List<TapShadow.Tap>?,raw:String,alternative:String):Float? {
        if(taps==null || taps.size!=raw.length || alternative.length!=raw.length ||
            taps.indices.any {taps[it].letter!=raw[it] || it>0 && taps[it-1].order>=taps[it].order})return null
        val i=raw.indices.singleOrNull {raw[it]!=alternative[it]} ?: return null
        val distances=taps[i].distances
        return (distances[alternative[i]] ?: return null)-(distances[raw[i]] ?: return null)
    }

    // A single insertion on a private copy, using the displayed reading only.
    // No decoder calls, invented candidates, live mutations or selection events.
    private fun project(page:List<Cand>,raw:String,taps:List<TapShadow.Tap>?,mask:Int,protect:Boolean):List<Cand> {
        if(mask and 1==0 || taps==null || page.size<4 || protect && exact(page[2],raw))return page
        for(i in 3 until minOf(12,page.size)) {
            val c=page[i]
            if(c.n!=raw.length || c.fuzzy || c.abbr || c.py.isNullOrBlank())continue
            val diff=delta(taps,raw,reading(c)) ?: continue
            if(diff !in 0f..0.10f)continue
            return page.toMutableList().apply {add(2,removeAt(i))}
        }
        return page
    }
    private fun describe(c:Cand)=JSONArray(listOf(c.w,c.py.orEmpty(),c.n,c.correction,c.abbr,c.fuzzy))
    // Only score candidates already on this page. Neither intended letter nor
    // any evaluation label is available here. Keep actual distances in memory.
    private fun eligibleRanks(raw:String,page:List<Cand>,taps:List<TapShadow.Tap>?,mask:Int):List<Int> {
        if(mask and 1==0 || taps==null)return emptyList()
        return (0 until minOf(48,page.size)).filter {i->
            val c=page[i]
            c.n==raw.length && !c.fuzzy && !c.abbr &&
                delta(taps,raw,reading(c))?.let {it in 0f..0.10f}==true
        }.map {it+1}
    }
    fun inspect(t:Trial,mask:Int,position:String,taps:List<TapShadow.Tap>,page:List<Cand>,row:JSONObject) {
        check(page.isNotEmpty() && taps.size==t.raw.length && taps.indices.all {taps[it].letter==t.raw[it]})
        val difference=delta(taps,t.raw,t.rival)
        val raw=t.raw
        val saved=page.toList()
        val guarded=project(page,raw,taps,mask,true)
        val plain=project(page,raw,taps,mask,false)
        val wrong=taps.toMutableList().apply {set(t.index,taps[t.index].copy(letter=t.rival[t.index]))}
        for(bad in listOf(null,taps.dropLast(1),wrong))
            check(project(page,raw,bad,mask,true)===page)
        if(t.group!=null) {
            val matches=eligibleRanks(raw,page,taps,mask)
            for(bad in listOf(null,taps.dropLast(1),wrong))
                check(eligibleRanks(raw,page,bad,mask).isEmpty())
            fun strict(word:String?,sound:String?)=page.indexOfFirst {
                it.w==word && it.n==raw.length && reading(it)==sound
            }+1
            val labels=listOf(strict(t.correct,raw),strict(t.target,t.rival),strict(t.thirdWord,t.thirdPy))
            row.put("group",t.group).put("strict",JSONArray(labels))
                .put("labelHits",JSONArray(labels.map {if(it==0)JSONObject.NULL else describe(page[it-1])}))
                .put("first48",JSONArray(page.take(48).map(::describe)))
                .put("eligibleRanks",JSONArray(matches)).put("extendedFallbackChecks",3)
            check(matches.firstOrNull {it in 4..12}==plain.let {list->
                if(list===page)null else page.indexOfFirst {it===list[2]}+1
            })
        }
        val eligible=page.take(12).drop(3).indexOfFirst {it.n==raw.length && !it.fuzzy && !it.abbr &&
            delta(taps,raw,reading(it))?.let {d->d in 0f..0.10f}==true}
        row.put("raw",raw).put("correct",t.correct ?: JSONObject.NULL).put("rival",t.rival)
            .put("target",t.target).put("index",t.index).put("mask",mask).put("position",position)
            .put("delta",difference ?: JSONObject.NULL).put("count",page.size)
            .put("first12",JSONArray(page.take(12).map(::describe)))
            .put("targetTextRank",page.indexOfFirst {it.w==t.target}+1)
            .put("possibleMove",if(eligible<0)0 else eligible+4)
        for((name,list) in listOf("base" to page,"guarded" to guarded,"plain" to plain)) {
            val moved=if(list===page)0 else page.indexOfFirst {it===list[2]}+1
            if(list!==page) {
                check(mask and 1==1 && moved in 4..12 && list.size==page.size)
                val expected=page.toMutableList().apply {add(2,removeAt(moved-1))}
                check(expected.indices.all {expected[it]===list[it]})
            }
            row.put(name,JSONObject().put("movedFrom",moved)
                .put("correctRank",rank(list,t.correct,raw)).put("targetRank",rank(list,t.target,t.rival))
                .put("exactTop3",JSONArray(list.take(3).filter {exact(it,raw)}.map {it.w})))
        }
        check(page.size==saved.size && page.indices.all {page[it]===saved[it]})
        check(page.take(3).filter {exact(it,raw)}.all {c->guarded.take(3).any {it===c}})
        check(position=="toward" || difference==null)
        row.put("fallbackChecks",3).put("identityPreserved",true)
    }
}
