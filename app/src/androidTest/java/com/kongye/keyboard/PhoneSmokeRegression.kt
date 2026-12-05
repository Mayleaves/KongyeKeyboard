package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.*
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Explicitly authorized phone UI checks confined to our disposable, non-learning field. */
object PhoneSmokeRegression {
    @JvmOverloads fun run(i:Instrumentation,token:String,authorized:Boolean,landscape:Boolean=false,editOnly:Boolean=false) {
        check(authorized) {"Physical UI testing requires explicit authorization"}
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun digest():String? {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}else null}
        val personal=digest();val records=JSONArray();val handwritingGeometry=JSONArray();var passed=false;var failure="";var ime:KongyeIME?=null
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var v:Any?=null;var e:Throwable?=null;i.runOnMainSync {try{v=f()}catch(t:Throwable){e=t}};e?.let {throw it};return v as T}
        fun waitFor(label:String,f:()->Boolean) {val end=SystemClock.uptimeMillis()+30000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(40)};error("Timed out: $label")}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {tree(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::tree)
        fun safe(live:KongyeIME) {
            val info=live.currentInputEditorInfo
            check(info!=null && info.packageName==ctx.packageName+".test" && (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)!=0) {"Independent editor lost focus; no input sent"}
        }
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        val seq=KongyeIME::class.java.getDeclaredField("seq").apply {isAccessible=true}
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply {isAccessible=true}
        val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply {isAccessible=true}
        val candidates=KongyeIME::class.java.getDeclaredField("cands").apply {isAccessible=true}
        val rows=KeyboardView::class.java.getDeclaredField("rows").apply {isAccessible=true}
        val side=HandwriteView::class.java.getDeclaredMethod("sideRect",Int::class.javaPrimitiveType).apply {isAccessible=true}
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val folder=File(ctx.getExternalFilesDir(null),"phone-smoke").apply {mkdirs()}
        fun geometry(stage:String) {
            handwritingGeometry.put(ui {JSONObject().put("stage",stage).put("views",JSONArray().apply {
                views().filter {it is HandwriteView||it is FullHandwritingControls||it is CandidateBar||it.javaClass.simpleName=="Root"}.forEach {v->
                    val at=IntArray(2);v.getLocationInWindow(at)
                    put(JSONObject().put("type",v.javaClass.simpleName).put("shown",v.isShown).put("width",v.width).put("height",v.height)
                        .put("x",at[0]).put("y",at[1]).put("layoutRequested",v.isLayoutRequested).put("parent",v.parent?.javaClass?.simpleName)
                        .put("fullScreen",(v as? HandwriteView)?.fullScreen))
                }
            })})
        }
        fun shot(name:String) {
            ui {safe(checkNotNull(ime))}
            val image=checkNotNull(auto.takeScreenshot());File(folder,"${if(landscape) "landscape-" else ""}$name.png").outputStream().use {image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};image.recycle()
        }
        fun tap(view:View,x:Float,y:Float) {
            safe(checkNotNull(ime));val now=SystemClock.uptimeMillis()
            for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val event=MotionEvent.obtain(now,SystemClock.uptimeMillis(),action,x,y,0).apply {source=InputDevice.SOURCE_TOUCHSCREEN}
                try {check(view.onTouchEvent(event))}finally {event.recycle()}
            }
        }
        try {
            ui {prefs.edit().putBoolean(Prefs.ZH,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.SPLIT_LAYOUT,false)
                .putBoolean(V3Prefs.ORIENTATION_LAYOUT,false).putString(Prefs.LAYOUT,"26").putInt(V3Prefs.ONE_HAND,0)
                .putInt(V3Prefs.PINYIN_POSITION,0).putBoolean(Prefs.LEARN,false).putBoolean(Prefs.VAULT,false)
                .putBoolean(V3Prefs.STATS_ENABLED,false).commit()}
            Lexicon.load(ctx);PinyinEngine.initialize(ctx)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ez landscape $landscape")).use {it.readBytes()}
            SystemClock.sleep(1200);i.waitForIdleSync()
            waitFor("independent phone keyboard") {views().filterIsInstance<KeyboardView>().any {it.isShown&&!it.preview && (it.listener as? KongyeIME)?.currentInputEditorInfo?.packageName==ctx.packageName+".test"}}
            val live=ui {views().filterIsInstance<KeyboardView>().first {it.isShown&&!it.preview}.listener as KongyeIME};ime=live
            waitFor("requested editor orientation") {safe(live);live.resources.configuration.orientation==
                if(landscape)android.content.res.Configuration.ORIENTATION_LANDSCAPE else android.content.res.Configuration.ORIENTATION_PORTRAIT}
            fun board()=views().filterIsInstance<KeyboardView>().first {it.isShown&&!it.preview && it.listener===live}
            fun before()=live.currentInputConnection?.getTextBeforeCursor(80,0)?.toString().orEmpty()
            for(layout in listOf("26","14","9")) {
                ui {safe(live);live.onKey(Key(Kind.RESET));prefs.edit().putString(Prefs.LAYOUT,layout).commit()}
                SystemClock.sleep(250);i.waitForIdleSync()
                val keys=mutableListOf<String>()
                for(letter in "nihao") {
                    ui {
                        safe(live);val b=board()
                        @Suppress("UNCHECKED_CAST") val key=(rows.get(b) as List<Row>).flatMap {it.keys}.first {it.kind==Kind.LETTER && letter in it.letters}
                        check(key.rect.left>=0 && key.rect.right<=b.width+1 && key.rect.top>=0 && key.rect.bottom<=b.height+1) {"Key extends outside phone keyboard"}
                        keys.add(key.letters);tap(b,key.rect.centerX(),key.rect.centerY())
                    }
                    SystemClock.sleep(20)
                }
                waitFor("$layout decoded actual key taps") {safe(live);seq.get(live)==keys && resolved.get(live)==keys && !pending.getBoolean(live)}
                shot("layout-$layout")
                ui {
                    safe(live)
                    @Suppress("UNCHECKED_CAST") val words=candidates.get(live) as List<Cand>
                    val index=words.indexOfFirst {it.w=="你好" && it.n==keys.size}
                    check(index>=0) {"Actual $layout taps did not produce full 你好: ${words.take(12).map {it.w}}"}
                    live.onCandidate(index)
                }
                waitFor("$layout candidate commit") {safe(live);before()=="你好"}
                ui {safe(live);repeat(2){live.onKey(Key(Kind.DEL))}}
                waitFor("$layout delete committed text") {safe(live);before().isEmpty()}
                records.put(JSONObject().put("kind","layout-select-delete").put("layout",layout).put("keys",JSONArray(keys)).put("passed",true))
                report("PHONE $layout: actual key-center taps, raw groups, full 你好 selection and two-character backspace passed")
            }
            ui {safe(live);prefs.edit().putString(Prefs.LAYOUT,"26").commit();live.onTool("edit")}
            waitFor("docked edit panel") {views().filterIsInstance<EditPanelView>().any {it.isShown}}
            SystemClock.sleep(250);shot("docked-edit")
            records.put(JSONObject().put("kind","docked-edit-display").put("landscape",landscape).put("passed",true))
            ui {safe(live);live.onTool("edit");prefs.edit().putBoolean(Prefs.FLOAT,true).commit()}
            SystemClock.sleep(400)
            ui {safe(live);check(board().width>0 && board().width<ctx.resources.displayMetrics.widthPixels)}
            shot("floating");records.put(JSONObject().put("kind","floating-layout").put("passed",true))
            ui {safe(live);live.onTool("edit")}
            waitFor("floating edit panel") {views().filterIsInstance<EditPanelView>().any {it.isShown}}
            SystemClock.sleep(250);shot("floating-edit")
            records.put(JSONObject().put("kind","floating-edit-display").put("landscape",landscape).put("passed",true))
            if(!editOnly) {
            ui {safe(live);prefs.edit().putBoolean(Prefs.FLOAT,false).commit();live.onTool("handwrite")}
            waitFor("phone half-screen handwriting") {views().filterIsInstance<HandwriteView>().any {it.isShown}}
            val writing=ui {views().filterIsInstance<HandwriteView>().first {it.isShown}}
            SystemClock.sleep(300)
            val halfHeight=ui {writing.height}
            val halfTop=ui {val at=IntArray(2);writing.getLocationInWindow(at);at[1]}
            val halfAction=ui {writing.actionButtonSize(halfHeight)}
            geometry("half-before-expand")
            ui {safe(live);val r=side.invoke(writing,5) as android.graphics.RectF;tap(writing,r.centerX(),r.centerY())}
            geometry("immediately-after-expand")
            waitFor("phone full-screen handwriting layout") {writing.fullScreen && writing.isShown && writing.width>0 && writing.height>0 && !writing.isLayoutRequested &&
                views().filterIsInstance<FullHandwritingControls>().any {it.isShown && it.width>0 && it.height>0 && !it.isLayoutRequested}}
            geometry("full-layout-ready")
            // A mode flag and measured bounds can precede the compositor frame.
            // Capture only after the new controls have actually drawn twice.
            val drawn=java.util.concurrent.CountDownLatch(1)
            val controls=ui {views().filterIsInstance<FullHandwritingControls>().first {it.isShown}}
            var drawCount=0
            val drawListener=ViewTreeObserver.OnDrawListener {
                if(++drawCount>=2)drawn.countDown() else controls.postInvalidateOnAnimation()
            }
            ui {controls.viewTreeObserver.addOnDrawListener(drawListener);controls.postInvalidateOnAnimation()}
            try {check(drawn.await(5,java.util.concurrent.TimeUnit.SECONDS)) {"Full handwriting controls did not draw"}}
            finally {ui {if(controls.viewTreeObserver.isAlive)controls.viewTreeObserver.removeOnDrawListener(drawListener)}}
            i.waitForIdleSync();SystemClock.sleep(100)
            ui {
                safe(live)
                val buttons=tree(controls).filter {it.contentDescription?.toString() in listOf("收回全屏手写","撤销笔画","重做笔画","空格","删除","回车")}
                check(buttons.size==6 && buttons.all {it.width>0&&it.height>0} && buttons.maxOf {it.width}-buttons.minOf {it.width}<=1)
                check(buttons.all {kotlin.math.abs(it.width-halfAction.x)<=1 && kotlin.math.abs(it.height-halfAction.y)<=1}) {"Full actions no longer match half-screen Enter size"}
                val bar=views().filterIsInstance<CandidateBar>().first {it.isShown&&it.listener===live}
                val at=IntArray(2);bar.getLocationInWindow(at)
                val canvasAt=IntArray(2);writing.getLocationInWindow(canvasAt)
                val controlAt=IntArray(2);controls.getLocationInWindow(controlAt)
                check(canvasAt[1]<halfTop && canvasAt[1]+writing.height==at[1]) {"Full canvas must extend above the half pad and meet the actual candidate bar"}
                check(at[1]+bar.height==controlAt[1] && controlAt[1]+controls.height<=controls.rootView.height) {"Full handwriting controls overlap or leave the window"}
                check(writing.writingBounds().right>writing.width-10*ctx.resources.displayMetrics.density) {"Full handwriting must use the former side rail"}
                val insets=android.inputmethodservice.InputMethodService.Insets();live.onComputeInsets(insets)
                check(insets.contentTopInsets==at[1]) {"Phone reserves hidden keyboard below full-screen handwriting"}
                check(insets.touchableRegion.contains(canvasAt[0]+writing.width/2,canvasAt[1]+writing.height/2)) {"Full canvas is not touchable"}
                val pad=writing.writingBounds()
                val now=SystemClock.uptimeMillis()
                for((action,point) in listOf(MotionEvent.ACTION_DOWN to (pad.centerX() to pad.top+12),MotionEvent.ACTION_MOVE to (pad.centerX()+30 to pad.top+45),MotionEvent.ACTION_UP to (pad.centerX()+45 to pad.top+70))) {
                    val event=MotionEvent.obtain(now,SystemClock.uptimeMillis(),action,point.first,point.second,0)
                    try {check(writing.onTouchEvent(event))}finally {event.recycle()}
                }
                check(writing.canUndo&&writing.inkStrokes().size==1) {"Upper full-screen canvas lost handwriting"}
                writing.undoStroke();check(writing.canRedo&&writing.empty)
                writing.redoStroke();check(writing.canUndo&&writing.inkStrokes().size==1)
                writing.clear()
            }
            shot("full-handwriting");records.put(JSONObject().put("kind","compact-full-handwriting-insets")
                .put("halfCanvasHeightPx",halfHeight).put("fullCanvasHeightPx",ui {writing.height})
                .put("halfCanvasTopPx",halfTop).put("upperInkUndoRedo",true)
                .put("controlsHeightPx",ui {controls.height}).put("drawsBeforeCapture",drawCount).put("passed",true))
            ui {safe(live);views().first {it.isShown && it.contentDescription=="收回全屏手写"}.performClick()}
            waitFor("phone handwriting collapse") {!writing.fullScreen}
            ui {safe(live);live.requestHideSelf(0)}
            waitFor("phone keyboard hidden") {!live.isInputViewShown}
            ui {
                safe(live);val insets=android.inputmethodservice.InputMethodService.Insets();live.onComputeInsets(insets)
                check(insets.touchableRegion.isEmpty && insets.contentTopInsets==insets.visibleTopInsets) {"Hidden IME keeps an old touch/visible region"}
            }
            records.put(JSONObject().put("kind","hidden-ime-clears-insets").put("passed",true))
            }
            passed=true
        } catch(t:Throwable) {
            failure=t.javaClass.simpleName+": "+t.message
            if(ime!=null)runCatching {geometry("failure");shot("failure")}
            throw t
        }
        finally {
            ui {
                ime?.takeIf {it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let {it.onKey(Key(Kind.RESET));it.onKey(Key(Kind.ABC));it.requestHideSelf(0)}
                val edit=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->edit.putString(k,v);is Boolean->edit.putBoolean(k,v);is Int->edit.putInt(k,v);is Long->edit.putLong(k,v);is Float->edit.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")edit.putStringSet(k,v as Set<String>)}};edit.commit()
            }
            File(folder,"results.json").writeText(JSONObject().put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("device",android.os.Build.MODEL).put("api",android.os.Build.VERSION.SDK_INT).put("passed",passed).put("failure",failure)
                .put("scope",if(editOnly)"editing" else "full-smoke")
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",digest()==personal).put("cases",records).put("handwritingGeometry",handwritingGeometry).toString(2))
        }
        check(prefs.all==saved && digest()==personal)
        report(if(editOnly)"PHONE EDIT PASSED: actual key taps, selection/delete, docked and floating edit panels; settings and learning data preserved" else "PHONE SMOKE PASSED: 26/14/9 actual key taps, candidate selection/delete, floating layout, compact full handwriting; settings and learning data preserved")
    }
}
