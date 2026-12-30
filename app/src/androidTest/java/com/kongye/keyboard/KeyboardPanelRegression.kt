package com.kongye.keyboard

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import java.io.File

object KeyboardPanelRegression {
    private fun checkPinyinBubble(ctx:Context, folder:File) {
        val d=ctx.resources.displayMetrics.density
        val w=(330*d).toInt()
        val tab=PinyinTab(ctx) {}.apply {set("ni'ha'ha'ha'h",-1)}
        val bar=CandidateBar(ctx).apply {
            showCandidates(listOf(CandItem("你哈哈哈哈"),CandItem("里哈哈哈哈"),CandItem("你哈")),false)
        }
        for(v in listOf(tab,bar)) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),0)
            v.layout(0,0,v.measuredWidth,v.measuredHeight)
        }
        val gap=(8*d).toInt()
        val image=Bitmap.createBitmap(2*w+gap,gap+tab.height+bar.height,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(image)
        for(theme in listOf(Skins.KONGYE,Skins.SKY,Skins.KONGYE_NIGHT)) {
            tab.skin=theme
            bar.skin=theme
            bar.setBackgroundColor(theme.kbBg)
            image.eraseColor(Color.WHITE)
            val oldColor=if(theme.dark) theme.popBg else Color.WHITE
            // Compare the previous fill with the live theme on the same app background.
            for(left in listOf(0,w+gap)) {
                canvas.save()
                canvas.clipRect(left,0,left+w,image.height)
                canvas.drawColor(if(theme.dark) 0xff262626.toInt() else 0xffdfdfdf.toInt())
                tab.bubbleColor=if(left==0) Color.argb(222,Color.red(oldColor),Color.green(oldColor),Color.blue(oldColor)) else null
                canvas.translate(left.toFloat(),gap.toFloat())
                canvas.save();canvas.translate(gap.toFloat(),0f);tab.draw(canvas);canvas.restore()
                canvas.translate(0f,tab.height.toFloat());bar.draw(canvas)
                canvas.restore()
            }
            val x=gap+tab.width/2
            val y=gap+(7*d).toInt()
            val before=image.getPixel(x,y)
            val after=image.getPixel(w+gap+x,y)
            check(if(theme.dark) before==after else Color.red(after)<Color.red(before)) {"Unexpected bubble fill for ${theme.id}"}
            File(folder,"pinyin-${theme.id}.png").outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
        }
        image.recycle()
    }

    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext
        val a=i.startActivitySync(Intent(ctx,SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val d=ctx.resources.displayMetrics.density
        val chosen=mutableListOf<String>()
        val recent=listOf("(o゜▽゜)o☆","😀","👨‍👩‍👧‍👦","(╯°□°）╯︵ ┻━┻","👍🏽","_(:з」∠)_")
        val folder=File(ctx.getExternalFilesDir(null),"keyboard-panels").apply {mkdirs()}
        val cellsField=CellGridView::class.java.getDeclaredField("cells").apply {isAccessible=true}
        fun ui(block:()->Unit) {
            var failure:Throwable?=null
            i.runOnMainSync {try{block()}catch(t:Throwable){failure=t}}
            failure?.let {throw it}
        }
        fun screenshot(v:View,name:String) {
            val b=Bitmap.createBitmap(v.width,v.height,Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b));File(folder,"$name.png").outputStream().use {b.compress(Bitmap.CompressFormat.PNG,100,it)};b.recycle()
        }
        ui {
            LeafKeyRegression.run(a,folder,token)
            checkPinyinBubble(a,folder)
            check(EmojiData.isKaomoji(recent[0])&&!EmojiData.isKaomoji(recent[2])&&!EmojiData.isKaomoji(recent[4]))
            for(width in listOf(240,360,720)) {
                val grid=CellGridView(a).apply {columns=8;textSize=26f;adaptiveText=true;items=recent;onPick={chosen.add(recent[it])}}
                val w=(width*d).toInt()
                grid.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
                grid.layout(0,0,w,grid.measuredHeight)
                @Suppress("UNCHECKED_CAST") val cells=cellsField.get(grid) as List<RectF>
                check(cells.size==recent.size&&cells.all {it.left>=0&&it.right<=w&&it.width()>0})
                for(x in cells.indices)for(y in 0 until x)check(!RectF.intersects(cells[x],cells[y]))
                chosen.clear()
                for(cell in cells) {
                    val now=SystemClock.uptimeMillis()
                    for(action in intArrayOf(0,1))MotionEvent.obtain(now,now,action,cell.centerX(),cell.centerY(),0).let {grid.onTouchEvent(it);it.recycle()}
                }
                check(chosen==recent) {"Spanning cells changed selection: $chosen"}
                screenshot(grid,"recent-$width")
            }
            val bar=CandidateBar(a).apply {skin=Skins.KONGYE;showTools(listOf("more","emoji","float","edit"),"emoji")}
            val w=(360*d).toInt();val h=(44*d).toInt()
            bar.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));bar.layout(0,0,w,h)
            fun bitmap():Bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).also {bar.draw(Canvas(it))}
            val x=(6*d+(w-12*d)/4*2.5f+16*d).toInt();val y=(h/2+10*d).toInt()
            val before=bitmap();bar.floatingToolActive=true;val after=bitmap()
            check(before.getPixel(x,y)!=after.getPixel(x,y)) {"Floating selection has no background"}
            bar.showTools(listOf("more","emoji","float","edit"),null)
            val idle=bitmap();check(idle.getPixel(x,y)==after.getPixel(x,y)) {"Floating highlight disappeared with no panel"}
            before.recycle();after.recycle();idle.recycle()
            val root=LinearLayout(a).apply {
                orientation=LinearLayout.VERTICAL;setBackgroundColor(Skins.KONGYE.kbBg)
                addView(bar,LinearLayout.LayoutParams(-1,h))
                addView(EmojiPanel(a,Skins.KONGYE,recent,emptyList(),0,{},{},{},onDel={}),LinearLayout.LayoutParams(-1,(270*d).toInt()))
            }
            a.setContentView(root)
        }
        i.waitForIdleSync();SystemClock.sleep(250)
        ui {screenshot(a.window.decorView,"recent-panel")}
        a.finish()
        i.sendStatus(0,Bundle().apply {putString("stream","KEYBOARD PANELS PASSED: mixed recent emoji/kaomoji at 240/360/720dp; cells do not overlap; taps select original strings; floating button keeps selected background\n")})
    }
}
