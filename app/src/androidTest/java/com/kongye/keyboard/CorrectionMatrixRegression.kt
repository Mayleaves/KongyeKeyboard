package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Independent development probes; the frozen validation/test labels stay untouched. */
object CorrectionMatrixRegression {
    private data class Probe(val bit:Int,val raw:String,val word:String,val reading:String)
    @JvmOverloads fun run(i:Instrumentation,runToken:String,authorizedLab:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_") || authorizedLab && i.targetContext.packageName=="com.kongye.keyboard.batchlab")
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        val oldFlags=SpellingAssist.correctionFlags;val oldFuzzy=Lexicon.fuzzyRules;val oldLearning=Lexicon.learningEnabled
        val personal=File(ctx.filesDir,"user_lexicon.txt")
        fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
        fun personalHash()=if(personal.exists())digest(personal.readBytes()) else "missing"
        val personalBefore=personalHash()
        val probes=listOf(
            Probe(1,"shyru","输入","shu ru"),Probe(1,"dianhya","电话","dian hua"),
            Probe(2,"jintain","今天","jin tian"),Probe(2,"xueix","学习","xue xi"),
            Probe(4,"dianhuaa","电话","dian hua"),Probe(4,"gongzuoo","工作","gong zuo"),
            Probe(8,"danhua","电话","dian hua"),Probe(8,"gongzo","工作","gong zuo"))
        val exact=listOf("shuru" to "输入","dianhua" to "电话","jintian" to "今天","xuexi" to "学习","gongzuo" to "工作")
        val names=listOf(V3Prefs.CORRECT_NEAR,V3Prefs.CORRECT_SWAP,V3Prefs.CORRECT_EXTRA,V3Prefs.CORRECT_MISSING)
        val rows=JSONArray();val failures=mutableListOf<String>();val reviews=mutableListOf<String>()
        val file=File(ctx.getExternalFilesDir(null),"correction-matrix/results.json").apply {parentFile?.mkdirs()}
        val document=JSONObject().put("runToken",runToken).put("complete",false)
            .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
            .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT)
            .put("probeSha256",digest((probes.toString()+exact.toString()).toByteArray()))
            .put("purpose","Independent train/development families for legal-initial correction and trailing-extra consumption; not frozen test tuning")
            .put("personalDataScope","user_lexicon.txt; native choices consumed only with learn=false")
            .put("cases",rows)
        fun save(){file.writeText(document.put("failures",JSONArray(failures)).put("reviews",JSONArray(reviews)).toString(2))}
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        fun configure(mask:Int,master:Boolean=true) {
            val e=prefs.edit().putBoolean(V3Prefs.CORRECTION_ENABLED,master)
            names.forEachIndexed {n,k->e.putBoolean(k,mask and (1 shl n)!=0)}
            e.commit();SpellingAssist.configure(ctx)
            check(SpellingAssist.correctionFlags==if(master)mask else 0)
        }
        fun query(raw:String,mask:Int,stage:String):Pair<JSONObject,List<Cand>> {
            val row=JSONObject().put("input",raw).put("mask",mask).put("stage",stage)
                .put("failures",JSONArray()).put("review",JSONArray())
            rows.put(row)
            FcitxEngine.clear();val start=SystemClock.elapsedRealtime();var first:Long?=null
            val words=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<15000}) {
                if(first==null)first=SystemClock.elapsedRealtime()-start
            }
            row.put("firstBatchMs",first ?: JSONObject.NULL).put("totalMs",SystemClock.elapsedRealtime()-start)
                .put("display",Lexicon.streamingDisplay(raw.map(Char::toString)))
                .put("candidates",JSONArray().apply {words.forEach {c->put(JSONObject().put("word",c.w).put("reading",c.py ?: "")
                    .put("consumed",c.n).put("correction",c.correction).put("abbreviation",c.abbr).put("schema",c.nativeChoice?.schema ?: "dictionary"))}})
            return row to words
        }
        fun fail(row:JSONObject,kind:String,text:String) {
            val message="${row.getString("stage")} mask=${row.getInt("mask")} ${row.getString("input")}: $kind: $text"
            failures.add(message);row.getJSONArray("failures").put("$kind: $text")
        }
        fun review(row:JSONObject,text:String) {reviews.add("mask=${row.getInt("mask")} ${row.getString("input")}: $text");row.getJSONArray("review").put(text)}
        val baseline=mutableMapOf<String,Cand?>()
        try {
            Lexicon.load(ctx);PinyinEngine.initialize(ctx);check(PinyinEngine.ready&&FcitxEngine.ready)
            prefs.edit().putString(Prefs.LAYOUT,"26").putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.FUZZY_ENABLED,false).commit()
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            for(mask in 0..15) {
                configure(mask)
                for(probe in probes) {
                    val (row,words)=query(probe.raw,mask,"matrix")
                    val enabled=mask and probe.bit!=0
                    val allowed=SpellingAssist.allows(probe.raw,probe.reading)
                    row.put("requiredFlag",probe.bit).put("enabled",enabled).put("target",probe.word).put("targetReading",probe.reading).put("mappingAllowed",allowed)
                    val target=words.firstOrNull {it.w==probe.word&&it.n==probe.raw.length}
                    row.put("targetPresent",target!=null).put("targetRanks",JSONArray(words.mapIndexedNotNull {n,c->if(c.w==probe.word)n+1 else null}))
                    if(enabled&&target==null&&(mask==probe.bit||mask==15)) {
                        val started=SystemClock.elapsedRealtime()
                        val expanded=PinyinEngine.expandedCandidates(probe.raw.map(Char::toString),{SystemClock.elapsedRealtime()-started<15000})
                        row.put("expandedMs",SystemClock.elapsedRealtime()-started)
                            .put("expandedTargetPresent",expanded.any {it.w==probe.word&&it.n==probe.raw.length})
                            .put("expanded",JSONArray().apply {expanded.forEach {c->put(JSONObject().put("word",c.w).put("reading",c.py ?: "").put("consumed",c.n))}})
                    }
                    if(enabled&&!allowed)fail(row,"mapping","Enabled single-edit mapping rejected")
                    if(enabled&&target==null)fail(row,"coverage","Enabled correction missing complete target")
                    if(!enabled&&target!=null&&!allowed)fail(row,"switch","Disabled correction leaked complete target")
                    if(!enabled&&allowed)review(row,"Target reading accepted as abbreviation/completion with this edit disabled")
                    if(words.any {it.n !in 1..probe.raw.length})fail(row,"consumption","Out-of-range candidate consumption")
                    if(words.map {it.w to it.n}.distinct().size!=words.size)fail(row,"deduplication","Duplicate word/consumption")
                    if(mask==0)baseline[probe.raw]=words.firstOrNull()?.takeIf {it.n==probe.raw.length&&it.py.orEmpty().replace(" ","").replace("'","")==probe.raw}
                    baseline[probe.raw]?.let {original->if(words.firstOrNull()?.w!=original.w)fail(row,"exact-priority","Exact phrase ${original.w} displaced by ${words.firstOrNull()?.w}")}
                    if(target!=null&&enabled) {
                        if(target.nativeChoice?.schema?.startsWith("fcitx/")==true) {
                            try {
                                val consumed=FcitxEngine.consume(target,false);row.put("nativeConsumed",consumed)
                                if(consumed!=probe.raw.length)fail(row,"consumption","Native selection left letters: $consumed/${probe.raw.length}")
                            } catch(e:Exception) {fail(row,"consumption",e.message ?: e.javaClass.simpleName)}
                        } else row.put("nativeConsumptionChecked",false)
                    }
                    save()
                }
                for((raw,word) in exact) {
                    val (row,words)=query(raw,mask,"exact")
                    if(words.none {it.w==word&&it.n==raw.length})fail(row,"coverage","Exact control lost: $word")
                }
                report("Independent correction mask=$mask complete; cumulative failures=${failures.size}")
                save()
            }
            configure(15,false)
            for(probe in probes) {
                val (row,words)=query(probe.raw,0,"master-off")
                val allowed=SpellingAssist.allows(probe.raw,probe.reading)
                if(!allowed&&words.any {it.w==probe.word&&it.n==probe.raw.length})fail(row,"switch","Master-off leaked correction")
            }
        } catch(e:Exception) {failures.add("Unhandled: ${e.javaClass.simpleName}: ${e.message}")}
        finally {
            val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}}
            e.commit();SpellingAssist.correctionFlags=oldFlags;Lexicon.fuzzyRules=oldFuzzy;Lexicon.learningEnabled=oldLearning;FcitxEngine.clear()
            val settingsPreserved=prefs.all==saved;val personalPreserved=personalHash()==personalBefore
            document.put("settingsPreserved",settingsPreserved).put("personalDataPreserved",personalPreserved)
            if(!settingsPreserved)failures.add("Settings restoration failed")
            if(!personalPreserved)failures.add("Personal learning file changed")
            document.put("complete",rows.length()==216);save()
        }
        report("CORRECTION MATRIX: ${rows.length()} queries; ${failures.size} failures; ${reviews.size} reviews")
        check(failures.isEmpty()&&rows.length()==216) {failures.joinToString("; ")}
    }
}
