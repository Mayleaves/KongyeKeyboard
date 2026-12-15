package com.kongye.keyboard

/** A narrow repeated-sound question path, not a larger global edit budget. */
internal object RepeatedSlipRepair {
    @Volatile var enabled=true
    data class Plan(val spelling:String,val sound:String,val anchorWord:String,val anchorScore:Int,val localCost:Int)

    fun plan(raw:String,current:()->Boolean):Plan? {
        if(raw.length !in 10..32||raw.any{it !in 'a'..'z'}||SpellingAssist.correctionFlags and 11!=11)return null
        val out=ArrayList<Plan>()
        for(n in 2..4) {
            if(!current())throw java.util.concurrent.CancellationException()
            val end=n*2+2
            if(end+2>raw.length||raw.substring(n,n+2)!="bu"||raw.take(n)!=raw.substring(n+2,end)||Lexicon.isCompleteSyllable(raw.take(n)))continue
            val bad=raw.take(n)
            val sounds=Lexicon.pinyinSyllables().filter{s->s.length==n&&s[0]==bad[0]&&s.indices.count{s[it]!=bad[it]}==1&&SpellingAssist.singleTokenCorrection(bad,s)}
            if(sounds.size!=1)continue
            val sound=sounds.single();val tail=raw.drop(end)
            val parts=Lexicon.streamingDisplay(tail.map(Char::toString)).split(39.toChar())
            if(parts.joinToString("")!=tail)continue
            var offset=0
            val boundaries=parts.map{offset+=it.length;offset}.filter{it in 2..6&&it<tail.length}
            for(entry in Lexicon.repairAnchors(sound))for(k in boundaries) {
                if(!current())throw java.util.concurrent.CancellationException()
                val typed=tail.take(k);val rest=tail.drop(k)
                if(!SpellingAssist.missingAdjacentSwap(typed,entry.syl[1])||SpellingAssist.repairDistance(typed,entry.syl[1])!=2)continue
                if(Lexicon.streamingDisplay(rest.map(Char::toString)).split(39.toChar()).any{!Lexicon.isCompleteSyllable(it)})continue
                out.add(Plan(sound+"bu"+entry.p+rest,sound,entry.w,entry.sc,SpellingAssist.wordCost(typed,entry.syl[1])))
            }
        }
        return out.distinctBy{it.spelling}.minWithOrNull(java.util.Comparator{a,b->
            val c=java.lang.Integer.compare(a.localCost,b.localCost)
            if(c!=0)c else {val f=java.lang.Integer.compare(b.anchorScore,a.anchorScore);if(f!=0)f else a.spelling.compareTo(b.spelling)}
        })
    }

    fun accepts(plan:Plan,hit:RimeBridge.Candidate):Boolean {
        val sounds=hit.pinyin.split(' ')
        return hit.type in listOf("sentence","phrase")&&hit.end==plan.spelling.length&&hit.pinyin.replace(" ","")==plan.spelling&&
            sounds.size in 4..10&&sounds.take(3)==listOf(plan.sound,"bu",plan.sound)&&sounds.all(Lexicon::isCompleteSyllable)&&
            hit.text.codePointCount(0,hit.text.length)==sounds.size&&hit.text.all{it in '一'..'鿿'}&&
            hit.text[0]==hit.text[2]&&hit.text[1]=='不'&&hit.text.substring(2,4)==plan.anchorWord
    }
}
