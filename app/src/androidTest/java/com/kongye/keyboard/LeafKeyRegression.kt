package com.kongye.keyboard

import android.app.Activity
import android.graphics.*
import android.os.SystemClock
import android.view.*
import android.widget.*
import java.io.File
import org.json.JSONObject

/** Offscreen production views, no editor, clipboard or learning. */
object LeafKeyRegression {
    fun run(a:Activity,folder:File,token:String) {
        val d=a.resources.displayMetrics.density
        var checks=0
        fun tree(v:View):List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))} else emptyList()
        fun layout(v:View,w:Int,h:Int) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY))
            v.layout(0,0,w,h)
        }
        fun image(v:View):Bitmap=Bitmap.createBitmap(v.width,v.height,Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.MAGENTA);v.draw(Canvas(it))
        }
        fun save(v:View,name:String) {val b=image(v);File(folder,name+".png").outputStream().use {b.compress(Bitmap.CompressFormat.PNG,100,it)};b.recycle()}
        fun contour(v:View,r:RectF,color:Int,leaf:Boolean) {
            val b=image(v)
            val x=(r.left+2*d).toInt();val y=(r.top+2*d).toInt()
            check(b.getPixel(x,y)!=color) {"Large top left corner lost"}
            val right=(r.right-2*d).toInt()
            check((b.getPixel(right,y)==color)==leaf) {"Top right does not follow skin"}
            b.recycle();checks++
        }
        for(s in listOf(Skins.KONGYE,Skins.KONGYE_NIGHT,Skins.SKY))for(width in listOf(240,360,720)) {
            val w=(width*d).toInt()
            val board=SymbolBoard(a,s,{listOf("常用","最近","中","英").map {it to Layouts.SYMBOLS.first().second}},0,{}, {},{},{},{})
            board.setBackgroundColor(s.kbBg)
            layout(board,w,(250*d).toInt())
            val grid=tree(board).filterIsInstance<ScrollView>().first().getChildAt(0)
            val cell=RectF(5*d,5*d,(grid.width-10*d-30*d)/7+5*d,49*d)
            contour(grid,cell,s.keyBg,s.leafCorners)
            val now=SystemClock.uptimeMillis()
            fun event(v:View,action:Int,x:Float,y:Float) {val e=MotionEvent.obtain(now,now,action,x,y,0);v.onTouchEvent(e);e.recycle()}
            event(grid,0,cell.centerX(),cell.centerY())
            contour(grid,cell,s.keyDown,s.leafCorners)
            event(grid,3,cell.centerX(),cell.centerY())
            val bottom=board.getChildAt(1) as LinearLayout
            check((bottom.getChildAt(0) as TextView).typeface.weight==500) {"123 should use medium weight"}
            checks++
            contour(bottom.getChildAt(0),RectF(0f,0f,bottom.getChildAt(0).width.toFloat(),bottom.getChildAt(0).height.toFloat()),s.modBg,s.leafCorners)
            val scroller=bottom.getChildAt(2)
            val labels=(scroller as HorizontalScrollView).getChildAt(0) as LinearLayout
            check((0 until labels.childCount).all {(labels.getChildAt(it) as TextView).typeface.weight==500})
            checks++
            val layers=scroller.background as? android.graphics.drawable.LayerDrawable
            val bg=(layers?.getDrawable(1) ?: scroller.background) as android.graphics.drawable.GradientDrawable
            val expected=if(s.leafCorners)4*d else s.radius*d
            check(bg.cornerRadii!![2]==expected);checks++
            val bottomImage=image(bottom)
            for(index in 0 until bottom.childCount) {
                val view=bottom.getChildAt(index)
                val x=(view.left+view.width/2)
                val y=view.bottom-1
                val expectedShadow=if(s.keyShadow==0) s.modBg else s.keyShadow
                check(bottomImage.getPixel(x,y)==expectedShadow) {"Missing bottom shadow at "+index}
                checks++
            }
            bottomImage.recycle()
            save(board,"symbols-"+s.id+"-"+width)
            val kb=KeyboardView(a)
            val source=Layouts.numpad()
            kb.setup(s,source,listOf("%","+","-","/","="))
            layout(kb,w,kb.desiredHeight())
            val field=KeyboardView::class.java.getDeclaredField("sideRect").apply {isAccessible=true}
            val side=field.get(kb) as RectF
            contour(kb,side,s.keyBg,s.leafCorners)
            val sideImage=image(kb)
            val rowField=KeyboardView::class.java.getDeclaredField("rows").apply {isAccessible=true}
            @Suppress("UNCHECKED_CAST") val laidRows=rowField.get(kb) as List<Row>
            val digit=laidRows[2].keys.first().rect
            val sampleY=(side.bottom+d/2).toInt()
            val actualSide=sideImage.getPixel(side.centerX().toInt(),sampleY)
            val actualDigit=sideImage.getPixel(digit.centerX().toInt(),(digit.bottom+d/2).toInt())
            check(actualSide==actualDigit) {"Side column shadow differs from number key"}
            sideImage.recycle();checks++

            event(kb,0,side.centerX(),side.top+4*d)
            // Press must stay inside the same contour.
            val b=image(kb)
            check(b.getPixel((side.left+d).toInt(),(side.top+d).toInt())==s.kbBg)
            b.recycle();checks++
            event(kb,3,side.centerX(),side.top+4*d)
            save(kb,"numbers-"+s.id+"-"+width)
            kb.setup(s,Layouts.letters(true))
            layout(kb,w,kb.desiredHeight())
            save(kb,"letters-"+s.id+"-"+width)
        }
        File(folder,"leaf-checks.json").writeText(JSONObject().put("runToken",token).put("appVersion",a.packageManager.getPackageInfo(a.packageName,0).versionName).put("complete",true).put("checks",checks).put("passed",true)
            .put("widthsDp",org.json.JSONArray(listOf(240,360,720))).put("skins",3).toString(2))
    }
}
