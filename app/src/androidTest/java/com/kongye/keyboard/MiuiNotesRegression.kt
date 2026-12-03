package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.InputConnection
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Explicitly requested MIUI compatibility check. Only a newly created, empty QA note is editable. */
object MiuiNotesRegression {
    @JvmOverloads fun run(i:Instrumentation,token:String,authorized:Boolean,recordingOnly:Boolean=false) {
        check(authorized) {"MIUI note UI requires explicit authorization"}
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun digest():String? {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}else null}
        val personal=digest();val cases=JSONArray();var passed=false;var failure=""
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var value:Any?=null;var error:Throwable?=null;i.runOnMainSync {try {value=f()}catch(t:Throwable){error=t}};error?.let {throw it};return value as T}
        fun waitFor(label:String,f:()->Boolean) {val end=SystemClock.uptimeMillis()+30000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(60)};error("Timed out: $label")}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {tree(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::tree)
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        auto.serviceInfo=auto.serviceInfo.apply {flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS}
        fun shell(command:String) {android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(command)).use {it.readBytes()}}
        var live:KongyeIME?=null
        fun connection():InputConnection {
            val ime=checkNotNull(live)
            check(ime.currentInputEditorInfo?.packageName=="com.miui.notes") {"MIUI QA editor lost focus; no input sent"}
            return checkNotNull(ime.currentInputConnection)
        }
        fun text(c:InputConnection)=c.getTextBeforeCursor(10000,0)?.toString().orEmpty()+c.getSelectedText(0)?.toString().orEmpty()+c.getTextAfterCursor(10000,0)?.toString().orEmpty()
        val marker="KONGYE_QA_422_"+token.takeLast(8)
        val initial=marker+"_ALPHA\nBETA"
        fun noteFields():List<CharSequence> {
            val root=auto.windows.firstOrNull {w->w.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                w.root?.packageName?.toString()=="com.miui.notes"}?.root ?: auto.rootInActiveWindow?.takeIf {it.packageName?.toString()=="com.miui.notes"} ?: return emptyList()
            val fields=mutableListOf<CharSequence>()
            fun visit(n:android.view.accessibility.AccessibilityNodeInfo) {
                if(n.isEditable || n.className?.toString()=="android.widget.EditText")fields.add(n.text ?: "")
                for(at in 0 until n.childCount)n.getChild(at)?.let(::visit)
            }
            visit(root);return fields
        }
        fun noteText()=noteFields().firstOrNull {it.contains(marker)}?.toString().orEmpty()
        fun guarded():InputConnection=connection().also {check(noteText().contains(marker)) {"QA marker missing; no edit sent"}}
        fun node(pkg:String,match:(android.view.accessibility.AccessibilityNodeInfo)->Boolean):android.view.accessibility.AccessibilityNodeInfo? {
            fun visit(n:android.view.accessibility.AccessibilityNodeInfo):android.view.accessibility.AccessibilityNodeInfo? {
                if(match(n))return n
                for(at in 0 until n.childCount)n.getChild(at)?.let {visit(it)?.let {found->return found}}
                return null
            }
            for(w in auto.windows)w.root?.takeIf {it.packageName?.toString()==pkg}?.let {visit(it)?.let {found->return found}}
            return null
        }
        fun tapNode(n:android.view.accessibility.AccessibilityNodeInfo) {
            val bounds=android.graphics.Rect();n.getBoundsInScreen(bounds);check(!bounds.isEmpty)
            val now=SystemClock.uptimeMillis()
            for(action in intArrayOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
                val event=android.view.MotionEvent.obtain(now,SystemClock.uptimeMillis(),action,bounds.exactCenterX(),bounds.exactCenterY(),0).apply {source=android.view.InputDevice.SOURCE_TOUCHSCREEN}
                try {check(auto.injectInputEvent(event,true))}finally {event.recycle()}
            }
        }
        fun shot(name:String) {
            check(node("com.miui.notes") {it.text?.contains(marker)==true}!=null) {"QA note no longer visible; no screenshot taken"}
            val image=checkNotNull(auto.takeScreenshot());val folder=File(ctx.getExternalFilesDir(null),"miui-notes").apply {mkdirs()}
            folder.resolve("$name.png").outputStream().use {image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};image.recycle()
        }
        fun key(c:InputConnection,code:Int) {val now=SystemClock.uptimeMillis();for(a in intArrayOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP))c.sendKeyEvent(KeyEvent(now,now,a,code,0))}
        try {
            ui {prefs.edit().putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.LEARN,false).putBoolean(Prefs.VAULT,false).putBoolean(V3Prefs.STATS_ENABLED,false).commit()}
            shell("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true")
            waitFor("isolated keyboard") {views().filterIsInstance<KeyboardView>().any {it.isShown&&!it.preview && (it.listener as? KongyeIME)?.currentInputEditorInfo?.packageName==ctx.packageName+".test"}}
            live=ui {views().filterIsInstance<KeyboardView>().first {it.isShown&&!it.preview}.listener as KongyeIME}
            shell("am start -W -a android.intent.action.INSERT_OR_EDIT -t text/plain -n com.miui.notes/.ui.activity.CreateTextNoteBridgeActivity")
            waitFor("new MIUI editor") {live?.currentInputEditorInfo?.packageName=="com.miui.notes"}
            SystemClock.sleep(1800)
            waitFor("new MIUI accessible fields") {noteFields().size>=2}
            ui {val c=connection();check(noteFields().all {s->s.all {it.isWhitespace() || it=='\u200b' || it=='\ufeff'}}) {"New MIUI note is not empty; no input sent"};check(c.commitText(initial,1))}
            waitFor("QA seed committed") {connection();noteText().contains(initial)}
            ui {guarded();live!!.requestShowSelf(0)}
            waitFor("MIUI QA keyboard visible") {guarded();live!!.isInputViewShown}
            cases.put(JSONObject().put("kind","QA-seed").put("fullTextLength",noteText().length).put("inputContextLength",ui {text(connection()).length}))
            if(!recordingOnly) {
            ui {repeat(4){key(guarded(),KeyEvent.KEYCODE_DPAD_LEFT)}}
            waitFor("caret at second paragraph") {guarded().getTextAfterCursor(16,0)?.startsWith("BETA")==true}
            ui {
                val c=guarded();val selected=c.getSelectedText(0)
                cases.put(JSONObject().put("kind","before-paragraph-delete").put("selectedLength",selected?.length ?: 0)
                    .put("beforeLength",c.getTextBeforeCursor(10000,0)?.length ?: -1).put("afterLength",c.getTextAfterCursor(10000,0)?.length ?: -1))
                check(selected.isNullOrEmpty()) {"QA cursor has a selection; no deletion sent"}
                shot("before-paragraph-delete");EditorDeletion.delete(c,"com.miui.notes")
            }
            waitFor("native backspace merges paragraphs") {connection();noteText().contains(marker+"_ALPHABETA")}
            cases.put(JSONObject().put("kind","paragraph-start-backspace").put("passed",true))
            ui {key(guarded(),KeyEvent.KEYCODE_DPAD_RIGHT);EditorDeletion.delete(guarded(),"com.miui.notes")}
            waitFor("single character delete") {connection();noteText().contains(marker+"_ALPHAETA")}
            cases.put(JSONObject().put("kind","one-character-backspace").put("passed",true))
            }
            ui {guarded();live!!.requestHideSelf(0)}
            waitFor("IME actually hidden") {!live!!.isInputViewShown}
            SystemClock.sleep(600)
            ui {val insets=android.inputmethodservice.InputMethodService.Insets();live!!.onComputeInsets(insets);check(insets.touchableRegion.isEmpty);cases.put(JSONObject().put("kind","hidden-ime-empty-region").put("contentTop",insets.contentTopInsets).put("visibleTop",insets.visibleTopInsets).put("passed",true))}
            shot("hidden-keyboard")
            // Open only the recording setup over this QA note; never start a recording.
            tapNode(checkNotNull(node("com.miui.notes") {it.text?.contains(marker)==true}))
            waitFor("QA editor reopened") {live!!.currentInputEditorInfo?.packageName=="com.miui.notes" && live!!.isInputViewShown && noteText().contains(marker)}
            shot("keyboard-before-recording")
            tapNode(checkNotNull(node("com.kongye.floatball") {it.contentDescription?.startsWith("空叶悬浮球：")==true}))
            waitFor("float menu recording item") {node("com.kongye.floatball") {it.contentDescription?.toString()=="录屏"}!=null}
            check(node("com.miui.notes") {it.text?.contains(marker)==true}!=null)
            val record=checkNotNull(node("com.kongye.floatball") {it.contentDescription?.toString()=="录屏"})
            check(record.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            waitFor("recording setup overlay") {node("com.kongye.floatball") {it.contentDescription?.toString()=="关闭录制准备"}!=null}
            SystemClock.sleep(600);shot("recording-setup")
            ui {live!!.requestHideSelf(0)}
            waitFor("keyboard hidden under recording setup") {!live!!.isInputViewShown}
            SystemClock.sleep(600);shot("recording-hidden")
            val toolbar=node("com.miui.notes") {it.viewIdResourceName=="com.miui.notes:id/btnAskAi" || it.text?.startsWith("总结、润色、对话")==true}
            if(toolbar!=null) {
                val bounds=android.graphics.Rect();toolbar.getBoundsInScreen(bounds)
                cases.put(JSONObject().put("kind","recording-toolbar-position").put("topPx",bounds.top).put("screenHeightPx",ctx.resources.displayMetrics.heightPixels))
                check(bounds.top>ctx.resources.displayMetrics.heightPixels*.8f) {"MIUI toolbar still floats at the previous keyboard height"}
            } else error("MIUI toolbar not accessible; position not verified")
            val close=checkNotNull(node("com.kongye.floatball") {it.contentDescription?.toString()=="关闭录制准备"})
            check(close.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
            cases.put(JSONObject().put("kind","recording-setup-hide").put("passed",true).put("actualRecordingStarted",false))
            passed=true
        } catch(t:Throwable) {failure=t.javaClass.simpleName+": "+t.message;throw t}
        finally {
            ui {val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()}
            File(ctx.getExternalFilesDir(null),"miui-notes").apply {mkdirs()}.resolve("results.json").writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("passed",passed).put("failure",failure)
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",digest()==personal).put("cases",cases).toString(2))
        }
        check(prefs.all==saved && digest()==personal)
        i.sendStatus(0,Bundle().apply {putString("stream",if(recordingOnly)"MIUI RECORDING SETUP PASSED: toolbar position and hidden IME; no recording started; data restored\n" else "MIUI QA NOTE PASSED: native paragraph merge, single-character backspace, recording toolbar position and hidden IME; data restored\n")})
    }
}
