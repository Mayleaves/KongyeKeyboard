package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Real View resize with a fully undone stroke: no editor, model or user input. */
object HandwritingResizeRegression {
    fun run(i:Instrumentation,token:String) {
        val ctx=i.targetContext;val rows=JSONArray();var failure=""
        val saved=Prefs.of(ctx).all.toMap()
        val user=File(ctx.filesDir,"user_lexicon.txt")
        val personal=user.takeIf {it.exists()}?.readBytes()
        try {
            var error:Throwable?=null
            i.runOnMainSync {try {
                val d=ctx.resources.displayMetrics.density
                for(full in listOf(false,true))for(allUndone in listOf(false,true)) {
                    val pad=HandwriteView(ctx,Skins.KONGYE,{},{}).apply {fullScreen=full}
                    fun size(w:Int,h:Int) {pad.measure(View.MeasureSpec.makeMeasureSpec((w*d).toInt(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec((h*d).toInt(),View.MeasureSpec.EXACTLY));pad.layout(0,0,pad.measuredWidth,pad.measuredHeight)}
                    size(380,700)
                    val r=pad.writingBounds();val at=SystemClock.uptimeMillis()
                    for((action,point) in listOf(MotionEvent.ACTION_DOWN to (r.centerX() to r.bottom-90*d),MotionEvent.ACTION_MOVE to (r.centerX()+15*d to r.bottom-60*d),MotionEvent.ACTION_UP to (r.centerX()+30*d to r.bottom-30*d))) {
                        val event=MotionEvent.obtain(at,at,action,point.first,point.second,0)
                        try{check(pad.onTouchEvent(event))}finally{event.recycle()}
                    }
                    check(pad.canUndo&&pad.inkStrokes().size==1)
                    if(allUndone){pad.undoStroke();check(pad.empty&&pad.canRedo)}
                    size(700,260)
                    if(allUndone)pad.redoStroke()
                    val bounds=pad.writingBounds();val points=pad.inkStrokes().flatten()
                    val fits=points.all {it[0] in 0f..bounds.width()&&it[1] in 0f..bounds.height()}
                    rows.put(JSONObject().put("fullScreen",full).put("allUndoneBeforeResize",allUndone)
                        .put("padHeight",bounds.height()).put("maximumInkY",points.maxOf {it[1]}).put("passed",fits))
                    check(fits){"Redo stroke remains outside resized writing region: full=$full undone=$allUndone"}
                    size(380,700);check(pad.inkStrokes().flatten().all {it[1] in 0f..pad.writingBounds().height()})
                    pad.clear()
                }
            }catch(t:Throwable){error=t}}
            error?.let {throw it}
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message}
        File(ctx.getExternalFilesDir(null),"handwriting-resize/results.json").apply {parentFile?.mkdirs()}.writeText(JSONObject()
            .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
            .put("passed",failure.isEmpty()&&rows.length()==4).put("error",failure).put("cases",rows)
            .put("settingsPreserved",Prefs.of(ctx).all==saved).put("personalDataPreserved",personal.contentEquals(user.takeIf {it.exists()}?.readBytes())).toString(2))
        check(failure.isEmpty()&&rows.length()==4&&Prefs.of(ctx).all==saved&&personal.contentEquals(user.takeIf {it.exists()}?.readBytes())){failure}
        i.sendStatus(0,Bundle().apply {putString("stream","HANDWRITING RESIZE PASSED: visible and undone ink within resized half/full pads\n")})
    }
}
