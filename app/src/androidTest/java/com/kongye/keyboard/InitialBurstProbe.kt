package com.kongye.keyboard

import org.fcitx.fcitx5.android.core.Fcitx
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService

/** Dedicated emulator only. Compare the same released decoder with a one-query
 * eligibility override. Neither candidate text nor personal data leaves memory. */
object InitialBurstProbe {
    private data class Page(val words:List<Cand>,val final:List<Cand>,val preedit:String,val nativeText:List<String>)
    private fun signature(page:List<Cand>) = page.map { c ->
        listOf(c.w,c.py,c.n,c.mask?.toList(),c.correction,c.fuzzy,c.abbr,c.sentence,c.inputDisplay,
            c.nativeChoice?.schema,c.nativeChoice?.raw,c.nativeChoice?.source,c.secondaryRepair,c.repairBackfill)
    }

    fun run(out:JSONObject, mode:String) {
        check(android.os.Build.HARDWARE=="ranchu" && android.os.Build.MODEL.startsWith("sdk_"))
        val engine=FcitxEngine
        fun field(name:String)=engine.javaClass.getDeclaredField(name).apply {isAccessible=true}.get(engine)
        val owner=field("owner") as ExecutorService
        @Suppress("UNCHECKED_CAST")
        val cache=field("batchEligibility") as MutableMap<String,Boolean>
        val original=owner.submit<Map<String,Boolean>> {cache.toMap()}.get()
        val savedFlags=SpellingAssist.correctionFlags
        val pairs=mode=="initial-pairs"
        val review=mode=="initial-order"
        val initials="bpmfdtnlgkhjqxzcsryw"
        val groups=if(review)listOf("by","bz","dm","lq","mp","ng","nk","nt","sz","wy","yk","yp","yt").map { it to "" }
        else if(pairs)initials.flatMap {a->initials.filter {it!=a}.map {b->"$a$b" to ""}}
        else listOf("sj","yw","shyju","cp","lt","zd","wx","wtkl").map { it to "" }+
            listOf("sj" to "s","yw" to "y","shyju" to "sh","shyju" to "shy","shyju" to "shyj")
        val rows=JSONArray()
        out.put("cases",rows)
        fun query(raw:String,from:String,experiment:Boolean,full:Boolean,details:JSONObject):Page {
            PinyinEngine.endInput()
            if(from.isNotEmpty())FcitxEngine.primaryCandidates(from.map(Char::toString)){true}
            val keys=raw.map(Char::toString)
            val inject=experiment && raw.length-from.length>=2
            // All changes to the native owner's LRU happen on its own thread.
            val prior=owner.submit<Boolean?> {
                val value=cache[raw]
                if(inject)cache[raw]=true
                value
            }.get()
            val before=engine.batchCounters()
            var first=emptyList<Cand>()
            var preedit=""
            var nativeText=emptyList<String>()
            val result=try {
                val start=System.nanoTime()
                PinyinEngine.candidatesLive(keys,true,{true}) { page ->
                    val elapsed=System.nanoTime()-start
                    // The callback is executed by the Fcitx owner. Restore the
                    // policy before any subsequent repair, replay or selection.
                    if(inject) {if(prior==null)cache.remove(raw) else cache[raw]=prior}
                    first=page
                    preedit=Fcitx.preedit
                    // Re-read the same native window at the callback, before
                    // the secondary queries. This is not the first fetch itself.
                    if(review)nativeText=Fcitx.getFcitxCandidates(0,12).orEmpty().map {it.text}
                    details.put("ms",elapsed/1e6)
                    if(!full)throw CancellationException()
                }
            }catch(_:CancellationException) {
                check(!full && first.isNotEmpty())
                emptyList()
            }finally {
                owner.submit { if(inject) {if(prior==null)cache.remove(raw) else cache[raw]=prior} }.get()
            }
            val after=engine.batchCounters()
            details.put("hits",after[1]-before[1]).put("letters",after[2]-before[2])
                .put("nativeErrors",after[5]-before[5]).put("count",first.size)
                .put("rawIntact",preedit.filter {it in 'a'..'z'}==raw)
            check(first.isNotEmpty())
            if(!full) {
                val index=first.indexOfFirst { it.nativeChoice?.schema=="fcitx/pinyin" }
                details.put("selectedRank",index+1)
                if(index>=0) {
                    val c=first[index]
                    val consumed=runCatching {engine.consume(c,false)}.getOrDefault(-1)
                    details.put("expected",c.n).put("consumed",consumed)
                }
            }
            return Page(first,result,preedit,nativeText)
        }
        try {
            for(flags in listOf(0,15)) {
                SpellingAssist.correctionFlags=flags
                // Warm and configure outside the measured replay.
                PinyinEngine.endInput()
                FcitxEngine.primaryCandidates(listOf("n","i")){true}
                val rounds=when {
                    review -> (0..11).toList()
                    pairs -> listOf(0,1,6)
                    else -> (0..6).toList()
                }
                // Per-input equality IDs are meaningful only in this process
                // and flag setting. No word or stable word digest is exported.
                val signatures=mutableMapOf<String,MutableMap<List<List<Any?>>,Int>>()
                val nativePages=mutableMapOf<String,MutableMap<List<String>,Int>>()
                for(round in rounds) for((idx,group) in groups.withIndex()) {
                    val (raw,from)=group
                    val control=if(review)round%3==0 else round==0 || round==5
                    val full=review || round>=5
                    val row=JSONObject().put("input",raw).put("from",from).put("flags",flags)
                        .put("round",round).put("control",control).put("full",full)
                    rows.put(row)
                    val left=JSONObject();val right=JSONObject()
                    row.put("baseline",left).put("trial",right)
                    val a:Page
                    val b:Page
                    val baselineFirst=if(pairs)(idx+round+(if(flags==0)0 else 1))%2==0 else round%2==0
                    row.put("baselineFirst",baselineFirst)
                    if(baselineFirst) {
                        a=query(raw,from,false,full,left)
                        b=query(raw,from,!control,full,right)
                    }else{
                        b=query(raw,from,!control,full,right)
                        a=query(raw,from,false,full,left)
                    }
                    val firstA=signature(a.words);val firstB=signature(b.words)
                    val finalA=signature(a.final);val finalB=signature(b.final)
                    if(review) {
                        val ids=signatures.getOrPut(raw){mutableMapOf()}
                        fun id(s:List<List<Any?>>)=ids.getOrPut(s){ids.size+1}
                        left.put("firstId",id(firstA)).put("finalId",id(finalA))
                        right.put("firstId",id(firstB)).put("finalId",id(finalB))
                        val pages=nativePages.getOrPut(raw){mutableMapOf()}
                        left.put("nativeId",pages.getOrPut(a.nativeText){pages.size+1}).put("nativeCount",a.nativeText.size)
                        right.put("nativeId",pages.getOrPut(b.nativeText){pages.size+1}).put("nativeCount",b.nativeText.size)
                        row.put("sameFirstText",a.words.map {it.w}==b.words.map {it.w})
                            .put("sameFinalText",a.final.map {it.w}==b.final.map {it.w})
                    }
                    fun changedAt(x:List<*>,y:List<*>)=(0 until maxOf(x.size,y.size)).firstOrNull {
                        x.getOrNull(it)!=y.getOrNull(it)
                    }?.plus(1)
                    if(firstA!=firstB)row.put("firstDifference",changedAt(firstA,firstB))
                    if(finalA!=finalB)row.put("finalDifference",changedAt(finalA,finalB))
                    if(a.nativeText!=b.nativeText)row.put("nativeDifference",changedAt(a.nativeText,b.nativeText))
                    row.put("samePreedit",a.preedit==b.preedit)
                        .put("sameFirst",firstA==firstB).put("sameTop",firstA.first()==firstB.first())
                        .put("sameConsumption",left.optInt("selectedRank")==right.optInt("selectedRank") &&
                            left.optInt("consumed")==right.optInt("consumed"))
                    if(full)row.put("sameFinal",finalA==finalB)
                }
            }
        }finally{
            SpellingAssist.correctionFlags=savedFlags
            val restored=owner.submit<Boolean> {cache.clear();cache.putAll(original);cache==original}.get()
            out.put("policyRestored",restored)
            check(restored)
        }
    }
}
