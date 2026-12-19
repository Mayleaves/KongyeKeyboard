package com.kongye.keyboard

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Draw only an isolated production view. No screenshot of the system or editor. */
object SplitGapRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        val emulator=Build.MODEL.startsWith("sdk_")
        check(emulator || authorized)
        val ctx=i.targetContext
        val prefs=Prefs.of(ctx).all.toMap()
        val folder=File(ctx.getExternalFilesDir(null),"split-gap").apply {mkdirs()}
        val cases=JSONArray()
        val field=KeyboardView::class.java.getDeclaredField("rows").apply {isAccessible=true}
        var failure:Throwable?=null
        i.runOnMainSync {
            try {
                val density=ctx.resources.displayMetrics.density
                if(emulator) {
                    fun example(view:View,name:String,dp:Int,h:Int) {
                        val w=(dp*density).toInt()
                        val height=(h*density).toInt()
                        view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
                        view.layout(0,0,w,height)
                        val image=Bitmap.createBitmap(w,height,Bitmap.Config.ARGB_8888)
                        view.draw(Canvas(image))
                        File(folder,"$name.png").outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
                        image.recycle()
                    }
                    example(SettingExampleView(ctx).apply {
                        submit(V3Prefs.FILL_GAPS,"铺满键盘空白区域",true,false,"开启","关闭")
                    },"compare",390,110)
                    example(SettingExampleView(ctx).apply {
                        choiceOnly=true
                        submit(Prefs.FLOAT,"形态",KeyboardForm.NORMAL,KeyboardForm.SPLIT,"正常","分体")
                    },"form",148,90)
                    example(KeyboardAdjustmentPreview(ctx).apply {
                        configure(Skins.KONGYE,"26",1f,0,0,0,72f,1f,true,false,1f)
                    },"adjust",390,320)
                }
                for(layout in listOf("26","en","14","normal","9"))
                for(dp in listOf(680,320,900))for(fill in listOf(false,true)) {
                    val split=layout!="normal" && layout!="9"
                    val width=(dp*density).toInt()
                    val requested=when(dp){320->220f;900->24f;else->72f}
                    val gap=minOf(requested*density,.35f*width)
                    val board=KeyboardView(ctx).apply {
                        zh=layout!="en";splitLayout=split;fillGaps=fill;splitGap=requested
                        splitSize=if(dp==900).7f else 1f
                        letterLong=2;longMs=10000
                    }
                    val received=ArrayList<Key>()
                    board.listener=object:KeyboardView.Listener {
                        override fun onKey(key:Key){received.add(key)}
                        override fun onPress(key:Key){}
                        override fun onLongKey(key:Key){}
                        override fun onSwipeDel(down:Boolean){}
                        override fun onCursorMove(dx:Int,dy:Int){}
                    }
                    fun setup()=board.setup(Skins.KONGYE,when(layout){
                        "14"->Layouts.splitFourteen(ctx)
                        "9"->Layouts.nine()
                        else->Layouts.letters(board.zh,ctx)
                    },if(layout=="9")Layouts.NINE_SIDE else null)
                    setup()
                    board.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),0)
                    board.layout(0,0,width,board.measuredHeight)
                    @Suppress("UNCHECKED_CAST")
                    fun rows()=field.get(board) as List<Row>
                    val rows=rows()
                    val keys=rows.flatMap {it.keys}
                    val image=Bitmap.createBitmap(width,board.height,Bitmap.Config.ARGB_8888)
                    board.draw(Canvas(image))
                    val l=(width-gap)/2;val r=width-l
                    val crossing=keys.count {it.rect.right>l+.5f && it.rect.left<r-.5f}
                    val centerPainted=(0 until board.height).count {Color.alpha(image.getPixel(width/2,it))>0}
                    val clear=if(!fill && split)(l.toInt()+2 until r.toInt()-1).all {x->
                        (0 until image.height).all {y->Color.alpha(image.getPixel(x,y))==0}
                    }else centerPainted==board.height
                    if(emulator && layout=="26" && dp==680) {
                        File(folder,if(fill)"on.png" else "off.png").outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
                    }
                    image.recycle()
                    fun event(x:Float,y:Float,action:Int) {
                        val now=SystemClock.uptimeMillis()
                        val e=MotionEvent.obtain(now,now,action,x,y,0)
                        try {board.onTouchEvent(e)}finally {e.recycle()}
                    }
                    fun tap(x:Float,y:Float) {
                        received.clear();event(x,y,0);event(x,y,1)
                    }
                    var stray=0
                    if(split)for(row in rows)for(x in listOf(l+1,width*.5f,r-1)) {
                        tap(x,row.keys.first().rect.centerY())
                        if(received.isNotEmpty())stray++
                    }
                    val letters=rows.take(3).map {row->row.keys.filter {it.kind==Kind.LETTER}.joinToString(""){it.letters}}
                    val bottom=rows.last().keys.map {it.kind.name}
                    val expected=listOf("SYM","NUM","CHAR","SPACE","SPACE","CHAR","LANG","ENTER")
                    var taps=0
                    var missed=0
                    if(split)for(key in keys) {
                        tap(key.rect.centerX(),key.rect.centerY())
                        taps++
                        if(received.singleOrNull()!==key)missed++
                    }
                    val shape=if(!split)bottom.count{it=="SPACE"}==1 else
                        bottom==expected && (layout=="14" || letters==listOf("qwertyuiop","asdfgghjkl","zxcvvbnm"))
                    val held=if(split && shape) {
                        val right=rows.last().keys[4]
                        received.clear()
                        event(right.rect.centerX(),right.rect.centerY(),0);setup()
                        val same=rows().last().keys.let {it[4]===right && it[3]!==right}
                        event(right.rect.centerX(),right.rect.centerY(),1)
                        same && received.singleOrNull()===right
                    }else !split
                    val ok=clear && (!split || crossing==0) && stray==0 && missed==0 && shape && held &&
                        (!split || rows.all {row->row.keys.take(row.keys.size/2).all {it.hit.right<=l+.5f} &&
                            row.keys.drop(row.keys.size/2).all {it.hit.left>=r-.5f}}) &&
                        keys.all {it.rect.width()>0 && it.rect.left>=-1 && it.rect.right<=width+1}
                    cases.put(JSONObject().put("layout",layout).put("widthDp",dp).put("fill",fill)
                        .put("gapDp",requested).put("letters",JSONArray(letters)).put("bottom",JSONArray(bottom))
                        .put("crossing",if(split)crossing else 0).put("backgroundCorrect",clear)
                        .put("stray",stray).put("taps",taps).put("missed",missed).put("heldKey",held).put("passed",ok))
                }
            }catch(t:Throwable){failure=t}
        }
        val unchanged=prefs==Prefs.of(ctx).all
        val passed=failure==null && unchanged && cases.length()==30 && (0 until cases.length()).all {cases.getJSONObject(it).getBoolean("passed")}
        File(folder,"results.json").writeText(JSONObject().put("runToken",token).put("complete",true)
            .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
            .put("settingsPreserved",unchanged).put("passed",passed).put("cases",cases).toString(2))
        failure?.let {throw it}
        check(passed){"Split geometry, touch or fill mismatch"}
        i.sendStatus(0,Bundle().apply {putString("stream","SPLIT GAP PASSED\n")})
    }
}
