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

/** A queued confirm must survive the same refresh used after startup/settings changes. */
object StartupCommitRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val personal=hash();val cases=JSONArray();var failure="";var live:KongyeIME?=null
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var r:Any?=null;var t:Throwable?=null;i.runOnMainSync {try{r=f()}catch(e:Throwable){t=e}};t?.let {throw it};return r as T}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {tree(v.getChildAt(it))}else emptyList())
        fun keyboards()=WindowInspector.getGlobalWindowViews().flatMap(::tree).filterIsInstance<KeyboardView>()
        fun safe() {val e=checkNotNull(live).currentInputEditorInfo;check(e?.packageName==ctx.packageName+".test"&&e.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)}
        fun waitFor(label:String,f:()->Boolean) {val end=SystemClock.uptimeMillis()+5000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(25)};error("Timed out: $label")}
        fun before()=live!!.currentInputConnection?.getTextBeforeCursor(100,0)?.toString().orEmpty()
        try {
            prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(Prefs.ZH,true).putBoolean(Prefs.ABBR,true)
                .putBoolean(Prefs.FLOAT,false).putString(Prefs.LAYOUT,"26").putBoolean(Prefs.VAULT,false).putBoolean(V3Prefs.STATS_ENABLED,false).commit()
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
            val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0")).use {it.readBytes()}
            SystemClock.sleep(1200);i.waitForIdleSync()
            if(!ui {keyboards().any {it.isShown&&!it.preview&&(it.listener as? KongyeIME)?.let {v->v.isInputViewShown&&v.currentInputEditorInfo?.packageName==ctx.packageName+".test"}==true}}) {
                val window=auto.rootInActiveWindow
                fun editor(node:android.view.accessibility.AccessibilityNodeInfo):android.view.accessibility.AccessibilityNodeInfo? {
                    if(node.packageName?.toString()==ctx.packageName+".test"&&node.contentDescription?.toString()=="独立输入测试框"&&!node.isPassword)return node
                    for(index in 0 until node.childCount){val child=node.getChild(index) ?: continue;editor(child)?.let {return it}}
                    return null
                }
                check(window?.packageName?.toString()==ctx.packageName+".test") {"Independent test window not focused"}
                check(checkNotNull(editor(window)).performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            }
            waitFor("independent editor") {keyboards().any {it.isShown&&!it.preview&&(it.listener as? KongyeIME)?.let {v->v.isInputViewShown&&v.currentInputConnection!=null&&v.currentInputEditorInfo?.packageName==ctx.packageName+".test"}==true}}
            i.waitForIdleSync()
            live=ui {keyboards().first {it.isShown&&!it.preview}.listener as KongyeIME}
            ui {
                safe();live!!.onKey(Key(Kind.RESET))
                "nihao".forEach {live!!.onKey(Key(Kind.LETTER,it.toString()))}
                live!!.onKey(Key(Kind.SPACE))
                // This public settings callback refreshes the pending composition,
                // just as native startup completion does. No learning is enabled.
                live!!.onSharedPreferenceChanged(prefs,Prefs.LEARN)
            }
            waitFor("pending space survives refresh"){safe();before()=="你好"}
            cases.put(JSONObject().put("kind","pending-space-refresh").put("passed",true))
            ui {safe();repeat(2){live!!.onKey(Key(Kind.DEL))}}
            waitFor("clear first commit"){safe();before().isEmpty()}
            val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply {isAccessible=true}
            val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply {isAccessible=true}
            ui {safe();"nihao".forEach {live!!.onKey(Key(Kind.LETTER,it.toString()))}}
            waitFor("current candidate row") {safe();resolved.get(live)=="nihao".map(Char::toString)&&!pending.getBoolean(live)}
            ui {
                safe()
                // Deterministically model background refinement after the actual
                // candidate row has been published. Space must use that row.
                pending.setBoolean(live,true)
                live!!.onKey(Key(Kind.SPACE))
            }
            waitFor("visible candidate confirms without refinement") {safe();before()=="你好"}
            cases.put(JSONObject().put("kind","visible-row-space-before-refinement").put("passed",true))
            ui {safe();repeat(2){live!!.onKey(Key(Kind.DEL))}}
            waitFor("clear visible commit"){safe();before().isEmpty()}
            ui {
                safe();"nihao".forEach {live!!.onKey(Key(Kind.LETTER,it.toString()))}
                live!!.onKey(Key(Kind.ENTER))
            }
            waitFor("enter retains literal spelling"){safe();before()=="nihao"}
            SystemClock.sleep(250);check(ui {safe();before()=="nihao"})
            cases.put(JSONObject().put("kind","early-enter-literal-stable").put("passed",true))
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message}
        finally {
            ui {
                live?.takeIf {it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let {it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}
                val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()
            }
            File(ctx.getExternalFilesDir(null),"startup-commit/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("passed",failure.isEmpty()&&cases.length()==3).put("error",failure).put("cases",cases)
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(failure.isEmpty()&&cases.length()==3&&prefs.all==saved&&hash()==personal){failure}
        i.sendStatus(0,Bundle().apply {putString("stream","STARTUP COMMIT PASSED: queued space, refresh and immediate literal enter; data restored\n")})
    }
}
