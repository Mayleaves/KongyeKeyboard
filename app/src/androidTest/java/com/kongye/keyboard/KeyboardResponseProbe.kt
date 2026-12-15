package com.kongye.keyboard

import android.app.Instrumentation
import android.os.SystemClock
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Dedicated synthetic editor. Capture the same UI turn as each switch, before
 * a transient cover or offset could disappear. Timings end at tree draw start. */
object KeyboardResponseProbe {
    private class Stroke(val input:String,val start:Long) {
        var dispatch=0L
        var spelling=0L
        var primary=0L
        var complete=0L
    }
    fun run(i:Instrumentation,ime:KongyeIME,kb:KeyboardView,bar:CandidateBar,rows:JSONArray,data:JSONObject) {
        fun ui(f:()->Unit) {
            var failure:Throwable?=null
            i.runOnMainSync {
                try {
                    val info=checkNotNull(ime.currentInputEditorInfo)
                    check(ime.isInputViewShown && info.packageName==i.targetContext.packageName+".test" &&
                        info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)
                    f()
                } catch(t:Throwable) { failure=t }
            }
            failure?.let { throw it }
        }
        val col=KongyeIME::class.java.getDeclaredField("col").apply { isAccessible=true }.get(ime) as View
        val keys=KeyboardView::class.java.getDeclaredField("rows").apply { isAccessible=true }
        val swaps=NativeMotion::class.java.getDeclaredField("swaps").apply { isAccessible=true }.get(NativeMotion) as Map<*,*>
        val bases=NativeMotion::class.java.getDeclaredField("bases").apply { isAccessible=true }.get(NativeMotion) as Map<*,*>
        val raw=KongyeIME::class.java.getDeclaredField("seq").apply { isAccessible=true }
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply { isAccessible=true }
        val busy=KongyeIME::class.java.getDeclaredField("candidatesPending").apply { isAccessible=true }
        val words=KongyeIME::class.java.getDeclaredField("cands").apply { isAccessible=true }
        val shown=CandidateBar::class.java.getDeclaredField("items").apply { isAccessible=true }
        val spelling=PinyinTab::class.java.getDeclaredField("text").apply { isAccessible=true }
        fun tree(v:View):List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))} else emptyList()
        @Suppress("UNCHECKED_CAST") fun board()=(keys.get(kb) as List<Row>).flatMap{it.keys}
        fun tap(k:Key) {
            val now=SystemClock.uptimeMillis()
            for(action in intArrayOf(0,1)) {
                val e=MotionEvent.obtain(now,now,action,k.rect.centerX(),k.rect.centerY(),0)
                try { check(kb.onTouchEvent(e)) } finally { e.recycle() }
            }
        }
        fun current()=(raw.get(ime) as List<*>).joinToString("")
        val strokes=mutableListOf<Stroke>()
        var active:Stroke?=null
        lateinit var tab:PinyinTab
        val listener=ViewTreeObserver.OnDrawListener {
            val s=active ?: return@OnDrawListener
            val now=System.nanoTime()-s.start
            if(s.complete!=0L || current()!=s.input)return@OnDrawListener
            if(s.spelling==0L && tab.isShown &&
                (spelling.get(tab) as String).replace("'","").replace('ü','v')==s.input) s.spelling=now
            if(!bar.isShown || resolved.get(ime)!=raw.get(ime))return@OnDrawListener
            val first=(words.get(ime) as List<*>).firstOrNull() as? Cand ?: return@OnDrawListener
            if(((shown.get(bar) as List<*>).firstOrNull() as? CandItem)?.w!=first.w)return@OnDrawListener
            if(s.primary==0L)s.primary=now
            if(!busy.getBoolean(ime))s.complete=now
        }
        ui {
            check(android.animation.ValueAnimator.areAnimatorsEnabled() && kb.zh)
            tab=tree(col.rootView).filterIsInstance<PinyinTab>().single()
            kb.viewTreeObserver.addOnDrawListener(listener)
        }
        val texts=listOf("nihaojintian","tingbuchulai","jintiandehuiyiyijingjieshule","woxiangxiandazheduanhuaranhouzaijixuxiegechangjuzi")
        try {
            repeat(2) {
                for(text in texts) {
                    ui { active=null;ime.onKey(Key(Kind.RESET)) }
                    for(index in text.indices) {
                        ui {
                            val k=board().first {it.kind==Kind.LETTER && it.letters==text[index].toString()}
                            val s=Stroke(text.take(index+1),System.nanoTime())
                            active=s
                            tap(k)
                            s.dispatch=System.nanoTime()-s.start
                            check(current()==s.input)
                            strokes.add(s)
                        }
                        SystemClock.sleep(45)
                    }
                    val end=SystemClock.elapsedRealtime()+10000
                    var ready=false
                    while(!ready && SystemClock.elapsedRealtime()<end) {
                        ui {ready=active!!.complete!=0L && active!!.spelling!=0L}
                        if(!ready)SystemClock.sleep(8)
                    }
                    check(ready){"Matching spelling/candidate draw timed out"}
                    rows.put(JSONObject().put("length",text.length).put("finalFirstMs",active!!.primary/1e6)
                        .put("finalCompleteMs",active!!.complete/1e6))
                }
            }
        } finally {
            i.runOnMainSync { kb.viewTreeObserver.removeOnDrawListener(listener) }
        }
        fun metric(label:String,values:List<Long>) {
            val v=values.filter { it>0 }.sorted()
            check(v.isNotEmpty())
            data.put(label,JSONObject().put("n",v.size).put("p50Ms",v[(v.size-1)/2]/1e6)
                .put("p95Ms",v[(v.size*95-1)/100]/1e6).put("maxMs",v.last()/1e6))
        }
        metric("dispatch",strokes.map{it.dispatch})
        metric("spellingDraw",strokes.map{it.spelling})
        metric("candidateDraw",strokes.map{it.primary})
        metric("finalDraw",strokes.map{it.complete})
        data.put("delayAfterKeyMs",45).put("strokeCount",strokes.size)
        var animated=0
        ui {
            ime.onKey(Key(Kind.RESET))
            // The physical symbol shortcut is on the nine-key board, not QWERTY.
            Prefs.of(ime).edit().putString(Prefs.LAYOUT,"9")
                .putString(Prefs.TOOLS,"emoji,layout,edit,translate,handwrite,voice").commit()
        }
        SystemClock.sleep(250)
        ui {
            val alpha=col.alpha
            fun verify(id:String,kind:Kind?) {
                if(kind==null)check(!kb.isShown && tree(col).any {it.contentDescription=="返回" && it.isShown})
                else check(kb.isShown && board().any { it.kind==kind })
                val cover=swaps.containsKey(col)
                val pulse=bases.containsKey(kb) || kb.translationY!=0f
                if(cover || pulse || col.alpha!=alpha)animated++
                rows.put(JSONObject().put("switch",id).put("cover",cover).put("pulse",pulse).put("sameAlpha",col.alpha==alpha))
            }
            fun key(k:Kind)=tap(board().first {it.kind==k})
            fun symbol(number:Boolean) {
                val button=tree(col).first {it.isShown && if(number) it is TextView && it.text=="123" else it.contentDescription=="返回"}
                check(button.performClick())
            }
            key(Kind.NUM);verify("letters-num",Kind.ABC)
            key(Kind.SYM);verify("num-symbol",null)
            symbol(false);verify("symbol-letters",Kind.NUM)
            key(Kind.SYM);verify("letters-symbol",null)
            symbol(true);verify("symbol-num",Kind.ABC)
            key(Kind.ABC);verify("num-letters",Kind.NUM)
            val activeTool=CandidateBar::class.java.getDeclaredField("activeTool").apply { isAccessible=true }
            fun tool(id:String,expected:String?) {
                ime.onTool(id)
                check(activeTool.get(bar)==expected) { "Wrong active tool after "+id }
                check(kb.isShown==(expected==null || expected=="translate"))
                val strip=tree(col).filterIsInstance<SinkStrip>().firstOrNull { it.isShown }
                val moving=swaps.containsKey(col) || bases.containsKey(kb) || col.alpha!=alpha ||
                    strip?.let {it.translationY!=0f || it.alpha!=1f}==true
                if(moving)animated++
                rows.put(JSONObject().put("tool",id).put("moving",moving))
            }
            tool("more","more")
            tool("emoji","emoji")
            tool("edit","edit")
            tool("edit",null)
            tool("translate","translate")
            tool("layout","layout")
            tool("layout",null)
        }
        data.put("animatedSwitches",animated)
        // Isolate the two synchronous spelling operations from native decoder time.
        val displays=mutableListOf<Long>()
        val feedback=mutableListOf<Long>()
        val signature=MessageDigest.getInstance("SHA-256")
        val reading="wo xiang xian da zhe duan hua ran hou zai ji xu xie ge chang ju zi"
        repeat(4) { round ->
            for(rawText in listOf(texts.last(),texts.last().replace("xiang","xianh"),"ni'hao","nue","tingbuchuali")) {
                for(n in 1..rawText.length) {
                    val part=rawText.take(n)
                    val input=part.map(Char::toString)
                    val t=System.nanoTime()
                    val display=Lexicon.streamingDisplay(input)
                    val u=System.nanoTime()
                    val target=if(rawText.length>20)reading else if(rawText=="nue")"nve" else if(rawText=="ni'hao")"ni hao" else "ting bu chu lai"
                    val result=SpellingAssist.feedback(part,target)
                    val v=System.nanoTime()
                    if(round>0) { displays.add(u-t);feedback.add(v-u) }
                    signature.update((display+"|"+result.errors.joinToString("")+"|"+result.swaps.joinToString(",")+"\n").toByteArray())
                }
            }
        }
        metric("streamingDisplay",displays)
        metric("feedback",feedback)
        data.put("outputDigest",signature.digest().joinToString(""){"%02x".format(it.toInt() and 255)})
        ui {
            val offset=PinyinTab::class.java.getDeclaredField("offsetX").apply { isAccessible=true }
            val bubble=PinyinTab(ime) {}
            val spec=View.MeasureSpec.makeMeasureSpec(ime.resources.displayMetrics.widthPixels,View.MeasureSpec.AT_MOST)
            fun measure(v:PinyinTab) {
                v.measure(spec,spec)
                v.layout(0,0,v.measuredWidth,v.measuredHeight)
            }
            var reused=0
            var checked=0
            for(limit in listOf(0,220,340)) {
                bubble.widthLimit=limit
                for(n in listOf(2,24,38,50,32,8,1)) {
                    val sample=texts.last().take(n)
                    bubble.set(sample,-1)
                    if(bubble.isLayoutRequested || bubble.width==0) measure(bubble) else reused++
                    val reference=PinyinTab(ime) {}
                    reference.widthLimit=limit
                    reference.set(sample,-1)
                    measure(reference)
                    check(bubble.width==reference.width && bubble.height==reference.height &&
                        offset.getFloat(bubble)==offset.getFloat(reference)) { "Compact spelling geometry diverged" }
                    checked++
                }
            }
            data.put("geometryChecks",checked).put("compactLayoutReused",reused)
            check(reused>0)
        }
        check(animated==0){"Keyboard switches still animate: "+animated}
    }
}
