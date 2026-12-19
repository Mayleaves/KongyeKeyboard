package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Independent synthetic words. Never open an editor or output personal candidates. */
object DailyPhraseProbe {
    /** Prove that each ambiguous abbreviation matches without a literal,
     * then that the unchanged full-spelling page wins at any top-three slot. */
    private fun boundaries():Int {
        var checked=0
        val stub=Cand("候选",1,null,0f)
        for((py,word) in listOf("dan shi" to "但是","ban quan" to "版权","bu ken" to "不肯",
                "dao shou" to "到手","feng xian" to "风险","he jie" to "和解",
                "qian jin" to "前进","na shou" to "拿手")) {
            val raw=py.replace(" ","")
            check(PhraseAbbreviations.include(raw,listOf(stub)).size==2){raw}
            for(at in 0..2) {
                val page=List(3){if(it==at)Cand(word,raw.length,null,0f,py=py) else stub}
                check(PhraseAbbreviations.include(raw,page)===page){raw}
                checked++
            }
        }
        for(raw in listOf("sh'di'zhi","s'h'd'z","shou'h'd'z","wu'tang'x'b","ri'chang's'h")) {
            val target=when(raw[0]){'s'->"收货地址";'w'->"无糖雪碧";else->"日常生活"}
            val page=PhraseAbbreviations.include(raw,listOf(stub))
            check(page.size==2 && page.first()===stub && page[1].w==target && page[1].n==raw.count{it!='\''})
            checked++
        }
        for(raw in listOf("s'hdiz'hi","s''hdz","shdz'","'shdz","w'utangxb","richa'ngsh","shouhuodizhi","ying","chen","shi")) {
            val page=listOf(stub)
            check(PhraseAbbreviations.include(raw,page)===page){raw}
            checked++
        }
        return checked
    }

    fun run(i:Instrumentation,token:String,authorized:Boolean,diagnostic:Boolean) {
        check(Build.MODEL.startsWith("sdk_") || authorized && !diagnostic)
        val ctx=i.targetContext
        val prefs=Prefs.of(ctx).all.toMap()
        val learning=Lexicon.learningEnabled
        val fuzzy=Lexicon.fuzzyRules
        val flags=SpellingAssist.correctionFlags
        fun hashes()=listOf("user_lexicon.txt","typing-stats.json").map {name->
            val f=File(ctx.filesDir,name)
            if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).toList() else null
        }
        val before=hashes()
        val rows=JSONArray()
        val extension=JSONArray()
        var guards=0
        var error=""
        try {
            EngineStartup.start(ctx)
            EngineStartup.awaitCandidates(listOf("mno"),false){true}
            check(PinyinEngine.ready && FcitxEngine.ready)
            Lexicon.learningEnabled=false
            Lexicon.fuzzyRules=emptySet()
            SpellingAssist.correctionFlags=15
            if(!diagnostic)guards=boundaries()
            val sdk=Build.MODEL.startsWith("sdk_")
            fun query(word:String,reading:String,raw:String,kind:String,group:String,abbr:Boolean=true) {
                PinyinEngine.endInput()
                val keys=raw.map(Char::toString)
                val row=JSONObject().put("input",raw).put("word",word).put("reading",reading)
                    .put("group",group).put("kind",kind).put("abbr",abbr)
                val count=raw.count {it!='\''}
                fun inspect(stage:String,page:List<Cand>):Boolean {
                    val index=page.indexOfFirst {it.w==word}
                    val c=page.getOrNull(index)
                    val valid=c!=null && c.n==count && c.py==reading && !c.correction && !c.fuzzy
                    val data=JSONObject().put("size",page.size).put("textRank",index+1)
                        .put("rank",if(valid)index+1 else 0)
                    if(sdk)data.put("head",JSONArray(page.take(5).map {listOf(it.w,it.py,it.n,it.correction,it.abbr)}))
                    if(c!=null)data.put("reading",c.py.orEmpty()).put("consumed",c.n).put("correction",c.correction)
                        .put("abbr",c.abbr).put("entry",c.e!=null)
                    row.put(stage,data)
                    return page.isNotEmpty() && (c==null || c.n in 1..count)
                }
                var primary=false
                val page=PinyinEngine.candidatesLive(keys,abbr,{true}){primary=inspect("first",it)}
                val final=inspect("final",page)
                val results=if(group=="extension")extension else rows
                results.put(row.put("passed",primary && final))
            }
            val lines=i.context.assets.open("daily-phrases.txt").bufferedReader().use {it.readLines()}
            check(lines.size==80)
            val extra=i.context.assets.open("daily-phrases-extra.txt").bufferedReader().use {it.readLines()}
            check(extra.size==23)
            for((id,line) in (lines+extra).withIndex()) {
                val word=line.substringBefore(' ')
                val reading=line.substringAfter(' ')
                val tokens=reading.split(' ')
                check(tokens.size==word.length)
                val group=when {id<64->"development";id<80->"comparison";else->"extension"}
                for(mask in 0..3) {
                    val raw=tokens.mapIndexed {index,s->
                        val bit=if(index<tokens.size/2)1 else 2
                        if(mask and bit!=0)s else s.take(1)
                    }.joinToString("")
                    query(word,reading,raw,listOf("initials","prefix","suffix","full")[mask],group)
                    if(id<80 && id%10==0 && mask<=1)query(word,reading,raw,"disabled","control",false)
                }
            }
            for(code in listOf("shi","ying","chen","fan","wtkl","wutangkl","kaoshi","kanjie","byui","nani",
                "tianqi","nihao","tingbuchulai","tingbuchuali","hello","github","wenti","keli","kele","wt","yidian","xian","yinggai","choufeng"))
                query("","",code,"control","control")
        }catch(t:Throwable){error=t.javaClass.simpleName+" "+t.stackTrace.take(4).joinToString()}
        finally {
            runCatching {PinyinEngine.endInput()}
            Lexicon.learningEnabled=learning;Lexicon.fuzzyRules=fuzzy;SpellingAssist.correctionFlags=flags
            val after=hashes()
            val ok=error.isEmpty() && prefs==Prefs.of(ctx).all && before==after && rows.length()==360 &&
                extension.length()==92 && (0 until extension.length()).all{extension.getJSONObject(it).getBoolean("passed")} &&
                (0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}
            val mode=if(diagnostic)"daily-phrases-probe" else "daily-phrases"
            File(ctx.getExternalFilesDir(null),mode+"/results.json").apply{parentFile?.mkdirs()}.writeText(
                JSONObject().put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("runToken",token).put("complete",true).put("passed",ok).put("error",error).put("boundaryChecks",guards)
                    .put("settingsPreserved",prefs==Prefs.of(ctx).all).put("personalDataPreserved",before[0]==after[0])
                    .put("statsDataPreserved",before[1]==after[1]).put("cases",rows).put("extension",extension).put("diagnostic",diagnostic).toString(2))
            check(ok){error}
        }
    }
}
