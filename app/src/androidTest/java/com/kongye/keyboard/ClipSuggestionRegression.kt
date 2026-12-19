package com.kongye.keyboard

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import java.io.File

object ClipSuggestionRegression {
    fun run(i:Instrumentation) {
        check(android.os.Build.HARDWARE=="ranchu")
        val ctx=i.targetContext
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        auto.serviceInfo=auto.serviceInfo.apply {flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS}
        @Suppress("UNCHECKED_CAST") fun <T> ui(block:()->T):T {var result:Any?=null;var error:Throwable?=null;i.runOnMainSync{try{result=block()}catch(t:Throwable){error=t}};error?.let {throw it};return result as T}
        val d=ctx.resources.displayMetrics.density
        val short="5d4f"
        val long="里面的一些离线模型，词库之类的，软件设置和自定义按键都可以备份。".repeat(8)
        ui {
            for(scale in listOf(.85f,1f,1.1f,1.15f,1.3f))for(widthDp in listOf(240,280,392,700)) {
                val bar=CandidateBar(ctx).apply {uiScale=scale}
                bar.measure(View.MeasureSpec.makeMeasureSpec((widthDp*d).toInt(),View.MeasureSpec.EXACTLY),0)
                bar.layout(0,0,bar.measuredWidth,bar.measuredHeight)
                fun span(value:String):IntRange {
                    bar.showClipSuggestion(value)
                    val image=Bitmap.createBitmap(bar.width,bar.height,Bitmap.Config.ARGB_8888)
                    val drawn=ArrayList<String>()
                    val canvas=object:Canvas(image) {
                        override fun drawText(text:String,x:Float,y:Float,paint:Paint) {drawn.add(text);super.drawText(text,x,y,paint)}
                    }
                    canvas.drawColor(bar.skin.kbBg);bar.draw(canvas)
                    if(value.length<=8)check(value in drawn) {"Short clipboard truncated: '$value' -> $drawn at width=$widthDp scale=$scale"}
                    else check(drawn.any {it.endsWith("…")}) {"Long clipboard preview must remain bounded"}
                    val xs=((44*d*scale).toInt() until image.width-(40*d*scale).toInt()).filter {
                        image.getPixel(it,image.height/2)!=bar.skin.kbBg
                    }
                    check(xs.isNotEmpty());val range=xs.first()..xs.last();image.recycle()
                    check(kotlin.math.abs(range.first+range.last-bar.width)<=3) {"Clipboard pill is not centered"}
                    check(range.first>44*d*scale&&range.last<bar.width-40*d*scale) {"Clipboard pill overlaps actions"}
                    return range
                }
                check(span(short).count()<span(long).count()) {"Short clipboard pill did not shrink"}
                if(widthDp>=280)for(value in listOf("5d8a2b","123456","a1b2c3d4","你好","复制成功"))span(value)
            }
        }
        val pictures=File(ctx.getExternalFilesDir(null),"clip-suggestion-pictures").apply {mkdirs()}
        ui {
            for(theme in listOf(Skins.KONGYE,Skins.KONGYE_NIGHT,Skins.SKY,Skins.DUSK)) {
                val bar=CandidateBar(ctx).apply {
                    skin=theme
                    showClipSuggestion("周末一起去公园散步，记得带上相机。")
                }
                val board=KeyboardView(ctx).apply {zh=true;setup(theme,Layouts.letters(true,ctx),null)}
                val bottom=BottomStrip(ctx,{},{}).apply {skin=theme}
                val width=(392*d).toInt()
                val parts=listOf<View>(bar,board,bottom)
                for(view in parts) {
                    view.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),0)
                    view.layout(0,0,width,view.measuredHeight)
                }
                val image=Bitmap.createBitmap(width,parts.sumOf {it.height},Bitmap.Config.ARGB_8888)
                val canvas=Canvas(image)
                canvas.drawColor(theme.kbBg)
                for(view in parts){view.draw(canvas);canvas.translate(0f,view.height.toFloat())}
                fun hasTint(cx:Float,cy:Int):Boolean {
                    val radius=(10*d).toInt()
                    return (cy-radius..cy+radius).any {y->
                        (cx.toInt()-radius..cx.toInt()+radius).any {x->image.getPixel(x,y)==theme.barFg}
                    }
                }
                val y=bar.height/2
                val bottomY=image.height-bottom.height/2
                check(hasTint(22*d,y) && hasTint(width-20*d,y) &&
                    hasTint(30*d,bottomY) && hasTint(width-30*d,bottomY)) {"Corner tint: ${theme.id}"}
                val sample=(55*d).toInt()
                val idle=image.getPixel(sample,y)
                fun red(color:Int)=android.graphics.Color.red(color)
                check(if(theme.dark)red(idle)>red(theme.kbBg) else red(idle)<red(theme.kbBg))
                File(pictures,"preview-${theme.id}.png").outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
                val down=SystemClock.uptimeMillis()
                for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_CANCEL)){
                    val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,width/2f,y.toFloat(),0)
                    try {bar.onTouchEvent(e)} finally {e.recycle()}
                    val c=Canvas(image)
                    c.drawColor(theme.kbBg)
                    bar.draw(c)
                    val color=image.getPixel(sample,y)
                    if(action==MotionEvent.ACTION_CANCEL)check(color==idle)
                    else check(if(theme.dark)red(color)>red(idle) else red(color)<red(idle))
                }
                image.recycle()
            }
        }
        fun descendants(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {descendants(v.getChildAt(it))} else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap {descendants(it)}
        android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand("am start -W -f 0x10008000 -n com.kongye.keyboard/.SettingsActivity")).use {it.readBytes()}
        SystemClock.sleep(1600)
        fun nodes(n:android.view.accessibility.AccessibilityNodeInfo?):List<android.view.accessibility.AccessibilityNodeInfo> = if(n==null)emptyList()else listOf(n)+(0 until n.childCount).flatMap {nodes(n.getChild(it))}
        var show:android.view.accessibility.AccessibilityNodeInfo?=null
        val showEnd=SystemClock.uptimeMillis()+30000
        while(show==null&&SystemClock.uptimeMillis()<showEnd){auto.clearCache();show=(auto.windows.flatMap {nodes(it.root)}+nodes(auto.rootInActiveWindow)).firstOrNull {it.text?.toString()=="显示键盘"};if(show==null)SystemClock.sleep(100)}
        val button=android.graphics.Rect();checkNotNull(show) {"Settings keyboard preview button did not appear"}.getBoundsInScreen(button)
        val down=SystemClock.uptimeMillis()
        for(action in intArrayOf(0,1)){val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,button.exactCenterX(),button.exactCenterY(),0);event.source=android.view.InputDevice.SOURCE_TOUCHSCREEN;try{check(auto.injectInputEvent(event,true)) {"Unable to touch preview button"}}finally{event.recycle()}}
        var bar:CandidateBar?=null
        val end=SystemClock.uptimeMillis()+20000
        while(SystemClock.uptimeMillis()<end&&bar==null){bar=ui {views().filterIsInstance<CandidateBar>().firstOrNull {it.isShown&&it.listener is KongyeIME}};SystemClock.sleep(100)}
        val live=checkNotNull(bar)
        val original=ui {live.listener}
        val events=java.util.Collections.synchronizedList(ArrayList<String>())
        val stub=object:CandidateBar.Listener {
            override fun onCandidate(index:Int){};override fun onAssoc(index:Int){};override fun onTool(id:String){};override fun onExpand(){};override fun onDismissAssoc(){}
            override fun onClipPaste(){events.add("paste")};override fun onClipSplit(){events.add("split")};override fun onClipDismiss(){events.add("close")}
        }
        fun tap(x:Float) {
            val pos=IntArray(2);val y=ui {live.getLocationOnScreen(pos);live.height/2f}
            val start=SystemClock.uptimeMillis()
            for(action in intArrayOf(0,1)){val event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,pos[0]+x,pos[1]+y,0);event.source=android.view.InputDevice.SOURCE_TOUCHSCREEN;try{check(auto.injectInputEvent(event,true))}finally{event.recycle()}}
            SystemClock.sleep(100)
        }
        fun capture(name:String)=ui {
            val b=Bitmap.createBitmap(live.width,live.height,Bitmap.Config.ARGB_8888)
            val c=Canvas(b)
            c.drawColor(live.skin.kbBg)
            live.draw(c)
            File(pictures,name+".png").outputStream().use {b.compress(Bitmap.CompressFormat.PNG,100,it)}
            b.recycle()
        }
        try {
            ui {live.listener=stub;live.showClipSuggestion(short)}
            capture("short")
            tap(22*d);check(events.toList()==listOf("split")) {"Left touch: "+events}
            tap(live.width/2f);check(events.lastOrNull()=="paste") {"Center touch: "+events}
            tap(live.width-20*d);check(events.lastOrNull()=="close") {"Right touch: "+events}
            val count=events.size;tap(65*d);check(events.size==count) {"Blank margin pasted content"}
            ui {live.showClipSuggestion(long)}
            capture("long")
            tap(live.width/2f);check(events.lastOrNull()=="paste") {"Center touch: "+events}
        } finally {ui {live.listener=original;live.showTools(Prefs.tools(ctx))}}
        auto.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        i.sendStatus(0,Bundle().apply {putString("stream","CLIP SUGGESTION PASSED: short text drawn in full across narrow/wide and scaled layouts; long text bounded; left split, center paste, right close callbacks; blank margins inert; four theme previews and isolated bar renders.\n")})
    }
}
