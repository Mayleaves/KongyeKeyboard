package com.kongye.keyboard

import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Rotate only the disposable editor, keeping full handwriting and ink active. */
object HandwritingRotationRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)} else "missing"}
        val personal=hash();val rows=JSONArray();var failure="";var live:KongyeIME?=null
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var r:Any?=null;var e:Throwable?=null;i.runOnMainSync {try{r=f()}catch(t:Throwable){e=t}};e?.let {throw it};return r as T}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {tree(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::tree)
        fun safe(){val e=checkNotNull(live).currentInputEditorInfo;check(e?.packageName==ctx.packageName+".test"&&e.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)}
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+15000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(40)};error("Timed out: $label")}
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val folder=File(ctx.getExternalFilesDir(null),"handwriting-rotation").apply {mkdirs()}
        fun shell(command:String){android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(command)).use {it.readBytes()}}
        fun shot(name:String) {ui {safe()};val b=checkNotNull(auto.takeScreenshot());File(folder,"$name.png").outputStream().use {b.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};b.recycle()}
        fun pad()=views().filterIsInstance<HandwriteView>().first {it.isShown}
        fun geometry(stage:String):JSONObject {
            val writing=views().filterIsInstance<HandwriteView>().firstOrNull {it.isShown}
                ?: return JSONObject().put("stage",stage).put("visibleHandwriting",false)
                    .put("views",JSONArray(views().filter {it.isShown&&(it is KeyboardView||it is HandwriteView||it is FullHandwritingControls)}.map {it.javaClass.simpleName}))
            val at=IntArray(2);writing.getLocationInWindow(at)
            val controls=views().filterIsInstance<FullHandwritingControls>().firstOrNull {it.isShown}
            val bar=views().filterIsInstance<CandidateBar>().firstOrNull {it.isShown&&it.listener===live}
            val barAt=IntArray(2);bar?.getLocationInWindow(barAt)
            val buttons=controls?.let {tree(it).filter {v->v.contentDescription?.toString() in listOf("收回全屏手写","撤销笔画","重做笔画","空格","删除","回车")}}.orEmpty()
            val insets=android.inputmethodservice.InputMethodService.Insets();live!!.onComputeInsets(insets)
            return JSONObject().put("stage",stage).put("fullScreen",writing.fullScreen).put("width",writing.width).put("height",writing.height)
                .put("x",at[0]).put("y",at[1]).put("strokeCount",writing.inkStrokes().size).put("barTop",barAt[1])
                .put("reservedTop",insets.contentTopInsets).put("controlCount",buttons.size)
                .put("buttons",JSONArray().apply {buttons.forEach {put(JSONObject().put("name",it.contentDescription).put("width",it.width).put("height",it.height))}})
        }
        try {
            prefs.edit().putBoolean(Prefs.ZH,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.SPLIT_LAYOUT,false)
                .putBoolean(V3Prefs.ORIENTATION_LAYOUT,false).putString(Prefs.LAYOUT,"26").putInt(V3Prefs.ONE_HAND,0)
                .putBoolean(Prefs.LEARN,false).putBoolean(Prefs.VAULT,false).putBoolean(V3Prefs.STATS_ENABLED,false).commit()
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
            shell("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0")
            waitFor("independent keyboard"){views().filterIsInstance<KeyboardView>().any {it.isShown&&!it.preview&&(it.listener as? KongyeIME)?.let {v->v.isInputViewShown&&v.currentInputEditorInfo?.packageName==ctx.packageName+".test"}==true}}
            live=ui {views().filterIsInstance<KeyboardView>().first {it.isShown&&!it.preview}.listener as KongyeIME}
            ui {safe();live!!.onTool("handwrite")}
            waitFor("half handwriting"){views().filterIsInstance<HandwriteView>().any {it.isShown&&it.width>0}}
            ui {
                safe();val p=pad();val side=HandwriteView::class.java.getDeclaredMethod("sideRect",Int::class.javaPrimitiveType).apply {isAccessible=true}
                val r=side.invoke(p,5) as RectF;val now=SystemClock.uptimeMillis()
                for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){val e=MotionEvent.obtain(now,now,action,r.centerX(),r.centerY(),0);try{check(p.onTouchEvent(e))}finally{e.recycle()}}
            }
            waitFor("full handwriting"){pad().fullScreen&&views().filterIsInstance<FullHandwritingControls>().any {it.isShown}}
            ui {
                safe();val p=pad();p.clear();val r=p.writingBounds();val now=SystemClock.uptimeMillis()
                for((action,point) in listOf(MotionEvent.ACTION_DOWN to (r.centerX() to r.top+30),MotionEvent.ACTION_MOVE to (r.centerX()+30 to r.top+60),MotionEvent.ACTION_UP to (r.centerX()+60 to r.top+90))){val e=MotionEvent.obtain(now,now,action,point.first,point.second,0);try{check(p.onTouchEvent(e))}finally{e.recycle()}}
                check(p.canUndo&&p.inkStrokes().size==1);rows.put(geometry("initial-full-with-ink"))
            }
            for(landscape in listOf(true,false)) {
                ui {safe()}
                shell("am start -W --activity-single-top -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez landscape $landscape --ez rotation_reopen true")
                waitFor("rotated editor $landscape") {safe();live!!.resources.configuration.orientation==(if(landscape)Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT)&&views().filterIsInstance<HandwriteView>().any {it.isShown&&it.width>0&&!it.isLayoutRequested}}
                SystemClock.sleep(300);i.waitForIdleSync()
                ui {
                    safe();rows.put(geometry("rotated-$landscape"))
                    val p=pad();check(p.fullScreen&&p.canUndo&&p.inkStrokes().size==1){"Rotation lost full handwriting or ink"}
                    val g=geometry("assert");check(g.getInt("controlCount")==6&&g.getInt("barTop")==g.getInt("reservedTop"))
                    val r=p.writingBounds();check(p.inkStrokes().flatten().all {it[0]>=0&&it[1]>=0&&it[0]<=r.width()+1&&it[1]<=r.height()+1})
                    p.undoStroke();check(p.canRedo);p.redoStroke();check(p.canUndo)
                }
                shot(if(landscape)"landscape"else"portrait")
            }
            ui {safe();pad().clear();views().first {it.isShown&&it.contentDescription=="收回全屏手写"}.performClick()}
            waitFor("collapse after rotation"){!pad().fullScreen&&pad().height>0}
            ui {safe();rows.put(JSONObject().put("kind","rotation-collapse").put("passed",true))}
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message;runCatching {ui {rows.put(geometry("failure"))};shot("failure")}}
        finally {
            ui {
                live?.takeIf {it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let {it.onKey(Key(Kind.RESET));it.onKey(Key(Kind.ABC));it.requestHideSelf(0)}
                val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()
            }
            File(folder,"results.json").writeText(JSONObject().put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("passed",failure.isEmpty()).put("error",failure).put("cases",rows).put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash()==personal).toString(2))
        }
        check(failure.isEmpty()&&prefs.all==saved&&hash()==personal){failure}
        i.sendStatus(0,Bundle().apply {putString("stream","HANDWRITING ROTATION PASSED: full mode, ink, controls and insets survive editor rotation; data restored\n")})
    }
}
