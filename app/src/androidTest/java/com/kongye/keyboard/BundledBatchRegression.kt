package com.kongye.keyboard

import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** A/B within the actual bundled app; only the existing synthetic typing editor. */
object BundledBatchRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(authorized&&i.targetContext.packageName=="com.kongye.keyboard")
        val ctx=i.targetContext;val saved=Prefs.of(ctx).all.toMap();val reports=JSONArray();var failure=""
        fun personal():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(!f.exists())"missing"else MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}}
        val before=personal();var original=false
        try {
            Lexicon.load(ctx);PinyinEngine.initialize(ctx)
            original=FcitxEngine.nativeBatchEnabled
            check(FcitxEngine.ready&&FcitxEngine.nativeBatchAvailable&&original){"Bundled batch bridge is not active"}
            val unavailable=object:ContextWrapper(ctx) {
                override fun getApplicationInfo()=ApplicationInfo(ctx.applicationInfo).apply{nativeLibraryDir=File(ctx.cacheDir,"absent-batch-$token").absolutePath}
            }
            check(NativeBatchSupport.find(unavailable)==null){"Missing runtime was not rejected"}
            for(round in 0..1)for(enabled in if(round==0)listOf(false,true)else listOf(true,false)) {
                FcitxEngine.nativeBatchEnabled=enabled
                FastTypingRegression.run(i,token,true,true)
                val data=JSONObject(File(ctx.getExternalFilesDir(null),"fast-typing/results.json").readText())
                check(data.getString("runToken")==token&&data.getBoolean("complete")&&data.getBoolean("passed"))
                check(data.getBoolean("settingsPreserved")&&data.getBoolean("personalDataPreserved"))
                check(if(enabled)data.getLong("nativeBatchCalls")>0 else data.getLong("nativeBatchCalls")==0L)
                reports.put(JSONObject().put("round",round).put("batchEnabled",enabled).put("report",data))
            }
            for(index in 0..5) {
                val words=(0 until reports.length()).map{reports.getJSONObject(it).getJSONObject("report").getJSONArray("cases").getJSONObject(index).getString("firstCandidate")}
                check(words.distinct().size==1){"First candidate changed between bundled modes"}
            }
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message}
        finally {
            FcitxEngine.nativeBatchEnabled=original
            val preserved=Prefs.of(ctx).all==saved&&personal()==before
            File(ctx.getExternalFilesDir(null),"bundled-batch/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("passed",failure.isEmpty()&&reports.length()==4&&preserved)
                .put("error",failure).put("cases",reports).put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",personal()==before)
                .put("batchEnabledAfter",FcitxEngine.nativeBatchEnabled).toString(2))
        }
        check(failure.isEmpty()&&reports.length()==4&&Prefs.of(ctx).all==saved&&personal()==before){failure}
    }
}
