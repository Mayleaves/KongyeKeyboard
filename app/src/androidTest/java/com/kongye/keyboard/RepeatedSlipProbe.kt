package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Test-only proposal attribution: no product generation or scoring change. */
object RepeatedSlipProbe {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val learning=Lexicon.learningEnabled;val fuzzy=Lexicon.fuzzyRules
        val rows=JSONArray();var error=""
        data class Anchor(val syl:List<String>,val w:String,val sc:Int) {val p get()=syl.joinToString("")}
        val fixedAnchors=ArrayList<Anchor>()
        ctx.assets.open("lexicon.txt").bufferedReader().use {reader->while(true){
            val line=reader.readLine()?:break;val f=line.split(' ');if(f.size!=3)continue
            val score=f[2].toIntOrNull()?:continue;val syllables=f[0].split(39.toChar())
            if(score>=49&&syllables.size==2)fixedAnchors.add(Anchor(syllables,f[1],score))
        }}
        data class Plan(val raw:String,val fixed:String,val syllable:String,val anchor:Anchor,val localCost:Int)
        fun missingSwap(a:String,b:String):Boolean {
            if(b.length!=a.length+1||SpellingAssist.correctionFlags and 10!=10)return false
            for(skip in b.indices) {val short=b.removeRange(skip,skip+1);val diff=a.indices.filter{a[it]!=short[it]}
                if(diff.size==2&&diff[1]==diff[0]+1&&a[diff[0]]==short[diff[1]]&&a[diff[1]]==short[diff[0]])return true}
            return false
        }
        fun plans(raw:String):List<Plan> {
            if(SpellingAssist.correctionFlags and 11!=11)return emptyList()
            val out=ArrayList<Plan>()
            for(n in 2..4) {
                val end=n*2+2;if(end+2>raw.length||raw.substring(n,n+2)!="bu"||raw.take(n)!=raw.substring(n+2,end)||Lexicon.isCompleteSyllable(raw.take(n)))continue
                val bad=raw.take(n);val sounds=Lexicon.pinyinSyllables().filter{s->s.length==n&&s[0]==bad[0]&&s.indices.count{s[it]!=bad[it]}==1&&SpellingAssist.singleTokenCorrection(bad,s)}
                if(sounds.size!=1)continue
                val sound=sounds.single();val tail=raw.drop(end);val parts=Lexicon.streamingDisplay(tail.map(Char::toString)).split(39.toChar());var offset=0
                val boundaries=parts.map{offset+=it.length;offset}.filter{it in 2..6&&it<tail.length}
                val anchors=fixedAnchors.filter{it.syl[0]==sound}.sortedWith(java.util.Comparator{a,b->java.lang.Integer.compare(b.sc,a.sc)}).distinctBy{it.p}.take(64).toList()
                for(e in anchors)for(k in boundaries) {
                    val typed=tail.take(k);val rest=tail.drop(k)
                    if(!missingSwap(typed,e.syl[1])||SpellingAssist.repairDistance(typed,e.syl[1])!=2)continue
                    if(Lexicon.streamingDisplay(rest.map(Char::toString)).split(39.toChar()).any{!Lexicon.isCompleteSyllable(it)})continue
                    out.add(Plan(raw,sound+"bu"+e.p+rest,sound,e,SpellingAssist.wordCost(typed,e.syl[1])))
                }
            }
            return out.distinctBy{it.fixed}.sortedWith(java.util.Comparator{a,b->val c=java.lang.Integer.compare(a.localCost,b.localCost);if(c!=0)c else {val f=java.lang.Integer.compare(b.anchor.sc,a.anchor.sc);if(f!=0)f else a.fixed.compareTo(b.fixed)}}).take(2)
        }
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val core=PinyinEngine::class.java.getDeclaredField("core").apply{isAccessible=true}.get(PinyinEngine)as RimeBridge
            for(mask in listOf(0,3,11,15))for(raw in listOf("yiubuyiudnakane","yiubuyiudnaman","yiubuyiudnare","youbuyoudiankane")) {
                SpellingAssist.correctionFlags=mask;PinyinEngine.endInput();val candidates=plans(raw)
                val native=JSONArray()
                for(p in candidates) {
                    val hit=synchronized(PinyinEngine){core.query("kongye_26",p.fixed).candidates.firstOrNull()}
                    val accepted=hit!=null&&hit.end==p.fixed.length&&hit.pinyin.replace(" ","")==p.fixed&&hit.text.length>=4&&hit.text[0]==hit.text[2]&&hit.text[1]=='不'&&hit.text.substring(2,4)==p.anchor.w
                    native.put(JSONObject().put("spelling",p.fixed).put("anchor",p.anchor.w).put("score",p.anchor.sc).put("localCost",p.localCost).put("word",hit?.text).put("reading",hit?.pinyin).put("type",hit?.type).put("accepted",accepted))
                }
                rows.put(JSONObject().put("input",raw).put("mask",mask).put("proposals",native))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.correctionFlags=flags;Lexicon.learningEnabled=learning;Lexicon.fuzzyRules=fuzzy;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"repeated-slip-probe/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("error",error).put("passed",error.isEmpty()&&rows.length()==16)
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==16&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply{putString("stream","REPEATED SLIP DIAGNOSIS COMPLETED; not product coverage acceptance\n")})
    }
}
