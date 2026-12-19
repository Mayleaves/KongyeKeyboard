package com.kongye.keyboard

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/** Differential test against the two original segmentation loops. Fixed synthetic
 * data only. Run outside the editor, the candidate cache and the UI thread. */
object RepairScoringProbe {
    fun run():JSONObject {
        val sounds=Lexicon.pinyinSyllables()
        check(sounds.size>=400)
        val set=sounds.toHashSet()
        fun oldQuality(raw:String):Float {
            val dp=FloatArray(raw.length+1) {1000f};dp[0]=0f
            for(i in raw.indices) {
                dp[i+1]=min(dp[i+1],dp[i]+if(raw[i] in "bpmfdtnlgkhjqxrzcsyw") .3f else 3.4f)
                for(s in sounds)if(raw.startsWith(s,i))dp[i+s.length]=min(dp[i+s.length],dp[i]+.08f)
            }
            return dp.last()
        }
        fun oldScore(word:String):Int {
            val dp=IntArray(word.length+1){10000};dp[0]=0
            for(i in word.indices)if(dp[i]<10000)for(n in 1..min(6,word.length-i)) {
                if(word.substring(i,i+n) in set)dp[i+n]=min(dp[i+n],dp[i]+10+if(n==1)8 else 0)
            }
            return dp.last()
        }
        val seeds=listOf("yi","nve","lue","shyju","xihun","kuiale","tingbuchuali","tingbuchulai",
            "kanjie","kaoshi","byui","zhoumoqugongyuansanbu","jintiandehuiyiyijingjieshule","z".repeat(40))
        val swapped=seeds.flatMap {s-> (0 until s.lastIndex).map {s.substring(0,it)+s[it+1]+s[it]+s.substring(it+2)} }
        val added=seeds.take(10).flatMap {s->(0..s.length).flatMap {j->('a'..'z').map {s.take(j)+it+s.drop(j)}}}
        val index=checkNotNull(Lexicon.repairSyllables)
        val inputs=(sounds+seeds+swapped+added).distinct()
        for(s in inputs) {
            check(index.quality(s).toBits()==oldQuality(s).toBits())
            check(index.score(s)==oldScore(s))
        }
        // Alternate invocation order to spread warmup and GC across both implementations.
        val oldNs=JSONArray()
        val newNs=JSONArray()
        fun time(old:Boolean,record:Boolean):Int {
            val start=System.nanoTime()
            var hash=1
            for(s in swapped)hash=31*hash+(if(old)oldQuality(s)else index.quality(s)).toBits()
            for(s in added)hash=31*hash+if(old)oldScore(s)else index.score(s)
            val elapsed=System.nanoTime()-start
            if(record)(if(old)oldNs else newNs).put(elapsed)
            return hash
        }
        repeat(12) { n->check(time(n%2==0,n>=2)==time(n%2!=0,n>=2)) }
        return JSONObject().put("distinctInputs",inputs.size).put("syllables",sounds.size)
            .put("swapScoresPerRound",swapped.size).put("insertScoresPerRound",added.size)
            .put("originalNs",oldNs).put("indexedNs",newNs)
    }
}
