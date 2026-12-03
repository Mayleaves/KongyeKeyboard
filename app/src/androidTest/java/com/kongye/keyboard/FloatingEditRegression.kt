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
                val labels=mapOf("撤销" to "undo","重做" to "redo","段首" to "home","段尾" to "end","剪切" to "cut","复制" to "copy","粘贴" to "paste","删除" to "del","全选" to "all","换行" to "enter")
                val failures=mutableListOf<String>()
                var sizes=0;var hits=0
                for(orientation in listOf(Configuration.ORIENTATION_PORTRAIT,Configuration.ORIENTATION_LANDSCAPE)) {
                val ctx=i.targetContext.createConfigurationContext(Configuration(i.targetContext.resources.configuration).apply {this.orientation=orientation})
                val d=ctx.resources.displayMetrics.density
                for(w in listOf(240,280,320,392,600,900))for(h in listOf(110,128,180,240)) {
                    sizes++
                    val actions=mutableListOf<String>();val points=mutableMapOf<String,PointF>()
                    val boxes=mutableMapOf<String,RectF>();val labelBoxes=mutableMapOf<String,RectF>();var disk=RectF()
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
                                points[id]=PointF(x,y+(p.fontMetrics.ascent+p.fontMetrics.descent)/2)
                                boxes[id]=RectF(tile)
                                labelBoxes[id]=RectF(x-half,y+p.fontMetrics.ascent,x+half,y+p.fontMetrics.descent)
                            }
                            super.drawText(s,x,y,p)
                        }
                        override fun drawCircle(x:Float,y:Float,r:Float,p:Paint) {
                            if(p.color==Skins.KONGYE.keyBg)disk.set(x-r,y-r,x+r,y+r)
                            super.drawCircle(x,y,r,p)
                        }
                    }
                    view.measure(View.MeasureSpec.makeMeasureSpec(bitmap.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(bitmap.height,View.MeasureSpec.EXACTLY));view.layout(0,0,bitmap.width,bitmap.height);canvas.drawColor(Skins.KONGYE.kbBg);view.draw(canvas)
                    check(boxes.size==10) {"$w x $h missing labels"}
                    val cx=disk.centerX();val cy=disk.centerY();val radius=disk.width()/2
                    val left=listOf("undo","redo","cut").map {boxes.getValue(it)}
                    val right=listOf("del","all","enter").map {boxes.getValue(it)}
                    for(column in listOf(left,right)) {
                        check(column.all {kotlin.math.abs(it.centerX()-column.first().centerX())<1})
                        check((0 until column.lastIndex).all {column[it].bottom<column[it+1].top})
                    }
                    for(pair in listOf(listOf("home","end"),listOf("copy","paste"))) {
                        val l=boxes.getValue(pair[0]);val r=boxes.getValue(pair[1])
                        check(l.left>left[0].right && r.right<right[0].left && kotlin.math.abs(l.top-r.top)<1)
                    }
                    check(boxes.getValue("home").bottom<cy && boxes.getValue("copy").top>cy)
                    check(disk.width()<=bitmap.width*.50f && disk.height()<=bitmap.height*.90f) {"Direction disk too large"}
                    val rects=boxes.values.toList()
                    for(index in rects.indices) {
                        val r=rects[index]
                        check(r.left>=0 && r.top>=0 && r.right<=bitmap.width+1 && r.bottom<=bitmap.height+1)
                        for(other in index+1 until rects.size)check(!RectF.intersects(r,rects[other])) {"Action buttons overlap"}
                    }
                    for((id,r) in labelBoxes) {
                        val nearX=cx.coerceIn(r.left,r.right);val nearY=cy.coerceIn(r.top,r.bottom)
                        check(kotlin.math.hypot(cx-nearX,cy-nearY)>=radius+8*d-1) {"$w x $h disk gutter covers $id text"}
                    }
                    fun tap(id:String?,p:PointF) {
                        val count=actions.size
                        val now=SystemClock.uptimeMillis()
                        for(a in intArrayOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)){val e=MotionEvent.obtain(now,now,a,p.x,p.y,0);try{view.onTouchEvent(e)}finally{e.recycle()}}
                        if(if(id==null)actions.size!=count else actions.size!=count+1 || actions.lastOrNull()!=id)failures.add("$w x $h: $id hit ${actions.lastOrNull()}")
                        hits++
                    }
                    fun at(p:PointF,id:String):String? {
                        val dx=p.x-cx;val dy=p.y-cy;val dist=kotlin.math.hypot(dx,dy)
                        if(dist<radius*.32f)return "select"
                        if(dist<=radius)return if(kotlin.math.abs(dx)>kotlin.math.abs(dy)) {if(dx>0)"right" else "left"}else {if(dy>0)"down" else "up"}
                        return if(dist<radius+8*d)null else id
                    }
                    // The cutout is not an active part of the button. Test its
                    // visible corners, label and the empty curved gutter.
                    for((id,r) in boxes) {
                        tap(id,points.getValue(id))
                        val inset=minOf(2*d,r.width()/4,r.height()/4)
                        for(x in listOf(r.left+inset,r.right-inset))for(y in listOf(r.top+inset,r.bottom-inset)) {val p=PointF(x,y);tap(at(p,id),p)}
                    }
                    for(xSign in listOf(-1,1))for(ySign in listOf(-1,1)) {
                        val offset=(radius+4*d)/kotlin.math.sqrt(2f)
                        val p=PointF(cx+xSign*offset,cy+ySign*offset)
                        if(boxes.values.any {it.contains(p.x,p.y)}) {
                            tap(null,p)
                            check(bitmap.getPixel(p.x.toInt(),p.y.toInt())==Skins.KONGYE.kbBg) {"Curved gutter was not cut out"}
                        }
                    }
                    val a=radius*.68f
                    tap("select",PointF(cx,cy));tap("left",PointF(cx-a,cy));tap("right",PointF(cx+a,cy))
                    tap("up",PointF(cx,cy-a));tap("down",PointF(cx,cy+a))
                    if(w==392 && h==if(orientation==Configuration.ORIENTATION_PORTRAIT)240 else 128) {
                        val folder=java.io.File(ctx.getExternalFilesDir(null),"floating-edit").apply {mkdirs()}
                        folder.resolve("layout-$orientation.png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
                    }
                    check(boxes.size==10) {"$w x $h missing action labels: ${boxes.keys}"};bitmap.recycle()
                }
                }
                check(failures.isEmpty()){failures.joinToString("\n")}
                i.sendStatus(0,Bundle().apply {putString("stream","FLOATING EDIT PASSED: $sizes sizes, visible labels, curved gutters, unified order and $hits label/corner/gutter action hits\n")})
            } catch(t:Throwable){error=t}
        }
        error?.let {throw it}
    }
}
