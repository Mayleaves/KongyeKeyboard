package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Diagnostic reconstruction using existing retained candidates, never a new dictionary. */
object RetainedCompoundProbe {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled
        val rows=JSONArray();var error=""
        try {
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            check(FcitxEngine.ready&&PinyinEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val fixed=HashMap<String,MutableSet<String>>()
            ctx.assets.open("lexicon.txt").bufferedReader().use {reader->reader.readLine();while(true){val line=reader.readLine()?:break;val f=line.split(' ');if(f.size==3)fixed.getOrPut(f[1]){HashSet()}.add(f[0].replace(39.toChar(),' '))}}
            val users=Lexicon::class.java.getDeclaredField("userWords").apply{isAccessible=true}.get(Lexicon)as Collection<*>
            val exact=Lexicon::class.java.getDeclaredField("exact").apply{isAccessible=true}.get(Lexicon)as Map<*,*>
            data class Piece(val word:String,val reading:String,val score:Int)
            fun candidates(code:String,n:Int):List<Piece> {
                val out=ArrayList<Piece>()
                for(e in (exact[code]as? Collection<*>).orEmpty()) {
                    if(e==null||e in users)continue
                    // Entry accessors are optimized in the installed app. Read
                    // existing object fields by type, without adding keep rules.
                    val fs=e.javaClass.declaredFields.onEach{it.isAccessible=true}
                    val sounds=fs.first{it.type==Array<String>::class.java}.get(e)as Array<*>
                    val word=fs.filter{it.type==String::class.java}.map{it.get(e)as String}.firstOrNull{it.isNotEmpty()&&it.all{c->c in '一'..'鿿'}}?:continue
                    if(sounds.size!=n||sounds.joinToString("")!=code||word.length!=n)continue
                    val score=fs.first{it.type==Integer.TYPE}.getInt(e)
                    out.add(Piece(word,sounds.joinToString(" "),score));if(out.size==4)break
                }
                return out
            }
            for(mask in listOf(0,2,3,15))for(raw in listOf("tingbuchuali","tingbuchulai","shuobuchuali","xiebuchuali","kanbuchuali","zhaobuchuali")) {
                SpellingAssist.correctionFlags=mask;PinyinEngine.endInput()
                val started=SystemClock.elapsedRealtime();val before=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-started<30000}){}
                val generated=SpellingAssist.repairs(raw);val spellings=(listOf(raw)+generated.filter{it in SpellingAssist.transpositions(raw)&&SpellingAssist.repairDistance(raw,it)==1}).distinct().take(13)
                val found=JSONArray();var combinations=0;val nano=System.nanoTime()
                for(spelling in spellings) {
                    val parts=Lexicon.streamingDisplay(spelling.map(Char::toString)).split(39.toChar())
                    if(parts.size !in 4..6||parts.any{!Lexicon.isCompleteSyllable(it)})continue
                    for(cut in listOf(1,parts.size-1)) {
                        val left=parts.take(cut).joinToString("");val right=parts.drop(cut).joinToString("")
                        for(a in candidates(left,cut))for(b in candidates(right,parts.size-cut)) {
                            combinations++;val word=a.word+b.word;val reading=parts.joinToString(" ")
                            if(reading in fixed[word].orEmpty()&&Lexicon.knownWord(word)&&Lexicon.pinyinOf(word)==reading)
                                found.put(JSONObject().put("word",word).put("spelling",spelling).put("reading",reading).put("pieces",JSONArray(listOf(a.word,b.word))).put("minPieceScore",minOf(a.score,b.score)).put("alreadyPresent",before.any{it.w==word&&it.n==raw.length}))
                        }
                    }
                }
                rows.put(JSONObject().put("input",raw).put("mask",mask).put("generated",JSONArray(generated)).put("guarded",JSONArray(FcitxEngine.lastGuardedSwapSpellings)).put("combinations",combinations)
                    .put("prototypeNanos",System.nanoTime()-nano).put("retainedReconstructions",found).put("nativeFirst",before.firstOrNull()?.w).put("nativeTargetRank",before.indexOfFirst{it.w=="听不出来"&&it.n==raw.length}+1))
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()}
            File(ctx.getExternalFilesDir(null),"retained-compound-probe/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("complete",true).put("passed",error.isEmpty()&&rows.length()==24).put("purpose","Diagnostic only; cached prototype time is not product cost").put("error",error).put("cases",rows)
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==24&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error}
        i.sendStatus(0,Bundle().apply{putString("stream","RETAINED COMPOUND DIAGNOSTIC COMPLETED; inspect fixed-word and reading evidence\n")})
    }
}
