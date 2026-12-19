package com.kongye.keyboard

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** No editor or system input injection. Drive detached production Views with
 * synthetic data, comparing geometry with the previous full layout formula. */
object CandidateStripProbe {
    private val widths=CandidateBar::class.java.getDeclaredField("widths").apply{isAccessible=true}
    private val starts=CandidateBar::class.java.getDeclaredField("starts").apply{isAccessible=true}
    private val scroll=CandidateBar::class.java.getDeclaredField("scrollPos").apply{isAccessible=true}
    private val cache=CandidateBar::class.java.getDeclaredField("measuredItems").apply{isAccessible=true}
    private fun measured(v:CandidateBar)=(widths.get(v) as FloatArray).count {it>0}
    private fun event(v:CandidateBar,action:Int,x:Float,t:Long=SystemClock.uptimeMillis()) {
        val e=MotionEvent.obtain(t,t,action,x,v.height/2f,0)
        try {check(v.onTouchEvent(e))}finally{e.recycle()}
    }
    private fun tap(v:CandidateBar,x:Float) {
        event(v,MotionEvent.ACTION_DOWN,x)
        event(v,MotionEvent.ACTION_UP,x)
    }
    private fun drag(v:CandidateBar,distance:Float) {
        val x=v.width*.55f
        event(v,MotionEvent.ACTION_DOWN,x)
        event(v,MotionEvent.ACTION_MOVE,x-distance)
        event(v,MotionEvent.ACTION_CANCEL,x-distance)
    }
    private fun benchmark(i:Instrumentation,list:List<CandItem>,w:Int,h:Int,row:JSONObject) {
        val normal=CandidateBar(i.targetContext)
        val full=CandidateBar(i.targetContext)
        normal.layout(0,0,w,h)
        // Force all items into the reference viewport. No bitmap this wide is allocated.
        full.layout(0,0,1000000,h)
        val a=mutableListOf<Long>()
        val b=mutableListOf<Long>()
        fun sample(v:CandidateBar,out:MutableList<Long>,n:Int) {
            v.showTools(emptyList())
            (cache.get(v) as MutableMap<*,*>).clear()
            val start=System.nanoTime()
            v.showCandidates(list,false)
            val elapsed=System.nanoTime()-start
            if(n>=3)out.add(elapsed)
        }
        repeat(19) {n->
            if(n%2==0) {sample(normal,a,n);sample(full,b,n)}
            else {sample(full,b,n);sample(normal,a,n)}
        }
        check(measured(full)==list.size)
        val count=measured(normal)
        check(count in 1..list.size)
        check(count<list.size || list.size<40)
        row.put("total",list.size).put("initialMeasured",count).put("width",w)
            .put("normalNs",JSONArray(a)).put("fullWidthNs",JSONArray(b))
    }
    private fun geometry(i:Instrumentation,list:List<CandItem>,w:Int,h:Int,scale:Float,row:JSONObject) {
        val v=CandidateBar(i.targetContext)
        val density=i.targetContext.resources.displayMetrics.density
        val d=density*scale
        val text=Paint(Paint.ANTI_ALIAS_FLAG).apply {textSize=17f*d}
        val small=Paint(Paint.ANTI_ALIAS_FLAG).apply {textSize=11.5f*d}
        val offsets=FloatArray(list.size)
        val expected=FloatArray(list.size)
        var x=4*d
        list.forEachIndexed {index,item->
            val size=text.measureText(item.w)+24*d+(item.py?.let {4*d+small.measureText(it)} ?: 0f)
            offsets[index]=x
            expected[index]=size
            x+=size
        }
        val max=(x+4*d-(w-44*d)).coerceAtLeast(0f)
        var picked=-1
        var expand=0
        v.listener=object:CandidateBar.Listener {
            override fun onCandidate(index:Int){picked=index}
            override fun onAssoc(index:Int){error("wrong mode")}
            override fun onExpand(){expand++}
            override fun onTool(id:String){error("wrong mode")}
            override fun onDismissAssoc(){error("wrong mode")}
        }
        v.showCandidates(list,false)
        v.layout(0,0,w,h)
        v.uiScale=scale
        val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        var hits=0
        fun verify(pos:Float) {
            check(kotlin.math.abs(scroll.getFloat(v)-pos)<.2f)
            v.draw(canvas)
            for(j in list.indices) {
                val left=offsets[j]-pos
                val right=left+expected[j]
                if(right<1 || left>w-44*d-1)continue
                val center=(maxOf(0f,left)+minOf(w-44*d,right))/2f
                picked=-1
                tap(v,center)
                check(picked==j) {"hit mismatch at "+j}
                hits++
            }
        }
        try {
            verify(0f)
            val scroller=CandidateBar::class.java.getDeclaredField("scroller").apply {isAccessible=true}
                .get(v) as android.widget.OverScroller
            // Deterministic fling, including the first frame beyond the real end.
            val initial=measured(v)
            check(initial in 1 until list.size)
            scroller.fling(0,0,14000,0,0,Int.MAX_VALUE,0,0)
            scroller.abortAnimation()
            val flingEnd=scroller.currX
            check(flingEnd>0)
            scroller.startScroll(0,0,flingEnd,0,0)
            v.computeScroll()
            verify(minOf(flingEnd.toFloat(),max))
            check(measured(v)>initial)
            scroller.startScroll(0,0,max.toInt()+w,0,0)
            v.computeScroll()
            check(scroller.isFinished)
            verify(max)
            row.put("flingEndClamped",true)
            v.showCandidates(list.take(2),false)
            v.showCandidates(list,false)
            verify(0f)
            val delta=w*.65f
            drag(v,delta);verify(minOf(delta,max))
            drag(v,max+w);verify(max)
            check(measured(v)==list.size)
            val start=starts.get(v) as FloatArray
            val size=widths.get(v) as FloatArray
            check(list.indices.all { kotlin.math.abs(start[it]-offsets[it])<.1f && kotlin.math.abs(size[it]-expected[it])<.1f })
            drag(v,-max-w);verify(0f)
            tap(v,w-10*d);check(expand==1)
            drag(v,delta)
            v.showCandidates(list.take(2),false)
            check(scroll.getFloat(v)==0f)
            picked=-1;tap(v,12*d);check(picked==0)
            row.put("scale",scale).put("width",w).put("hits",hits).put("itemsChecked",list.size)
        }finally{bitmap.recycle()}
    }
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        check(Build.MODEL.startsWith("sdk_") || authorized)
        val ctx=i.targetContext
        val prefs=Prefs.of(ctx).all.toMap()
        val learning=Lexicon.learningEnabled
        val fuzzy=Lexicon.fuzzyRules
        val flags=SpellingAssist.correctionFlags
        fun hashes()=listOf("user_lexicon.txt","typing-stats.json").map {name->
            val f=File(ctx.filesDir,name)
            if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).toList() else null
        }
        val before=hashes()
        val rows=JSONArray()
        var scoring:JSONObject?=null
        var error=""
        fun test(name:String,f:(JSONObject)->Unit) {
            val row=JSONObject().put("name",name)
            rows.put(row)
            var failure:Throwable?=null
            i.runOnMainSync {try {f(row)}catch(t:Throwable){failure=t}}
            failure?.let {throw it}
            row.put("passed",true)
        }
        try {
            EngineStartup.start(ctx)
            EngineStartup.awaitCandidates(listOf("mno"),false){true}
            check(PinyinEngine.ready && FcitxEngine.ready)
            Lexicon.learningEnabled=false
            Lexicon.fuzzyRules=emptySet()
            SpellingAssist.correctionFlags=3
            val dm=ctx.resources.displayMetrics
            val w=dm.widthPixels
            val h=(76*dm.density).toInt()
            for(raw in listOf("shi","yi","li","fan","nihao","tingbuchulai")) {
                val keys=raw.map(Char::toString)
                val final=PinyinEngine.candidatesLive(keys,true,{true}){}
                check(final.isNotEmpty())
                // Time just the Chinese reading gate on an actual engine page,
                // off the UI thread. Check the entire ordered result each run.
                fun filterPage()=final.filter { c->
                    keys.any {it.length>1} || c.py.isNullOrEmpty() || c.abbr && !c.correction ||
                        c.nativeChoice?.schema?.startsWith("fcitx/")==true || c.verifiedSentenceRepair ||
                        SpellingAssist.allows((c.nativeChoice?.source ?: raw).filter {it!='\''}.take(c.n),c.py.orEmpty())
                }
                val expected=filterPage()
                val digest=MessageDigest.getInstance("SHA-256").digest(
                    expected.joinToString("\n"){"${it.w}\t${it.n}\t${it.py}"}.toByteArray()
                ).joinToString(""){"%02x".format(it.toInt() and 255)}
                val timings=JSONArray()
                repeat(20) {j->
                    val start=System.nanoTime()
                    val actual=filterPage()
                    val elapsed=System.nanoTime()-start
                    check(actual==expected)
                    if(j>=4)timings.put(elapsed)
                }
                val items=final.map {CandItem(it.w,null,it.mask)}
                test(raw) {row->
                    benchmark(i,items,w,h,row)
                    row.put("firstConsumed",final[0].n)
                        .put("readingGateNs",timings).put("pageSha256",digest).put("accepted",expected.size)
                }
                PinyinEngine.endInput()
            }
            val data=List(619) {j->
                when(j%5) {
                    0->CandItem("候选"+j,"hòu xuǎn",null)
                    1->CandItem("略","lüe",booleanArrayOf(false,true,false))
                    2->CandItem("🪴")
                    3->CandItem("全拼"+j)
                    else->CandItem("长一点的测试词语"+j)
                }
            }
            test("mixed-619"){benchmark(i,data,w,h,it)}
            test("normal"){row->
                geometry(i,data,w,h,1f,row)
                val v=CandidateBar(ctx)
                v.layout(0,0,w,h)
                var picked=-1
                v.listener=object:CandidateBar.Listener {
                    override fun onCandidate(index:Int){picked=index}
                    override fun onAssoc(index:Int){error("wrong mode")}
                    override fun onExpand(){error("unexpected expand")}
                    override fun onTool(id:String){error("unexpected tool")}
                    override fun onDismissAssoc(){error("wrong mode")}
                }
                val canvas=Canvas(Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888))
                val a=listOf(CandItem("老师"),CandItem("老是"))
                val b=a.reversed()
                val x=22f*dm.density
                val results=JSONArray()
                row.put("selection",results)
                var revision=1
                v.selectionRevision={revision}
                for(step in 0..7) {
                    v.showCandidates(a,false);v.draw(canvas)
                    picked=-1
                    if(step==1)v.showCandidates(b,false)
                    event(v,MotionEvent.ACTION_DOWN,x)
                    if(step!=1)v.showCandidates(if(step==2)listOf(CandItem("老是")) else b,false)
                    if(step==0)v.draw(canvas)
                    if(step==4)event(v,MotionEvent.ACTION_MOVE,x-56*dm.density)
                    if(step==5)v.showTools(listOf("edit"))
                    if(step==6)revision++
                    if(step==7)v.showCandidates(listOf(CandItem("老师",consumed=2)),false)
                    event(v,if(step==3) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,x)
                    results.put(picked)
                }
                check(results.toString()=="[1,1,-1,-1,-1,-1,-1,-1]"){results.toString()}
                // A real page supplies original objects. Exercise a non-leading
                // choice, including the frame before the new layout is painted.
                val original=listOf(Cand("甲",1,null,0f),Cand("收益",4,null,0f,py="shou yi"))
                var page=original
                v.selectionPage={page}
                val retired=JSONArray()
                v.onRetiredChoice={choice,index->
                    check(index==1 && choice===original[1] && choice.n==4)
                    retired.put(index)
                }
                for(step in 0..7) {
                    page=original
                    v.showCandidates(page.map{CandItem(it.w,consumed=it.n)},false)
                    v.draw(canvas)
                    val hit=(starts.get(v) as FloatArray)[1]+(widths.get(v) as FloatArray)[1]*.5f
                    picked=-1
                    val count=retired.length()
                    if(step!=1)event(v,MotionEvent.ACTION_DOWN,hit)
                    page=if(step==2)listOf(Cand("收益",6,null,0f)) else listOf(Cand("其他",6,null,0f))
                    v.showCandidates(page.map{CandItem(it.w,consumed=it.n)},false)
                    if(step==1)event(v,MotionEvent.ACTION_DOWN,hit)else v.draw(canvas)
                    when(step) {
                        3->revision++
                        4->event(v,MotionEvent.ACTION_MOVE,hit-56*dm.density)
                        5->v.showTools(listOf("edit"))
                        6->v.invalidateSelection()
                    }
                    event(v,if(step==7)MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,hit)
                    check(picked==-1 && retired.length()==count+if(step<3)1 else 0)
                }
                row.put("retiredChoices",retired).put("retiredControls",5)
                // Dispatch DOWN only after the replacement has been drawn.
                // Its OS timestamp identifies which page was visible on contact.
                val queued=JSONArray()
                row.put("queued",queued)
                for(kind in listOf("swap","second","gone","after","same-redraw","new-input","cancel")) {
                    revision++
                    page=original
                    fun paint() {
                        v.showCandidates(page.map{CandItem(it.w,consumed=it.n)},false)
                        v.draw(canvas)
                    }
                    paint()
                    val hit=if(kind=="second" || kind=="gone")
                        (starts.get(v) as FloatArray)[1]+(widths.get(v) as FloatArray)[1]*.5f else x
                    val contact=SystemClock.uptimeMillis()
                    SystemClock.sleep(3)
                    if(kind=="new-input")revision++
                    page=if(kind=="gone")listOf(Cand("新候选词",4,null,0f)) else original.reversed()
                    paint()
                    if(kind=="same-redraw")v.draw(canvas)
                    picked=-1
                    val count=retired.length()
                    event(v,MotionEvent.ACTION_DOWN,hit,if(kind=="after")SystemClock.uptimeMillis() else contact)
                    event(v,if(kind=="cancel")MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,hit)
                    val actual=if(retired.length()>count)"original" else picked.toString()
                    val expected=when(kind) {
                        "swap","same-redraw"->"1"
                        "second","after"->"0"
                        "gone"->"original"
                        else->"-1"
                    }
                    queued.put(JSONObject().put("kind",kind).put("actual",actual).put("expected",expected)
                        .put("passed",expected==actual))
                }
                check((0 until queued.length()).all{queued.getJSONObject(it).getBoolean("passed")})
            }
            test("compact"){geometry(i,data,(w*.72f).toInt(),h,.86f,it)}
            test("enlarged"){geometry(i,data,w,h,1.18f,it)}
            check(rows.length()==10)
            scoring=RepairScoringProbe.run()
        }catch(t:Throwable){error=t.javaClass.simpleName+" "+t.stackTrace.take(4).joinToString()}
        finally {
            Lexicon.learningEnabled=learning;Lexicon.fuzzyRules=fuzzy;SpellingAssist.correctionFlags=flags
            val after=hashes()
            val ok=error.isEmpty() && prefs==Prefs.of(ctx).all && before==after
            File(ctx.getExternalFilesDir(null),"candidate-strip/results.json").apply{parentFile?.mkdirs()}.writeText(
                JSONObject().put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("runToken",token).put("complete",true).put("passed",ok).put("error",error)
                    .put("settingsPreserved",prefs==Prefs.of(ctx).all).put("personalDataPreserved",before[0]==after[0])
                    .put("statsDataPreserved",before[1]==after[1]).put("cases",rows).put("repairScoring",scoring)
                    .put("detachedView",true).put("measurement","showCandidates only, cold width cache, alternating viewport order").toString(2))
            check(ok){error}
        }
    }
}
