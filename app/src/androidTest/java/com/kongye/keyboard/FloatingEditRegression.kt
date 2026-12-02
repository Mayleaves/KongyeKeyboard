package com.kongye.keyboard

import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.*
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

object FloatingEditRegression {
    fun run(i:Instrumentation) {
        var error:Throwable?=null
        i.runOnMainSync {
            try {
                val ctx=i.targetContext.createConfigurationContext(Configuration(i.targetContext.resources.configuration).apply {orientation=Configuration.ORIENTATION_LANDSCAPE})
                val d=ctx.resources.displayMetrics.density
                val labels=mapOf("撤销" to "undo","重做" to "redo","段首" to "home","段尾" to "end","剪切" to "cut","复制" to "copy","粘贴" to "paste","删除" to "del","全选" to "all","换行" to "enter")
                val failures=mutableListOf<String>()
                for(w in listOf(240,280,320,392,900))for(h in listOf(110,128)) {
                    val actions=mutableListOf<String>();val points=mutableMapOf<String,PointF>()
                    val view=EditPanelView(ctx,Skins.KONGYE,false){actions.add(it)}
                    val bitmap=Bitmap.createBitmap((w*d).toInt(),(h*d).toInt(),Bitmap.Config.ARGB_8888)
                    var tile=RectF()
                    val canvas=object:Canvas(bitmap) {
                        override fun drawRoundRect(r:RectF,rx:Float,ry:Float,p:Paint) {
                            if(p.color==Skins.KONGYE.keyBg || p.color==Skins.KONGYE.modBg)tile=RectF(r)
                            super.drawRoundRect(r,rx,ry,p)
                        }
                        override fun drawText(s:String,x:Float,y:Float,p:Paint) {
                            labels[s]?.let {id->
                                val half=p.measureText(s)/2
                                if(x-half<tile.left || x+half>tile.right || y+p.fontMetrics.ascent<tile.top || y+p.fontMetrics.descent>tile.bottom)
                                    failures.add("$w x $h: $s outside own tile $tile")
                                points[id]=PointF(tile.centerX(),tile.centerY())
                            }
                            super.drawText(s,x,y,p)
                        }
                    }
                    view.measure(View.MeasureSpec.makeMeasureSpec(bitmap.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(bitmap.height,View.MeasureSpec.EXACTLY));view.layout(0,0,bitmap.width,bitmap.height);view.draw(canvas)
                    for((id,p) in points) {
                        val now=SystemClock.uptimeMillis()
                        for(a in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){val e=MotionEvent.obtain(now,now,a,p.x,p.y,0);try{view.onTouchEvent(e)}finally{e.recycle()}}
                        if(actions.lastOrNull()!=id)failures.add("$w x $h: $id hit ${actions.lastOrNull()}")
                    }
                    check(points.size==10);bitmap.recycle()
                }
                check(failures.isEmpty()){failures.joinToString("\n")}
            } catch(t:Throwable){error=t}
        }
        error?.let {throw it}
        i.sendStatus(0,Bundle().apply {putString("stream","FLOATING EDIT PASSED: 10 sizes, 100 labels inside their tiles and 100 matching action hits\n")})
    }
}
