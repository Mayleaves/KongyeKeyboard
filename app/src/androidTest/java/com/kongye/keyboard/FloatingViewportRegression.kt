package com.kongye.keyboard

import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Independent adjustResize host. Only geometry and lifecycle counts cross the process boundary. */
object FloatingViewportRegression {
    fun run(i: Instrumentation, token: String) {
        check(Build.MODEL.startsWith("sdk_") && Build.HARDWARE=="ranchu" && Build.VERSION.SDK_INT>=30)
        val ctx=i.targetContext
        val host=ctx.packageName+".test"
        val prefs=Prefs.of(ctx)
        val saved=prefs.all.toMap()
        fun hash(name:String):List<Byte>? = File(ctx.filesDir,name).takeIf { it.isFile }?.let {
            MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList()
        }
        val personal=hash("user_lexicon.txt")
        val stats=hash("typing-stats.json")
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        auto.serviceInfo=auto.serviceInfo.apply {
            flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        fun shell(cmd:String) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(cmd)).use { it.readBytes() }
        }
        fun nodes(n:AccessibilityNodeInfo):List<AccessibilityNodeInfo> =
            listOf(n)+(0 until n.childCount).flatMap { n.getChild(it)?.let(::nodes).orEmpty() }
        fun views(v:View):List<View> =
            listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
        fun ui(fn:()->Unit) {
            var error:Throwable?=null
            i.runOnMainSync { try { fn() } catch(t:Throwable) { error=t } }
            error?.let { throw it }
        }
        var live:KongyeIME?=null
        var orientation=Configuration.ORIENTATION_LANDSCAPE
        val column=KongyeIME::class.java.getDeclaredField("col").apply {isAccessible=true}
        fun safe(ime:KongyeIME):Boolean {
            val info=ime.currentInputEditorInfo ?: return false
            return ime.isInputViewShown && info.packageName==host &&
                info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0 && ime.currentInputConnection!=null &&
                ime.resources.configuration.orientation==orientation
        }
        fun toggle(remote:Boolean=false)=ui {
            val ime=checkNotNull(live)
            check(safe(ime))
            // Only the IME-local EditorInfo is varied for this synchronous toolbar
            // callback. The connection and the host always belong to our test field.
            val info=checkNotNull(ime.currentInputEditorInfo)
            val original=info.packageName
            try {
                if(remote) info.packageName="com.netease.uuremote"
                ime.onTool("float")
            } finally { info.packageName=original }
        }
        val cases=JSONArray()
        fun sample(name:String, floating:Boolean):JSONObject {
            val deadline=SystemClock.uptimeMillis()+10000
            var last=""
            var stable=0
            while(SystemClock.uptimeMillis()<deadline) {
                SystemClock.sleep(60)
                auto.clearCache()
                val all=auto.windows.mapNotNull { it.root }.filter { it.packageName?.toString()==host }.flatMap(::nodes)
                val data=all.firstOrNull { it.contentDescription?.startsWith("viewport/")==true }
                    ?.contentDescription?.toString()?.split('/')?.drop(1)?.map(String::toInt) ?: continue
                val editor=all.firstOrNull { it.contentDescription?.toString()=="独立输入测试框" && it.isFocused } ?: continue
                val bounds=Rect().also { editor.getBoundsInScreen(it) }
                val row=JSONObject().put("step",name).put("visible",data[0]).put("hiddenCount",data[1])
                    .put("imeBottom",data[2]).put("barsBottom",data[3]).put("editorBottom",bounds.bottom)
                var matches=false
                ui {
                    val ime=WindowInspector.getGlobalWindowViews().flatMap(::views).filterIsInstance<KeyboardView>()
                        .filter { it.isShown && !it.preview }.mapNotNull { it.listener as? KongyeIME }.firstOrNull(::safe) ?: return@ui
                    live=ime
                    val col=column.get(ime) as View
                    val insets=InputMethodService.Insets().also { ime.onComputeInsets(it) }
                    val rect=IntArray(2).also { col.getLocationInWindow(it) }
                    val isFloat=(col.layoutParams as FrameLayout.LayoutParams).gravity and Gravity.VERTICAL_GRAVITY_MASK==Gravity.TOP
                    val decor=col.rootView.height
                    val touch=insets.touchableRegion.contains(rect[0]+col.width/2,rect[1]+col.height/2)
                    row.put("floating",isFloat).put("decorHeight",decor).put("rootHeight",(col.parent as View).height)
                        .put("contentTop",insets.contentTopInsets).put("visibleTop",insets.visibleTopInsets)
                        .put("colTop",rect[1]).put("touchable",touch)
                    matches=isFloat==floating && touch && data[0]==1 && insets.contentTopInsets==insets.visibleTopInsets &&
                        // The IME navigation bar may be added after onComputeInsets.
                        // Compare the normal and remote window geometry below.
                        if(floating) insets.contentTopInsets==decor && bounds.bottom>=decor-data[3]-24
                        else data[2]>data[3] && bounds.bottom<decor-data[3] && insets.contentTopInsets==rect[1]
                }
                val now=row.toString()
                stable=if(matches && now==last)stable+1 else 0
                last=now
                if(stable>=2) {cases.put(row);return row}
            }
            error("No stable $name geometry $last")
        }
        var failure=""
        try {
            check(prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.STATS_ENABLED,false)
                .putBoolean(Prefs.VAULT,false).putBoolean(V3Prefs.ORIENTATION_LAYOUT,false)
                .putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.SPLIT_LAYOUT,false)
                .putBoolean(Prefs.ZH,true).putString(Prefs.LAYOUT,"26").commit())
            shell("am start -W -f 0x10008000 -n $host/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ez viewport_probe true --ez landscape true --ez rotation_reopen true --ei keyboard_delay_ms 0")
            val docked=sample("docked",false)
            toggle()
            val free=sample("floating",true)
            check(free.getInt("hiddenCount")==docked.getInt("hiddenCount"))
            toggle()
            val back=sample("redocked",false)
            check(back.getInt("editorBottom")==docked.getInt("editorBottom"))
            check(back.getInt("hiddenCount")==docked.getInt("hiddenCount"))
            val seq=KongyeIME::class.java.getDeclaredField("seq").apply {isAccessible=true}
            val connection=checkNotNull(live!!.currentInputConnection)
            toggle(remote=true)
            val direct=sample("remote-direct",true)
            check(direct.getInt("hiddenCount")==back.getInt("hiddenCount"))
            check(direct.getInt("imeBottom")==free.getInt("imeBottom"))
            check(direct.getInt("editorBottom")==free.getInt("editorBottom"))
            ui {
                val ime=checkNotNull(live)
                check(safe(ime) && ime.currentInputConnection===connection)
                check(V3Prefs.keyboardForm(ime)==KeyboardForm.FLOATING)
                ime.onKey(Key(Kind.LETTER,"h"))
                check(seq.get(ime)==listOf("h"))
                ime.onKey(Key(Kind.RESET))
                direct.put("sameConnection",true).put("continuedTyping",true)
            }
            toggle(remote=true)
            val dockAgain=sample("remote-redocked",false)
            check(dockAgain.getInt("hiddenCount")==back.getInt("hiddenCount"))
            check(dockAgain.getInt("editorBottom")==docked.getInt("editorBottom"))
            // A pending composition must not be lost by hiding the window.
            ui { check(safe(live!!)); live!!.onKey(Key(Kind.LETTER,"h")) }
            toggle(remote=true)
            val composing=sample("remote-composing",true)
            check(composing.getInt("hiddenCount")==back.getInt("hiddenCount"))
            ui {
                check(safe(live!!))
                check(seq.get(live)==listOf("h"))
                composing.put("rawPreserved",true)
                live!!.onKey(Key(Kind.RESET))
            }
            toggle(remote=true)
            sample("after-reset",false)
            orientation=Configuration.ORIENTATION_PORTRAIT
            shell("am start -W -f 0x10008000 -n $host/com.kongye.keyboard.TypingFormActivity --ez bottom true --ez viewport_probe true --ez landscape false --ez rotation_reopen true")
            val portrait=sample("portrait",false)
            toggle(remote=true)
            val portraitFree=sample("remote-portrait",true)
            check(portraitFree.getInt("hiddenCount")==portrait.getInt("hiddenCount"))
        } catch(t:Throwable) { failure=t.toString() }
        finally {
            ui {
                live?.takeIf(::safe)?.requestHideSelf(0)
                val edit=prefs.edit().clear()
                for((k,v) in saved)when(v) {
                    is String -> edit.putString(k,v)
                    is Boolean -> edit.putBoolean(k,v)
                    is Int -> edit.putInt(k,v)
                    is Long -> edit.putLong(k,v)
                    is Float -> edit.putFloat(k,v)
                    is Set<*> -> @Suppress("UNCHECKED_CAST") edit.putStringSet(k,v as Set<String>)
                }
                edit.commit()
            }
            val restored=prefs.all==saved && hash("user_lexicon.txt")==personal && hash("typing-stats.json")==stats
            val report=JSONObject().put("runToken",token).put("complete",true).put("cases",cases)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("error",failure).put("settingsPreserved",prefs.all==saved)
                .put("personalDataPreserved",hash("user_lexicon.txt")==personal).put("statsDataPreserved",hash("typing-stats.json")==stats)
                .put("passed",failure.isEmpty() && restored)
            File(ctx.getExternalFilesDir(null),"floating-viewport/results.json").apply {
                parentFile?.mkdirs()
                writeText(report.toString(2))
            }
            check(restored) { "State restoration failed" }
        }
        check(failure.isEmpty()) { failure }
        i.sendStatus(0,Bundle().apply { putString("stream","FLOATING VIEWPORT PASSED\n") })
    }
}
