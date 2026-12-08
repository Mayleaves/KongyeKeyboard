package com.kongye.keyboard

import android.app.Instrumentation
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Independent everyday word families. Observes coverage/rank; never learns the targets. */
object SlipCoverageProbe {
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext
        i.runOnMainSync { InstallDefaults.seed(ctx);V3Prefs.migrate(ctx) }
        val saved=Prefs.of(ctx).all.toMap()
        val oldFlags=SpellingAssist.correctionFlags;val oldLearn=Lexicon.learningEnabled;val oldFuzzy=Lexicon.fuzzyRules
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)} else "missing"}
        val personal=hash();val rows=JSONArray();var error=""
        // full, target, missing, swapped, neighboring key; frozen before changes.
        val families=listOf(
            listOf("bianji","编辑","banji","bainji","bianju"),
            listOf("ceshi","测试","cshi","cehsi","ceshu"),
            listOf("pengyou","朋友","pengyu","pengoyu","pengyiu"),
            listOf("shijian","时间","shijan","shijain","shijuan"),
            listOf("kuaile","快乐","kuile","kauile","kua ule".replace(" ","")),
            listOf("xiexie","谢谢","xiexe","xieixe","xiexue"),
            listOf("zhongwen","中文","zhongwn","zhongwne","zhongwrn"),
            listOf("shuijiao","睡觉","shujiao","shuijaio","shuijuao"),
            listOf("xianzai","现在","xinzai","xianzia","xianzao"),
            listOf("jianpan","键盘","jianpn","jianapn","jianpqn"),
            listOf("huanjing","环境","huanjng","huanjign","huanjung"),
            listOf("zaoshang","早上","zaoshng","zaoshagn","zaoshqng")
        )
        try {
            Lexicon.load(ctx,deferCorrections=true);PinyinEngine.initialize(ctx);check(PinyinEngine.ready&&FcitxEngine.ready)
            Prefs.of(ctx).edit().putBoolean(Prefs.LEARN,false).commit();Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            fun query(raw:String,target:String,kind:String,split:String,mask:Int) {
                SpellingAssist.correctionFlags=mask;PinyinEngine.endInput();val start=SystemClock.elapsedRealtime()
                val words=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){}
                rows.put(JSONObject().put("input",raw).put("target",target).put("kind",kind).put("split",split).put("mask",mask)
                    .put("ms",SystemClock.elapsedRealtime()-start).put("targetRank",words.indexOfFirst{it.w==target&&it.n==raw.length}.let{if(it<0)JSONObject.NULL else it+1})
                    .put("display",Lexicon.streamingDisplay(raw.map(Char::toString))).put("repairs",JSONArray(SpellingAssist.repairs(raw)))
                    .put("candidates",JSONArray().apply{words.take(16).forEach{put(JSONObject().put("word",it.w).put("reading",it.py).put("n",it.n).put("correction",it.correction))}}))
            }
            families.forEachIndexed {index,f->
                val split=if(index<6)"development" else "validation"
                query(f[0],f[1],"exact",split,15)
                for(column in 2..4) {
                    val kind=listOf("missing","swap","near")[column-2];val mask=listOf(8,2,1)[column-2]
                    query(f[column],f[1],kind,split,mask);query(f[column],f[1],kind,split,15)
                }
            }
        } catch(t:Throwable) {error=t.javaClass.simpleName+": "+t.message}
        finally {
            if(PinyinEngine.ready)PinyinEngine.endInput()
            i.runOnMainSync {val e=Prefs.of(ctx).edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};check(e.commit())}
            SpellingAssist.correctionFlags=oldFlags;Lexicon.learningEnabled=oldLearn;Lexicon.fuzzyRules=oldFuzzy
            File(ctx.getExternalFilesDir(null),"slip-coverage-probe/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true).put("error",error).put("cases",rows)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(error.isEmpty()&&rows.length()==84&&Prefs.of(ctx).all==saved&&hash()==personal){error}
    }
}
