package com.kongye.keyboard
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
object UmlautCoverageProbe {
 fun run(i:Instrumentation,token:String,authorized:Boolean,acceptance:Boolean=false){
  check(android.os.Build.MODEL.startsWith("sdk_")||authorized);val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap()
  fun hash(n:String):String{val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
  val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json");val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules;val learning=Lexicon.learningEnabled;val rows=JSONArray();var error="";var allPassed=true
  try{
   EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx);check(PinyinEngine.ready&&FcitxEngine.ready);Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
   for(fuzzyOn in if(acceptance)listOf(false,true)else listOf(false))for(raw in listOf("nve","nue","lve","lue","nv","lv","nv'e","nu'e"))for(abbr in listOf(false,true))for(mask in listOf(0,15)){
    Lexicon.fuzzyRules=if(fuzzyOn)setOf(Prefs.FUZZY_V_U)else emptySet();SpellingAssist.correctionFlags=mask;PinyinEngine.endInput();val start=SystemClock.elapsedRealtime();val live=PinyinEngine.candidatesLive(raw.map(Char::toString),abbr,{SystemClock.elapsedRealtime()-start<30000}){};val expanded=PinyinEngine.expandedCandidates(raw.map(Char::toString)){true}
    fun words(cs:List<Cand>)=JSONArray().apply{cs.take(50).forEach{put(JSONObject().put("word",it.w).put("n",it.n).put("py",it.py).put("correction",it.correction).put("abbr",it.abbr).put("source",it.nativeChoice?.source))}}
    val target=when(raw){"nve","nue"->"虐";"lve","lue"->"略";else->null}
    val passed=target?.let{live.firstOrNull()?.let{c->c.w==it&&c.n==3&&c.py==if(raw.startsWith("n"))"nve" else "lve"}==true&&expanded.firstOrNull()?.w==it} ?: (raw !in listOf("nv'e","nu'e")||live.none{it.w=="虐"&&it.n==3})
    val reading=if(raw.startsWith("n"))"nve" else "lve"
    val aliasFeedback=if(target!=null)SpellingAssist.edits(raw,reading).isEmpty()&&SpellingAssist.feedback(raw,reading).errors.none{it}&&SpellingAssist.matchesCompleteReading(raw,reading)else true
    allPassed=allPassed&&passed&&aliasFeedback
    rows.put(JSONObject().put("aliasFeedback",aliasFeedback).put("passed",passed&&aliasFeedback).put("fuzzyVU",fuzzyOn).put("input",raw).put("abbr",abbr).put("mask",mask).put("provisional",Lexicon.streamingDisplay(raw.map(Char::toString))).put("targetReadings",JSONArray(HanReadings.options("虐"))).put("liveTargetRank",live.indexOfFirst{it.w=="虐"}+1).put("expandedTargetRank",expanded.indexOfFirst{it.w=="虐"}+1).put("live",words(live)).put("expanded",words(expanded)))
   }
  }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
  finally{SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy;Lexicon.learningEnabled=learning;runCatching{PinyinEngine.endInput()};File(ctx.getExternalFilesDir(null),"${if(acceptance)"umlaut-alias"else "umlaut-coverage-probe"}/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("complete",true).put("passed",error.isEmpty()&&rows.length()==(if(acceptance)64 else 32)&&(!acceptance||allPassed)).put("error",error).put("cases",rows).put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))}
  check(error.isEmpty()&&rows.length()==(if(acceptance)64 else 32)&&(!acceptance||allPassed)&&Prefs.of(ctx).all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error};i.sendStatus(0,Bundle().apply{putString("stream","UMLAUT COVERAGE DIAGNOSTIC COMPLETE\n")})
 }
}
