package com.kongye.keyboard

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real bundled model trajectories followed by production IME selection/commit. */
object HandwritingPunctuationRegression {
    fun run(i:Instrumentation) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var value:Any?=null;var error:Throwable?=null;i.runOnMainSync {try{value=f()}catch(t:Throwable){error=t}};error?.let {throw it};return value as T}
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+30000;while(SystemClock.uptimeMillis()<end){if(f())return;SystemClock.sleep(50)};error("Timed out: $label")}
        fun line(vararg xy:Float)=(xy.indices step 2).map {floatArrayOf(xy[it],xy[it+1])}
        val question=listOf(line(25f,25f,30f,15f,42f,10f,55f,11f,65f,18f,68f,29f,65f,40f,57f,47f,48f,54f,45f,63f,45f,70f),line(45f,85f,45f,87f))
        val exclamation=listOf(line(50f,10f,50f,25f,50f,45f,49f,65f),line(50f,85f,50f,87f))
        val comma=listOf(line(55f,45f,58f,51f,57f,60f,53f,67f,47f,72f))
        val period=listOf(line(55f,40f,47f,41f,41f,47f,40f,55f,45f,62f,53f,64f,60f,59f,63f,51f,60f,44f,55f,40f))
        val colon=listOf(line(50f,25f,50f,27f),line(50f,72f,50f,74f))
        val traces=listOf("？" to question,"！" to exclamation,"，" to comma,"。" to period,"：" to colon,
            "+" to listOf(line(10f,50f,90f,50f),line(50f,10f,50f,90f)),
            "=" to listOf(line(10f,30f,90f,30f),line(10f,70f,90f,70f)))
        check(HandwritingCandidates.punctuationStrokes(colon)==listOf(":"))
        check(HandwritingCandidates.punctuationStrokes(colon.reversed())==listOf(":"))
        for(negative in listOf(question,exclamation,listOf(line(10f,20f,90f,20f),line(10f,70f,90f,70f)),
            listOf(line(15f,20f,25f,30f),line(40f,65f,65f,90f))))
            check(HandwritingCandidates.punctuationStrokes(negative).isEmpty())
        for(s in listOf("你","𠮟","?","!","。","、","“","”","…","("))check(HandwritingCandidates.supportedModelLabel(s))
        for(s in listOf("","你好","A","7","\n","\uD800"))check(!HandwritingCandidates.supportedModelLabel(s))
        check(HandwritingCandidates.forLanguage(listOf("?","？",".","。","…","你好"),true)==listOf("？","。","……"))
        check(HandwritingCandidates.forLanguage(listOf("?",",","!"),false)==listOf("?",",","!"))
        val prepared=CountDownLatch(1);ui {OpenHandwriting.prepare(ctx){prepared.countDown()}}
        check(prepared.await(30,TimeUnit.SECONDS)&&OpenHandwriting.ready && !OpenHandwriting.usingTemplate) {"Bundled neural model unavailable"}
        for((target,strokes) in traces) {
            val done=CountDownLatch(1);var out=emptyList<String>()
            ui {check(OpenHandwriting.recognize(strokes,{out=it;done.countDown()}))}
            check(done.await(20,TimeUnit.SECONDS))
            val shown=HandwritingCandidates.forLanguage(out,true)
            report("Bundled recognizer $target: raw=$out; shown=$shown")
            check(target in shown){"Model did not return $target"}
        }
        fun all(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {all(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::all)
        val candidates=KongyeIME::class.java.getDeclaredField("handCands").apply {isAccessible=true}
        var ime:KongyeIME?=null
        try {
            ui {prefs.edit().putBoolean(Prefs.ZH,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.VAULT,false)
                .putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.HAND_TONE,true).putBoolean(V3Prefs.STATS_ENABLED,false).commit()}
            i.context.startActivity(Intent().setClassName(ctx.packageName+".test","com.kongye.keyboard.TypingFormActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("show_keyboard",true).putExtra("bottom",true))
            SystemClock.sleep(1200);i.waitForIdleSync()
            waitFor("real keyboard"){ui {views().filterIsInstance<KeyboardView>().any {it.isShown&&!it.preview &&
                (it.listener as? KongyeIME)?.currentInputEditorInfo?.packageName==ctx.packageName+".test"}}}
            val live=ui {views().filterIsInstance<KeyboardView>().first {it.isShown&&!it.preview}.listener as KongyeIME};ime=live
            ui {live.onTool("handwrite")}
            waitFor("writing pad"){ui {views().filterIsInstance<HandwriteView>().any {it.isShown}}}
            fun pad()=views().filterIsInstance<HandwriteView>().first {it.isShown}
            fun write(strokes:List<List<FloatArray>>,square:Boolean=false)=ui {
                val writing=pad();val r=writing.writingBounds();var at=SystemClock.uptimeMillis()
                val side=minOf(r.width(),r.height())*.74f
                for(stroke in strokes) {
                    val down=at
                    val points=if(stroke.size==1)stroke+stroke else stroke
                    points.forEachIndexed {n,p->
                        val x=if(square)r.centerX()+(p[0]-50f)*side/100f else r.left+r.width()*(.2f+p[0]*.006f)
                        val y=if(square)r.centerY()+(p[1]-50f)*side/100f else r.top+r.height()*(.1f+p[1]*.007f)
                        val e=MotionEvent.obtain(down,at,if(n==0)MotionEvent.ACTION_DOWN else if(n==points.lastIndex)MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE,x,y,0)
                        try {writing.onTouchEvent(e)}finally{e.recycle()};at+=16
                    }
                }
                check(writing.inkStrokes().size==strokes.size)
            }
            @Suppress("UNCHECKED_CAST") fun found()=ui {(candidates.get(live) as List<String>).toList()}
            for((number,pair) in listOf(traces[0],traces[1],traces[4],traces[5],traces[6]).withIndex()) {
                val (target,strokes)=pair
                ui {
                    val writing=pad();writing.clear()
                    val r=writing.writingBounds()
                    if(number==1) {
                        val t=SystemClock.uptimeMillis();val d=ctx.resources.displayMetrics.density
                        for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                            val e=MotionEvent.obtain(t,t+16,action,r.left+20*d,r.top+20*d,0)
                            try{writing.onTouchEvent(e)}finally{e.recycle()}
                        }
                    }
                }
                if(number==1)waitFor("full-screen writing"){ui {pad().fullScreen}}
                write(strokes)
                waitFor("$target candidate"){target in found()}
                if(number==0)ui {live.onExpand()}
                val index=found().indexOf(target);check(index>=0)
                ui {live.onCandidate(index)}
                waitFor("committed $target"){ui {pad().empty && live.currentInputConnection?.getTextBeforeCursor(20,0)?.endsWith(target)==true}}
                report("${if(number==0)"Half-screen expanded" else "Full-screen"} recognized and committed $target once")
            }
            // Exercise the actual rendered item in both candidate bars, including
            // the delayed structural result. Do not commit by a stale list index.
            val drawn=CandidateBar::class.java.getDeclaredField("drawn").apply {isAccessible=true}
            val readings="àn / ǎn / ān / yīn / yǐn"
            val glyphs=android.graphics.Paint()
            fun visibleBar()=views().filterIsInstance<CandidateBar>().first {it.isShown && it.listener===live}
            fun drawnItem(bar:CandidateBar):Pair<Int,Float>? {
                val frame=drawn.get(bar) ?: return null
                fun field(name:String)=frame.javaClass.getDeclaredField(name).apply {isAccessible=true}.get(frame)
                @Suppress("UNCHECKED_CAST") val words=field("list") as List<CandItem>
                val index=words.indexOfFirst {it.w=="闇"}
                if(index !in 0..4 || index >= (field("count") as Int))return null
                check(words[index].py==readings) {"Missing pinyin in handwriting bar: ${words[index].py}"}
                check(words.none { it.py.isNullOrBlank() && !glyphs.hasGlyph(it.w) }) {"Unreadable candidate without pronunciation"}
                val d=ctx.resources.displayMetrics.density*bar.uiScale
                val x=(field("starts") as FloatArray)[index]+20*d-(field("scroll") as Float)
                check(x>0 && x<bar.width-44*d) {"闇 outside the visible bar"}
                return index+1 to x
            }
            fun testEditorText()=ui {
                check(live.currentInputEditorInfo?.packageName==ctx.packageName+".test")
                checkNotNull(live.currentInputConnection?.getTextBeforeCursor(32,0)).toString()
            }
            for((full,strokes) in listOf(true to HandwritingGateSamples.slantedAn,false to HandwritingGateSamples.an)) {
                val mode=if(full)"Full-screen" else "Half-screen"
                if(!full)ui {check(pad().performAccessibilityAction(AccessibilityNodeInfo.ACTION_COLLAPSE,null))}
                waitFor("$mode pad"){ui {pad().let {it.fullScreen==full && it.isLaidOut && !it.isLayoutRequested && it.empty}}}
                val before=testEditorText()
                write(strokes,square=true)
                waitFor("$mode 闇 in first five displayed candidates"){ui {drawnItem(visibleBar())!=null}}
                i.waitForIdleSync()
                if(!full) {
                    val folder=File(ctx.getExternalFilesDir(null),"handwriting-gate").apply {mkdirs()}
                    val image=checkNotNull(i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot())
                    try {File(folder,"preview.png").outputStream().use {check(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))}}
                    finally {image.recycle()}
                }
                val rank=ui {
                    val bar=visibleBar()
                    val (position,x)=checkNotNull(drawnItem(bar)) {"$mode 闇 disappeared before tap"}
                    val now=SystemClock.uptimeMillis()
                    for(action in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                        val e=MotionEvent.obtain(now,now,action,x,bar.height/2f,0)
                        try {check(bar.dispatchTouchEvent(e))}finally{e.recycle()}
                    }
                    position
                }
                waitFor("$mode 闇 committed once"){ui {pad().empty} && testEditorText()==before+"闇"}
                report("$mode 闇 candidate #$rank tapped and committed exactly once")
            }
            write(HandwritingGateSamples.an,square=true)
            waitFor("second half-screen lookup"){ui {drawnItem(visibleBar())!=null}}
            ui {live.onExpand()}
            waitFor("expanded polyphonic reading"){ui {
                val grid=views().filterIsInstance<CandFlowView>().firstOrNull {it.isShown && it.isLaidOut} ?: return@ui false
                val field=CandFlowView::class.java.getDeclaredField("hintLayouts").apply {isAccessible=true}
                val layouts=field.get(grid) as List<*>
                val hint=layouts.filterIsInstance<android.text.StaticLayout>().firstOrNull {it.text.toString()==readings} ?: return@ui false
                check((0 until hint.lineCount).none {hint.getEllipsisCount(it)>0}) {"Clipped reading"}
                true
            }}
            SystemClock.sleep(300)
            val expanded=checkNotNull(i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot())
            try {File(ctx.getExternalFilesDir(null),"handwriting-gate/expanded.png").outputStream().use {check(expanded.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))}}
            finally {expanded.recycle()}
            report("All five readings of 闇 visible before selection in both bars and expanded candidates")
            report("HANDWRITING PUNCTUATION PASSED: bundled model, Chinese/English presentation, half/full pad and real editor commit")
        } finally {
            ui {ime?.onKey(Key(Kind.ABC));val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()}
        }
    }
}
