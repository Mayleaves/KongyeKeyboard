package com.kongye.keyboard
import android.app.Instrumentation
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic transcriptions of user reports plus adjacent controls; no private editor. */
object FastSpellingProbe {
 fun run(i:Instrumentation,token:String){
  check(android.os.Build.MODEL.startsWith("sdk_"));val ctx=i.targetContext
  i.runOnMainSync{InstallDefaults.seed(ctx);V3Prefs.migrate(ctx)}
  val saved=Prefs.of(ctx).all.toMap();val oldFlags=SpellingAssist.correctionFlags;val oldLearn=Lexicon.learningEnabled;val oldFuzzy=Lexicon.fuzzyRules
  fun hash():String{val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
  val personal=hash();val rows=JSONArray();val failures=JSONArray();var error=""
  val probes=listOf("hahhazhneshikexiao" to "哈哈哈真是可笑","jinttianqizmy" to "今天天气怎么样",
   "hahahazhenshikexiao" to "哈哈哈真是可笑","jintiantianqizenmeyang" to "今天天气怎么样",
   "jintiantianqizmy" to "今天天气怎么样","jintiantqzenmeyang" to "今天天气怎么样",
   "shyru" to "输入","jintain" to "今天","xueix" to "学习","mingtiantianqizmy" to "明天天气怎么样","mingtain" to "明天","dianhya" to "电话",
   "nizhenhsilihai" to "你真是厉害","shurufa" to "输入法")
  try{
   Lexicon.load(ctx,deferCorrections=true);PinyinEngine.initialize(ctx);check(PinyinEngine.ready&&FcitxEngine.ready)
   Prefs.of(ctx).edit().putBoolean(Prefs.LEARN,false).commit();Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
   val core=PinyinEngine::class.java.getDeclaredField("core").apply{isAccessible=true}.get(PinyinEngine)as RimeBridge
   fun words(cs:List<Cand>)=JSONArray().apply{cs.forEach{c->put(JSONObject().put("word",c.w).put("n",c.n).put("py",c.py).put("score",c.score).put("correction",c.correction).put("abbr",c.abbr).put("wordCost",SpellingAssist.wordCost(c.nativeChoice?.source.orEmpty(),c.py.orEmpty())).put("source",c.nativeChoice?.schema).put("raw",c.nativeChoice?.raw))}}
   for(mask in listOf(0,1,2,3,15))for((raw,target)in probes){
    SpellingAssist.correctionFlags=mask;PinyinEngine.endInput();val started=SystemClock.elapsedRealtime();var primary=emptyList<Cand>()
    val live=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-started<30000}){primary=it}
    val row=JSONObject().put("input",raw).put("target",target).put("mask",mask).put("ms",SystemClock.elapsedRealtime()-started)
     .put("display",Lexicon.streamingDisplay(raw.map(Char::toString))).put("primary",words(primary.take(12))).put("live",words(live.take(60)))
     .put("targetRank",live.indexOfFirst{it.w==target&&it.n==raw.length}.let{if(it<0)JSONObject.NULL else it+1})
     .put("swapVariants",JSONArray(SpellingAssist.transpositions(raw))).put("repairVariants",JSONArray(SpellingAssist.repairs(raw)))
    val native=JSONArray()
    for(schema in listOf("kongye_26","kongye_26_full","kongye_correction")){
     val r=core.query(schema,raw);native.put(JSONObject().put("schema",schema).put("preedit",r.preedit).put("candidates",JSONArray().apply{r.candidates.take(12).forEach{c->put(JSONObject().put("word",c.text).put("py",c.pinyin).put("quality",c.quality).put("type",c.type).put("end",c.end).put("preedit",c.preedit))}}))
    }
    rows.put(row.put("rime",native))
    val required=mask in listOf(3,15)||raw in listOf("hahahazhenshikexiao","jintiantianqizenmeyang","jintiantianqizmy","jinttianqizmy","mingtiantianqizmy","shurufa")||
        mask==1&&raw in listOf("shyru","dianhya")||mask==2&&raw in listOf("jintain","xueix","mingtain","hahhazhneshikexiao","nizhenhsilihai")
    if(required&&live.firstOrNull()?.let{it.w==target&&it.n==raw.length}!=true)failures.put("mask=$mask $raw expected first $target got ${live.firstOrNull()?.w}")
    if(mask==0&&raw in listOf("shyru","jintain","xueix","mingtain","dianhya","nizhenhsilihai","hahhazhneshikexiao")&&live.any{it.w==target&&it.n==raw.length})failures.put("disabled correction produced target: $raw")

   }
   check(failures.length()==0){failures.toString()}
  }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
  finally{
   if(PinyinEngine.ready)PinyinEngine.endInput()
   i.runOnMainSync{val e=Prefs.of(ctx).edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};check(e.commit())}
   SpellingAssist.correctionFlags=oldFlags;Lexicon.learningEnabled=oldLearn;Lexicon.fuzzyRules=oldFuzzy
   File(ctx.getExternalFilesDir(null),"fast-spelling-probe/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true).put("error",error).put("acceptanceFailures",failures).put("cases",rows)
    .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash()==personal).toString(2))
  }
  check(error.isEmpty()&&rows.length()==70&&Prefs.of(ctx).all==saved&&hash()==personal){error}
 }
}
