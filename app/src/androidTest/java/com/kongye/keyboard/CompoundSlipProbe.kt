package com.kongye.keyboard

import android.app.Instrumentation
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Fixed supplemental families, separate from the frozen corpus and previous slip probes. */
object CompoundSlipProbe {
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext
        i.runOnMainSync{InstallDefaults.seed(ctx);V3Prefs.migrate(ctx)}
        val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        val oldFlags=SpellingAssist.correctionFlags;val oldLearn=Lexicon.learningEnabled;val oldFuzzy=Lexicon.fuzzyRules
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val personal=hash();val rows=JSONArray();val switchChecks=JSONArray();val operationChecks=JSONArray();val cacheChecks=JSONObject();var error=""
        // full,target,missing,swap,near,missing+swap,missing+near,swap+near
        val families=listOf(
            listOf("gongyuan","公园","gonyuan","gongyaun","gingyuan","gonyaun","gonyian","gingyaun"),
            listOf("bofang","播放","bofag","boafng","vofang","boafg","vofag","voafng"),
            listOf("dakai","打开","dkai","dakia","sakai","dkia","skai","sakia"),
            listOf("xiaoxi","消息","xioxi","xaioxi","ciaoxi","xoixi","cioxi","caioxi"),
            listOf("shijie","世界","sijie","shijei","shihie","sijei","sihie","shihei"),
            listOf("paizhao","拍照","paizao","piazhao","oaizhao","piazao","oaizao","oiazhao"),
            listOf("wenjian","文件","wenjan","wenjain","wenhian","wenjna","wenhan","qenjain"),
            listOf("queren","确认","quern","qeuren","wueren","qeurn","wuern","weuren"),
            listOf("baocun","保存","bocun","baocnu","vaocun","bocnu","vocun","vaocnu"),
            listOf("lianjie","连接","lanjie","lianjei","kianjie","lanjei","kanjie","kianjei"),
            listOf("zhunbei","准备","zhunbi","zhnubei","zhunvei","zhnubi","zhunvi","xhnubei"),
            listOf("kaishui","开水","kaishi","kaishiu","kaoshui","kaishi".replace("shi","sih"),"kaoshi","kaoshiu")
        )
        try {
            Lexicon.load(ctx,deferCorrections=true);PinyinEngine.initialize(ctx);check(PinyinEngine.ready&&FcitxEngine.ready)
            prefs.edit().putBoolean(Prefs.LEARN,false).commit();Lexicon.learningEnabled=false;Lexicon.fuzzyRules=emptySet()
            fun query(raw:String,target:String,canonical:String,kind:String,split:String,mask:Int) {
                SpellingAssist.correctionFlags=mask;PinyinEngine.endInput();val start=SystemClock.elapsedRealtime();var first=-1L
                val words=PinyinEngine.candidatesLive(raw.map(Char::toString),true,{SystemClock.elapsedRealtime()-start<30000}){if(first<0)first=SystemClock.elapsedRealtime()-start}
                rows.put(JSONObject().put("input",raw).put("target",target).put("canonical",canonical).put("kind",kind).put("split",split).put("mask",mask)
                    .put("firstMs",first).put("ms",SystemClock.elapsedRealtime()-start).put("targetRank",words.indexOfFirst{it.w==target&&it.n==raw.length}.let{if(it<0)JSONObject.NULL else it+1})
                    .put("display",Lexicon.streamingDisplay(raw.map(Char::toString))).put("repairs",JSONArray(SpellingAssist.repairs(raw)))
                    .put("mappingAllowed",SpellingAssist.allows(raw,canonical))
                    .put("candidates",JSONArray().apply{words.take(20).forEach{put(JSONObject().put("word",it.w).put("reading",it.py).put("n",it.n).put("correction",it.correction))}}))
            }
            families.forEachIndexed{index,f->
                val split=if(index<6)"development"else "supplemental-validation"
                query(f[0],f[1],f[0],"exact",split,15)
                for(column in 2..7) {
                    val kind=listOf("missing","swap","near","missing-swap","missing-near","swap-near")[column-2]
                    val mask=listOf(8,2,1,10,9,3)[column-2]
                    query(f[column],f[1],f[0],kind,split,mask)
                    if(column>=5)query(f[column],f[1],f[0],kind,split,15)
                }
            }
            // Disable either necessary operation. Check spelling generation,
            // not coincidental homophones or legal native abbreviations.
            families.take(6).forEach{f->for(column in 5..7){
                val required=listOf(10,9,3)[column-5]
                for(bit in listOf(1,2,8).filter{required and it!=0}) {
                    SpellingAssist.correctionFlags=required and bit.inv()
                    val leaked=f[0] in SpellingAssist.repairs(f[column])
                    switchChecks.put(JSONObject().put("input",f[column]).put("canonical",f[0]).put("mask",SpellingAssist.correctionFlags).put("leaked",leaked))
                    check(!leaked){"Disabled operation generated compound spelling ${f[column]} -> ${f[0]}"}
                }
            }}
            for(f in listOf(listOf("shyru","shu ru","12"),listOf("dianhya","dian hua","14"),listOf("jintain","jin tian","13"),listOf("xueix","xue xi","12"))) {
                SpellingAssist.correctionFlags=f[2].toInt()
                check(!SpellingAssist.allows(f[0],f[1])){"Disabled edit reinterpreted as two enabled operations"}
                check(f[1].replace(" ","") !in SpellingAssist.repairs(f[0]))
                operationChecks.put(JSONObject().put("input",f[0]).put("reading",f[1]).put("mask",SpellingAssist.correctionFlags).put("passed",true))
            }
            SpellingAssist.correctionFlags=10
            val firstRepairs=SpellingAssist.repairs("boafg")
            check(firstRepairs==SpellingAssist.repairs("boafg"));cacheChecks.put("repeatStable",true)
            val cancelled=runCatching{SpellingAssist.repairs("boafg"){false}}.exceptionOrNull()
            check(cancelled is java.util.concurrent.CancellationException);cacheChecks.put("cacheHitCancelled",true)
            SpellingAssist.correctionFlags=0;check(SpellingAssist.repairs("boafg").isEmpty());cacheChecks.put("masterOffEmpty",true)
            SpellingAssist.correctionFlags=8;check("bofang" !in SpellingAssist.repairs("boafg"));cacheChecks.put("flagChangeIsolated",true)
            SpellingAssist.correctionFlags=10;check(firstRepairs==SpellingAssist.repairs("boafg"));cacheChecks.put("enabledRestored",true)
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            if(PinyinEngine.ready)PinyinEngine.endInput()
            i.runOnMainSync{val e=prefs.edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};check(e.commit())}
            SpellingAssist.correctionFlags=oldFlags;Lexicon.learningEnabled=oldLearn;Lexicon.fuzzyRules=oldFuzzy
            File(ctx.getExternalFilesDir(null),"compound-slip-probe/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true).put("error",error).put("cases",rows).put("switchChecks",switchChecks).put("operationChecks",operationChecks).put("cacheChecks",cacheChecks)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(error.isEmpty()&&rows.length()==120&&prefs.all==saved&&hash()==personal){error}
    }
}
