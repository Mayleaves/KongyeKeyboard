package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Entry-backed abbreviation choices must consume original keys through the actual IME. */
object AbbreviationSelectionRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_") || authorized)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val personal=hash();val rows=JSONArray();var error="";var live:KongyeIME?=null;var diagnostic=JSONObject()
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var r:Any?=null;var e:Throwable?=null;i.runOnMainSync {try{r=f()}catch(t:Throwable){e=t}};e?.let {throw it};return r as T}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {tree(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::tree)
        fun safe() {val info=checkNotNull(live).currentInputEditorInfo;check(info?.packageName==ctx.packageName+".test" && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)}
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+30000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(30)};error("Timed out: $label")}
        val seq=KongyeIME::class.java.getDeclaredField("seq").apply {isAccessible=true}
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply {isAccessible=true}
        val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply {isAccessible=true}
        val candidates=KongyeIME::class.java.getDeclaredField("cands").apply {isAccessible=true}
        @Suppress("UNCHECKED_CAST") fun words()=candidates.get(live) as List<Cand>
        try {
            prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(Prefs.ABBR,true).putBoolean(Prefs.ZH,true).putBoolean(Prefs.FLOAT,false)
                .putString(Prefs.LAYOUT,"26").putBoolean(Prefs.VAULT,false).putBoolean(V3Prefs.STATS_ENABLED,false)
                .putBoolean(V3Prefs.CORRECTION_ENABLED,false).putBoolean(V3Prefs.FUZZY_ENABLED,false).commit()
            Lexicon.load(ctx);PinyinEngine.initialize(ctx)
            val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            // Request the keyboard before typing; the form's ordinary 600ms
            // delayed show can otherwise restart input after the first letters.
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0")).use {it.readBytes()}
            waitFor("independent IME"){views().filterIsInstance<KeyboardView>().any {it.isShown&&!it.preview&&(it.listener as? KongyeIME)?.let {v->v.isInputViewShown&&v.currentInputConnection!=null&&v.currentInputEditorInfo?.packageName==ctx.packageName+".test"}==true}}
            i.waitForIdleSync()
            live=ui {views().filterIsInstance<KeyboardView>().first {it.isShown&&!it.preview}.listener as KongyeIME}
            for((raw,target) in listOf("xk" to "选课","sd" to "书店","zd" to "账单","zhd" to "账单")) {
                val keys=raw.map(Char::toString)
                ui {safe();live!!.onKey(Key(Kind.RESET));raw.forEach {live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                waitFor("$raw live settled"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)}
                val before=ui {words().first().w}
                ui {safe();live!!.onExpand()}
                waitFor("$raw expanded target"){safe();resolved.get(live)==keys&&!pending.getBoolean(live)&&words().any {it.w==target&&it.n==raw.length}}
                val rank=ui {
                    safe();check(words().first().w==before){"Expanded coverage displaced original first candidate"}
                    val at=words().indexOfFirst {it.w==target&&it.n==raw.length}
                    val c=words()[at];check(c.e!=null && c.nativeChoice==null && c.abbr && !c.correction)
                    live!!.onCandidate(at);at+1
                }
                waitFor("$raw committed without suffix"){safe();(seq.get(live) as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(80,0)?.toString()==target}
                ui {safe();repeat(target.codePointCount(0,target.length)){live!!.onKey(Key(Kind.DEL))}}
                waitFor("$raw backspace"){safe();live!!.currentInputConnection?.getTextBeforeCursor(80,0).isNullOrEmpty()}
                rows.put(JSONObject().put("input",raw).put("target",target).put("originalFirst",before).put("expandedRank",rank).put("passed",true))
            }
            // Full spelling and abbreviation-off guards use the same public engine.
            check(Lexicon.initialCoverageCandidates(listOf("xuan","ke"),256){true}.isEmpty())
            check(Lexicon.initialCoverageCandidates(listOf("x","'","k"),256){true}.isEmpty())
            check(PinyinEngine.candidates("xuanke".map(Char::toString),false).first().w=="选课")
        } catch(t:Throwable){
            error=t.javaClass.simpleName+": "+t.message
            diagnostic=ui {JSONObject().put("seq",seq.get(live)).put("resolved",resolved.get(live))
                .put("pending",pending.get(live)).put("first",words().firstOrNull()?.w)
                .put("nativeReady",FcitxEngine.ready).put("pinyinReady",PinyinEngine.ready)}
            val stacks=JSONObject()
            Thread.getAllStackTraces().filterKeys {it.name.contains("Kongye")||it.name=="main"}.forEach {(thread,frames)->stacks.put(thread.name,frames.joinToString("\n"))}
            diagnostic.put("stacks",stacks)
        }
        finally {
            ui {
                live?.takeIf {it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let {it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}
                val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()
            }
            File(ctx.getExternalFilesDir(null),"abbreviation-selection/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("complete",true)
                .put("passed",error.isEmpty()&&rows.length()==4).put("error",error).put("cases",rows)
                .put("diagnostic",diagnostic)
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(error.isEmpty()&&rows.length()==4&&prefs.all==saved&&hash()==personal){error}
        i.sendStatus(0,Bundle().apply {putString("stream","ABBREVIATION SELECTION PASSED: 4 actual expanded choices, original-first preservation, full consumption, backspace and data restoration\n")})
    }
}
