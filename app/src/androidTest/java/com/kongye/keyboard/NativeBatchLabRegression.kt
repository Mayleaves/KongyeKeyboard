package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** Isolated synthetic engine lab, with an explicitly requested UI comparison. */
object NativeBatchLabRegression {
    @JvmOverloads
    fun run(i:Instrumentation,token:String,authorized:Boolean,ui:Boolean=false,matrix:Boolean=false) {
        val ctx=i.targetContext
        check(ctx.packageName=="com.kongye.keyboard.batchlab") {"Batch experiment must use an isolated application"}
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        // A fresh laboratory package may still be running Application.onCreate
        // when instrumentation starts. Establish its normal factory defaults
        // before taking the preservation snapshot, never after measuring.
        i.runOnMainSync {InstallDefaults.seed(ctx);V3Prefs.migrate(ctx)}
        val saved=Prefs.of(ctx).all.toMap();val rows=JSONArray();var diagnostic=JSONObject();var failure=""
        fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt()and 255)}
        val personalFile=File(ctx.filesDir,"user_lexicon.txt")
        fun personal()=if(personalFile.exists())digest(personalFile.readBytes())else "missing"
        val personalBefore=personal();val learning=Lexicon.learningEnabled;val flags=SpellingAssist.correctionFlags;val fuzzy=Lexicon.fuzzyRules
        var originalIme:String?=null;var labWasEnabled=false
        val progressDir=File(ctx.getExternalFilesDir(null),"native-batch-lab").apply{mkdirs()}
        fun progress(phase:String,raw:String="",enabled:Boolean=false) {
            File(progressDir,"progress.json").writeText(JSONObject().put("runToken",token).put("phase",phase).put("syntheticInput",raw).put("batchEnabled",enabled).put("finishedCases",rows.length()).toString())
        }
        val watchdog=java.util.concurrent.Executors.newSingleThreadScheduledExecutor{r->Thread(r,"batch-lab-watchdog").apply{isDaemon=true}}
        val timeout=watchdog.schedule({
            File(progressDir,"timeout-threads.txt").writeText(Thread.getAllStackTraces().entries.joinToString("\n\n"){(thread,frames)->thread.name+" "+thread.state+"\n"+frames.joinToString("\n")})
            android.os.Process.killProcess(android.os.Process.myPid())
        },if(matrix)300 else 120,java.util.concurrent.TimeUnit.SECONDS)
        fun shell(command:String):String=android.os.ParcelFileDescriptor.AutoCloseInputStream(i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).executeShellCommand(command)).use {String(it.readBytes())}
        fun fingerprint(words:List<Cand>)=words.map {listOf(it.w,it.n,it.py,it.score,it.abbr,it.correction,it.fuzzy,it.nativeChoice?.schema,it.nativeChoice?.raw,it.nativeChoice?.source)}
        data class Result(val words:List<Cand>,val first:Long,val total:Long,val counters:LongArray)
        fun query(raw:String,prefix:String,enabled:Boolean):Result {
            progress("query",raw,enabled)
            FcitxEngine.nativeBatchEnabled=false;FcitxEngine.clear()
            if(prefix.isNotEmpty())FcitxEngine.candidatesLive(prefix.map(Char::toString),{true}){}
            FcitxEngine.nativeBatchEnabled=enabled
            val before=FcitxEngine.batchCounters();val start=SystemClock.elapsedRealtime();var first=0L
            val words=FcitxEngine.candidatesLive(raw.map(Char::toString),{SystemClock.elapsedRealtime()-start<30000}){first=SystemClock.elapsedRealtime()-start}
            val elapsed=SystemClock.elapsedRealtime()-start
            val after=FcitxEngine.batchCounters()
            return Result(words,first,elapsed,LongArray(7){after[it]-before[it]})
        }
        try {
            progress("setup")
            check(!FcitxEngine.ready) {"Native engine already started before lab setup"}
            val abi=android.os.Build.SUPPORTED_ABIS.first {it in listOf("arm64-v8a","x86_64")}
            val manifest=JSONObject(i.context.assets.open("native-batch/manifest.json").bufferedReader().readText())
            val artifact=manifest.getJSONArray("artifacts").let {a->(0 until a.length()).map {a.getJSONObject(it)}.first {it.getString("abi")==abi}}
            val bytes=i.context.assets.open("native-batch/$abi/libkongyebatch.so").readBytes()
            check(digest(bytes)==artifact.getString("sha256"))
            val pins=JSONObject(i.context.assets.open("native-batch/runtime-pins.json").bufferedReader().readText())
            for(name in pins.keys())if(name.startsWith("jni/$abi/")) {
                val runtime=File(ctx.applicationInfo.nativeLibraryDir,name.substringAfterLast('/'))
                check(digest(runtime.readBytes())==pins.getString(name)) {"Runtime library digest differs: $name"}
            }
            val library=File(ctx.codeCacheDir,"native-batch/libkongyebatch.so").apply {parentFile?.mkdirs();writeBytes(bytes)}
            FcitxEngine.nativeBatchAddon=library
            if(ui) {
                val component=ctx.packageName+"/com.kongye.keyboard.KongyeIME"
                val previous=android.provider.Settings.Secure.getString(ctx.contentResolver,android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
                check(previous?.matches(Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.]+"))==true) {"Cannot safely restore original IME"}
                originalIme=previous
                labWasEnabled=shell("ime list -s").lineSequence().any {it.trim()==component}
                shell("ime enable $component");shell("ime set $component")
                check(android.provider.Settings.Secure.getString(ctx.contentResolver,android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)==component)
                // Keep only our synthetic editor/IME visible so background
                // scheduling does not confound the engine gates.
                shell("am start -W -f 0x10008000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true")
                SystemClock.sleep(1200);i.waitForIdleSync()
            }
            progress("engine-startup")
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
            check(FcitxEngine.ready) {FcitxEngine.failure.orEmpty()}
            Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            val inputs=listOf("nihao","shuru","jintiandehuiyiyijingjieshule","chufanglidexiangliaoyongwanle")
            for(round in 0..1)for(mask in listOf(0,15))for(raw in inputs)for(incremental in listOf(false,true)) {
                SpellingAssist.correctionFlags=mask
                val prefix=if(incremental)raw.dropLast(minOf(6,raw.length-1))else ""
                val values=(if(round==0)listOf(false,true)else listOf(true,false)).associateWith {query(raw,prefix,it)}
                val baseline=values.getValue(false);val batch=values.getValue(true)
                diagnostic=JSONObject().put("input",raw).put("prefix",prefix).put("mask",mask).put("round",round)
                    .put("baseline",JSONArray(fingerprint(baseline.words))).put("batch",JSONArray(fingerprint(batch.words))).put("counters",JSONArray(batch.counters.toList()))
                check(batch.counters[1]>0) {"No successful native batch; baseline fallback is not an optimization"}
                check(batch.counters[5]==0L) {"Native batch error or state mismatch"}
                check(fingerprint(baseline.words)==fingerprint(batch.words)) {"Native batch changed complete candidate page"}
                rows.put(JSONObject().put("input",raw).put("prefix",prefix).put("flags",mask).put("round",round)
                    .put("baselineFirstMs",baseline.first).put("batchFirstMs",batch.first).put("baselineMs",baseline.total).put("batchMs",batch.total)
                    .put("batchCalls",batch.counters[1]).put("batchLetters",batch.counters[2]).put("nativeTypeNs",batch.counters[3]).put("nativeUiNs",batch.counters[4])
                    .put("candidateCount",batch.words.size).put("passed",true))
                diagnostic=JSONObject()
            }
            // Check unsupported/special input as well as successful batches.
            // The fallback must preserve results; a zero-hit input is legitimate.
            val edgeInputs=listOf("zhemda","jinzhun","dvshinali","zd","bj","xian","xi'an","nv","lv","v","i","u","n")
            for(mask in listOf(0,15))for(raw in edgeInputs) {
                SpellingAssist.correctionFlags=mask
                val baseline=query(raw,"",false);val batch=query(raw,"",true)
                diagnostic=JSONObject().put("input",raw).put("mask",mask).put("kind","edge-input")
                    .put("baseline",JSONArray(fingerprint(baseline.words))).put("batch",JSONArray(fingerprint(batch.words)))
                check(batch.counters[5]==0L&&fingerprint(baseline.words)==fingerprint(batch.words)) {"Edge input changed candidates or native state"}
                rows.put(JSONObject().put("kind","edge-input").put("input",raw).put("flags",mask)
                    .put("batchCalls",batch.counters[1]).put("candidateCount",batch.words.size).put("passed",true))
                diagnostic=JSONObject()
            }
            SpellingAssist.correctionFlags=0
            for(raw in listOf("nihao","jintiandehuiyi"))for(partial in listOf(false,true)) {
                data class Selection(val word:String,val consumed:Int)
                fun select(enabled:Boolean):Selection {
                    val words=query(raw,"",enabled).words
                    val candidate=words.first {it.nativeChoice!=null&&!it.correction&&if(partial)it.n<raw.length else it.n==raw.length}
                    return Selection(candidate.w,FcitxEngine.consume(candidate,false))
                }
                val baseline=select(false);val batch=select(true)
                check(baseline==batch&&batch.consumed in 1..raw.length) {"Selection changed consumption or word"}
                check(if(partial)batch.consumed<raw.length else batch.consumed==raw.length)
                rows.put(JSONObject().put("kind","selection").put("input",raw).put("partial",partial)
                    .put("word",batch.word).put("consumed",batch.consumed).put("passed",true))
            }
            FcitxEngine.nativeBatchEnabled=true;SpellingAssist.correctionFlags=0;FcitxEngine.clear()
            var cancelled=false
            try {FcitxEngine.candidatesLive("jintiandehuiyiyijingjieshule".map(Char::toString),{true}){throw CancellationException()}}
            catch(_:CancellationException){cancelled=true}
            check(cancelled&&fingerprint(query("nihao","",false).words)==fingerprint(query("nihao","",true).words))
            rows.put(JSONObject().put("kind","cancel-and-recover").put("passed",true))
            if(ui) {
                for(round in 0..1)for(enabled in if(round==0)listOf(false,true)else listOf(true,false)) {
                    progress("ui-comparison",enabled=enabled)
                    FcitxEngine.nativeBatchEnabled=enabled
                    val beforeUi=FcitxEngine.batchCounters()
                    FastTypingRegression.run(i,token,true,authorized)
                    val afterUi=FcitxEngine.batchCounters()
                    val report=JSONObject(File(ctx.getExternalFilesDir(null),"fast-typing/results.json").readText())
                    check(report.getString("runToken")==token&&report.getBoolean("complete")&&report.getBoolean("passed"))
                    check(report.getBoolean("settingsPreserved")&&report.getBoolean("personalDataPreserved"))
                    val calls=afterUi[1]-beforeUi[1]
                    check(if(enabled)calls>0 else calls==0L) {"Native batch toggle did not affect actual UI work"}
                    report.put("nativeBatchCalls",calls).put("nativeBatchLetters",afterUi[2]-beforeUi[2])
                    rows.put(JSONObject().put("kind","ui-typing-comparison").put("round",round).put("batchEnabled",enabled).put("report",report).put("passed",true))
                }
                for(index in 0..5) {
                    val words=(63 until rows.length()).map {rows.getJSONObject(it).getJSONObject("report").getJSONArray("cases").getJSONObject(index).getString("firstCandidate")}
                    check(words.distinct().size==1) {"UI candidate changed across native batch modes"}
                }
            }
            if(matrix)for(enabled in listOf(false,true))for(name in listOf("correction-matrix","fuzzy-switches")) {
                progress(name,enabled=enabled);FcitxEngine.nativeBatchEnabled=enabled
                val before=FcitxEngine.batchCounters()
                if(name=="correction-matrix")CorrectionMatrixRegression.run(i,token,authorized)
                else FuzzySwitchRegression.run(i,token,authorized)
                val report=JSONObject(File(ctx.getExternalFilesDir(null),"$name/results.json").readText())
                check(report.getString("runToken")==token&&report.getBoolean("complete"))
                check(report.getJSONArray("failures").length()==0&&report.getBoolean("settingsPreserved")&&report.getBoolean("personalDataPreserved"))
                val after=FcitxEngine.batchCounters();check(after[5]==before[5]) {"Native batch errors in matrix"}
                check(if(enabled)after[1]>before[1]else after[1]==before[1])
                rows.put(JSONObject().put("kind",name).put("batchEnabled",enabled).put("report",report)
                    .put("batchCalls",after[1]-before[1]).put("passed",true))
            }
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message}
        finally {
            timeout.cancel(false);watchdog.shutdownNow()
            FcitxEngine.nativeBatchEnabled=false;Lexicon.learningEnabled=learning;SpellingAssist.correctionFlags=flags;Lexicon.fuzzyRules=fuzzy
            runCatching {FcitxEngine.clear()}
            originalIme?.let {old->
                runCatching {
                    // UiAutomation executes command arguments directly; shell
                    // quoting would become part of the component name.
                    shell("ime set $old")
                    val expected=android.content.ComponentName.unflattenFromString(old)
                    val end=SystemClock.uptimeMillis()+5000
                    while(android.content.ComponentName.unflattenFromString(android.provider.Settings.Secure.getString(ctx.contentResolver,android.provider.Settings.Secure.DEFAULT_INPUT_METHOD))!=expected&&SystemClock.uptimeMillis()<end)SystemClock.sleep(25)
                    check(android.content.ComponentName.unflattenFromString(android.provider.Settings.Secure.getString(ctx.contentResolver,android.provider.Settings.Secure.DEFAULT_INPUT_METHOD))==expected)
                    if(!labWasEnabled)shell("ime disable "+ctx.packageName+"/com.kongye.keyboard.KongyeIME")
                }.onFailure {failure+="; IME restore: "+it.message}
            }
            File(ctx.getExternalFilesDir(null),"native-batch-lab/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT).put("package",ctx.packageName)
                .put("passed",failure.isEmpty()&&rows.length()==63+(if(ui)4 else 0)+(if(matrix)4 else 0)&&Prefs.of(ctx).all==saved&&personal()==personalBefore).put("error",failure).put("cases",rows).put("diagnostic",diagnostic)
                .put("uiCompared",ui).put("restoredInputMethod",originalIme)
                .put("changedSettingKeys",JSONArray((saved.keys+Prefs.of(ctx).all.keys).filter {saved[it]!=Prefs.of(ctx).all[it]}))
                .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",personal()==personalBefore).toString(2))
        }
        check(failure.isEmpty()&&rows.length()==63+(if(ui)4 else 0)+(if(matrix)4 else 0)&&Prefs.of(ctx).all==saved&&personal()==personalBefore){failure}
        i.sendStatus(0,Bundle().apply {putString("stream","NATIVE BATCH LAB PASSED: 58 exact-page A/B comparisons, 4 selections, native counters and cancellation recovery\n")})
    }
}
