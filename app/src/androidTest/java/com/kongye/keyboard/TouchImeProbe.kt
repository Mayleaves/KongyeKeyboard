package com.kongye.keyboard

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.*
import android.view.*
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inspector.WindowInspector
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** Emulator only. Observe production state around synthetic input, without replacing
 * the listener or intercepting any production candidate or InputConnection calls. */
object TouchImeProbe {
    private data class Point(val id:Int, val x:Float, val y:Float)
    private const val SECOND_DOWN=MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    private const val SECOND_UP=MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    private data class Ticket(val raw:String, val query:Int, val edit:Long)
    private data class Sample(val group:String,val keys:String,val alternative:String,val target:String)
    private val samples=listOf(
        Sample("near","fan","gan","干"),
        Sample("missing","nhao","nihao","你好"),
        Sample("swap","tingbuchuali","tingbuchulai","听不出来"),
        Sample("compound","nhso","nihao","你好"),
        Sample("exact","tingbuchulai","tingbuchulai","听不出来")
    )

    private class Observer(val ime:KongyeIME,val kb:KeyboardView) {
        private val seq=KongyeIME::class.java.getDeclaredField("seq").apply{isAccessible=true}
        private val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply{isAccessible=true}
        private val busy=KongyeIME::class.java.getDeclaredField("candidatesPending").apply{isAccessible=true}
        private val cands=KongyeIME::class.java.getDeclaredField("cands").apply{isAccessible=true}
        private val revision=KongyeIME::class.java.getDeclaredField("candidateRevision").apply{isAccessible=true}
        private val slot=KongyeIME::class.java.getDeclaredField("candidateFrame").apply{isAccessible=true}
        private val rows=KeyboardView::class.java.getDeclaredField("rows").apply{isAccessible=true}
        private val ordered=KeyboardView::class.java.getDeclaredField("orderedLetters").apply{isAccessible=true}
        private var connection=checkNotNull(ime.currentInputConnection)
        private var field=ime.currentInputEditorInfo.fieldId
        private val shadow=TapShadow()
        // Parallel to orderedLetters. Press references never survive an event.
        private val pending=mutableListOf<TapShadow.Tap?>()
        fun queued()=pending.map {checkNotNull(it)}
        var rejected=0
        var cancelled=0
        private var downTime=0L
        val resize=View.OnLayoutChangeListener {_,l,t,r,b,ol,ot,or,ob ->
            if(r-l!=or-ol || b-t!=ob-ot) invalidate(true)
        }
        private fun invalidate(layout:Boolean=false) {
            shadow.reset(layout)
            pending.clear()
        }
        fun guard() {
            val info=checkNotNull(ime.currentInputEditorInfo)
            check(ime.isInputViewShown && info.packageName==ime.packageName+".test" &&
                info.fieldId in 300..301 && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)
            val now=checkNotNull(ime.currentInputConnection)
            if(connection!==now || field!=info.fieldId) {
                invalidate()
                connection=now
                field=info.fieldId
            }
        }
        fun raw()=(seq.get(ime) as List<*>).joinToString("")
        fun query()=revision.getInt(ime)
        fun ticket()=Ticket(raw(),query(),shadow.revision)
        fun evidence(ticket:Ticket=ticket()):List<TapShadow.Tap>? {
            guard()
            return if(ticket.query==query() && ticket.raw==raw()) shadow.aligned(raw(),ticket.edit) else null
        }
        fun delta(target:String)=shadow.distanceDelta(raw(),target,shadow.revision)
        fun settled(s:String)=raw()==s && !busy.getBoolean(ime) && resolved.get(ime)==seq.get(ime)
        @Suppress("UNCHECKED_CAST") fun words()=cands.get(ime) as List<Cand>
        fun text():String {
            guard()
            return checkNotNull(connection.getExtractedText(ExtractedTextRequest(),0)).text.toString()
        }
        fun reset() {
            guard()
            ime.onKey(Key(Kind.RESET))
            check(raw().isEmpty())
            invalidate()
        }
        fun select(index:Int) {
            guard()
            val before=raw()
            val n=words()[index].n
            ime.onCandidate(index)
            val after=raw()
            if(n>0 && before.drop(n)==after && before.all {it in 'a'..'z'}) shadow.trim(after,n,0)
            else invalidate()
        }
        fun space() {
            guard()
            ime.onKey(Key(Kind.SPACE))
            if(raw().isEmpty()) invalidate()
        }
        @Suppress("UNCHECKED_CAST") private fun keys()=(rows.get(kb) as List<Row>).flatMap {it.keys}
        fun point(c:Char,id:Int=3,edge:Boolean=false):Point {
            val r=keys().first {it.kind==Kind.LETTER && it.letters==c.toString()}.rect
            val x=if(edge) (r.right+keys().first {it.letters=="g"}.rect.left)/2f-1f else r.centerX()
            return Point(id,x,r.centerY())
        }
        fun typePair(trial:TouchPairStudy.Trial,position:String) {
            trial.raw.forEachIndexed {index,c->
                val center=point(c)
                val p=if(index!=trial.index || position=="center")center else {
                    val adjacent=point(trial.rival[index])
                    check(kotlin.math.abs(center.y-adjacent.y)<1f)
                    val direction=if(adjacent.x>center.x)1 else -1
                    val sign=if(position=="toward")direction else -direction
                    // Never mirror through a row end into an uneven function
                    // key. Use an outer-core control if no letter is there.
                    val next=keys().filter {it.kind==Kind.LETTER && kotlin.math.abs(it.rect.centerY()-center.y)<1f &&
                        (it.rect.centerX()-center.x)*sign>0f}.minByOrNull {kotlin.math.abs(it.rect.centerX()-center.x)}
                    val rect=keys().first {it.kind==Kind.LETTER && it.letters==c.toString()}.rect
                    if(position=="toward")check(next?.letters==trial.rival[index].toString())
                    val x=if(next==null)center.x+sign*.35f*rect.width()
                        else (center.x+next.rect.centerX())/2f-sign*2f
                    center.copy(x=x)
                }
                event(MotionEvent.ACTION_DOWN,p)
                event(MotionEvent.ACTION_UP,p)
            }
        }
        private fun presses()=(ordered.get(kb) as List<*>).filterNotNull()
        private fun read(p:Any,name:String)=p.javaClass.getDeclaredField(name).apply{isAccessible=true}.get(p)
        fun event(action:Int,vararg points:Point,flags:Int=0,omit:Boolean=false,wrong:Boolean=false) {
            guard()
            check(kb.isShown && kb.listener===ime)
            val now=SystemClock.uptimeMillis()
            if(action==MotionEvent.ACTION_DOWN)downTime=now
            val props=points.map { MotionEvent.PointerProperties().apply{
                id=it.id;toolType=MotionEvent.TOOL_TYPE_FINGER
            }}.toTypedArray()
            val coords=points.map { MotionEvent.PointerCoords().apply{
                x=it.x;y=it.y;pressure=1f;size=.1f
            }}.toTypedArray()
            val e=MotionEvent.obtain(downTime,now,action,points.size,props,coords,0,0,1f,1f,0,0,
                InputDevice.SOURCE_TOUCHSCREEN,flags)
            val before=raw()
            val old=presses()
            val kind=e.actionMasked
            try { check(kb.onTouchEvent(e)) } finally {e.recycle()}
            guard()
            val current=presses()
            val after=raw()
            if(kind==MotionEvent.ACTION_CANCEL) {
                pending.clear()
                if(after!=before)invalidate()
                return
            }
            if(old.size!=pending.size) {invalidate();return}
            if(kind==MotionEvent.ACTION_DOWN || kind==MotionEvent.ACTION_POINTER_DOWN) {
                if(current.size==old.size+1) {
                    val p=current.last()
                    val tap=shadow.capture(read(p,"decision") as TouchResolver.Decision,
                        read(p,"sample") as TouchResolver.Sample)
                    pending.add(when {omit->null;wrong->tap?.copy(letter='z');else->tap})
                } else if(current.size!=old.size || before!=after) invalidate()
                return
            }
            // The release of one pointer may drain several completed letters.
            // Remove cancelled presses even if the surviving letter is identical.
            val emitted=mutableListOf<TapShadow.Tap?>()
            val remaining=mutableListOf<TapShadow.Tap?>()
            for((index,p) in old.withIndex()) {
                if(current.any {it===p})remaining.add(pending[index])
                else if(read(p,"cancelled")==true)cancelled++
                else emitted.add(pending[index])
            }
            pending.clear()
            pending.addAll(remaining)
            if(emitted.isEmpty()) {
                if(before.isNotEmpty() && after==before.dropLast(1))shadow.trim(after,0,1)
                else if(before!=after)invalidate()
                return
            }
            if(!after.startsWith(before) || after.length!=before.length+emitted.size) {invalidate();return}
            emitted.forEachIndexed {index,tap->
                shadow.accept(after.take(before.length+index+1),tap)
            }
        }
        fun type(s:String,edge:Boolean=false,omit:Boolean=false,wrong:Boolean=false) {
            s.forEachIndexed {index,c->
                val p=point(c,edge=edge && index==0)
                event(0,p,omit=omit && index==0,wrong=wrong && index==0)
                event(1,p)
            }
        }
        fun delete() {
            val rect=keys().first {it.kind==Kind.DEL}.rect
            val p=Point(3,rect.centerX(),rect.centerY())
            event(0,p);event(1,p)
        }
        fun slot()=slot.get(ime) as AtomicReference<*>
        @Suppress("UNCHECKED_CAST")
        fun replay(callback:Any,old:Ticket) {
            guard()
            check(old.raw==raw() && old.query!=query() && evidence(old)==null && busy.getBoolean(ime))
            val prior=words()
            val generation=query()
            val priorResolved=resolved.get(ime)
            (callback as ()->Unit).invoke()
            check(query()==generation && busy.getBoolean(ime) && words()===prior &&
                resolved.get(ime)===priorResolved && raw()==old.raw)
            rejected++
        }
    }
    fun run(i:Instrumentation,token:String)=execute(i,token,"touch-ime")
    fun runPairs(i:Instrumentation,token:String,mode:String) {
        check(mode=="touch-pairs" || mode=="touch-pairs-check" || mode=="touch-intents")
        execute(i,token,mode)
    }
    private fun execute(i:Instrumentation,token:String,mode:String) {
        check(Build.HARDWARE=="ranchu" && Build.MODEL.startsWith("sdk_") && Build.VERSION.SDK_INT>=33)
        val ctx=i.targetContext
        val prefs=Prefs.of(ctx)
        val saved=prefs.all.toMap()
        fun hashes()=listOf("user_lexicon.txt","typing-stats.json").map {name->
            File(ctx.filesDir,name).let {if(it.exists())MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() else null}
        }
        val initial=hashes()
        val output=JSONArray()
        var stage="setup"
        var failure=""
        var live:Observer?=null
        @Suppress("UNCHECKED_CAST")
        fun <T> ui(f:()->T):T {
            var value:Any?=null
            var error:Throwable?=null
            i.runOnMainSync {try {value=f()}catch(t:Throwable){error=t}}
            error?.let {throw it}
            return value as T
        }
        fun waitUntil(f:()->Boolean) {
            val end=SystemClock.uptimeMillis()+12000
            while(SystemClock.uptimeMillis()<end) {
                if(ui(f))return
                SystemClock.sleep(10)
            }
            error("timeout")
        }
        fun tree(v:View):List<View> = listOf(v)+if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))} else emptyList()
        val auto=i.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun launch(args:String,flags:String="0x20000000") {
            val cmd="am start -W -f "+flags+" -n "+ctx.packageName+".test/com.kongye.keyboard.TypingFormActivity "+args
            ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(cmd)).use {it.readBytes()}
        }
        val backup=File(ctx.filesDir,"touch-ime-restore.bin")
        check(!backup.exists())
        Parcel.obtain().let {p->try {p.writeMap(saved);backup.writeBytes(p.marshall())}finally{p.recycle()}}
        try {
            ui {
                check(prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.STATS_ENABLED,false)
                    .putBoolean(Prefs.VAULT,false).putBoolean(Prefs.ASSOC,false).putBoolean(Prefs.FLOAT,false)
                    .putBoolean(Prefs.ZH,true).putBoolean(Prefs.ABBR,true).putString(Prefs.LAYOUT,"26")
                    .putInt(V3Prefs.PINYIN_POSITION,0).putInt(V3Prefs.ONE_HAND,0).putBoolean(V3Prefs.FUZZY_ENABLED,false)
                    .putBoolean(V3Prefs.CORRECTION_ENABLED,true).putBoolean(V3Prefs.CORRECT_NEAR,true)
                    .putBoolean(V3Prefs.CORRECT_SWAP,true).putBoolean(V3Prefs.CORRECT_EXTRA,true)
                    .putBoolean(V3Prefs.CORRECT_MISSING,true).commit())
                SpellingAssist.configure(ctx)
            }
            EngineStartup.start(ctx)
            EngineStartup.awaitCandidates(listOf("mno"),false){true}
            launch("--ez two_fields true --ez show_keyboard true --ei keyboard_delay_ms 0","0x10008000")
            waitUntil {
                val kb=WindowInspector.getGlobalWindowViews().flatMap(::tree).filterIsInstance<KeyboardView>()
                    .firstOrNull {it.isShown && !it.preview && (it.listener as? KongyeIME)?.currentInputEditorInfo?.fieldId==300}
                    ?:return@waitUntil false
                val ime=kb.listener as KongyeIME
                if(!ime.isInputViewShown || ime.currentInputConnection==null || kb.width<=0)return@waitUntil false
                live=Observer(ime,kb).also {it.guard();kb.addOnLayoutChangeListener(it.resize)}
                true
            }
            i.waitForIdleSync()
            val o=checkNotNull(live)
            val ime=o.ime
            fun main(block:Observer.()->Unit)=ui {o.guard();o.block()}
            fun ready(s:String)=waitUntil {o.guard();o.settled(s) && o.words().isNotEmpty()}
            if(mode!="touch-ime") {
                val trials=when(mode) {
                    "touch-intents"->{
                        val lines=i.context.assets.open("touch-intents.txt").bufferedReader().use {it.readLines()}
                        val items=ArrayList<TouchPairStudy.Trial>()
                        for(line in lines) {
                            val f=line.split(' ')
                            check(f.size==7)
                            items.add(TouchPairStudy.Trial(f[1],f[2],f[3],f[4],f[0],f[5],f[6]))
                        }
                        check(items.size==24)
                        items
                    }
                    "touch-pairs"->TouchPairStudy.trials
                    else->TouchPairStudy.followup
                }
                var previous:Ticket?=null
                for(mask in TouchPairStudy.masks) {
                    main {
                        reset()
                        check(prefs.edit().putBoolean(V3Prefs.CORRECTION_ENABLED,mask!=0)
                            .putBoolean(V3Prefs.CORRECT_NEAR,mask and 1!=0).commit())
                        SpellingAssist.configure(ctx)
                    }
                    for(t in trials)for(position in TouchPairStudy.positions) {
                        stage="pairs-"+mask+"-"+t.raw+"-"+position
                        val row=JSONObject().put("name",stage)
                        output.put(row)
                        main {
                            reset()
                            check(SpellingAssist.correctionFlags==mask && Lexicon.fuzzyRules.isEmpty())
                            if(mode=="touch-intents")check(!kb.splitLayout && kb.zh && !Lexicon.learningEnabled)
                            typePair(t,position)
                            row.put("observed",raw())
                            check(raw()==t.raw)
                        }
                        ready(t.raw)
                        main {
                            check(SpellingAssist.correctionFlags==mask && settled(t.raw))
                            val ticket=ticket()
                            val taps=checkNotNull(evidence(ticket))
                            check(previous?.let {evidence(it)}==null)
                            previous=ticket
                            val original=words()
                            TouchPairStudy.inspect(t,mask,position,taps,original,row)
                            check(evidence(ticket)==taps && words()===original)
                            row.put("generation",ticket.query).put("passed",true)
                        }
                    }
                }
                check(output.length()==trials.size*TouchPairStudy.positions.size*TouchPairStudy.masks.size)
            } else {
            fun test(name:String,block:(JSONObject)->Unit) {
                stage=name
                val row=JSONObject().put("name",name)
                output.put(row)
                block(row)
                row.put("passed",true)
            }
            fun info(row:JSONObject,target:String) {
                main {
                    val first=words().first()
                    val index=words().indexOfFirst {it.w==target}
                    row.put("raw",raw()).put("generation",query()).put("first",first.w)
                        .put("firstReading",first.py ?: "").put("firstConsumed",first.n)
                        .put("target",target).put("rank",if(index<0)JSONObject.NULL else index+1)
                    if(index>=0)row.put("reading",words()[index].py ?: "").put("consumed",words()[index].n)
                }
            }
            for(s in samples)test("sample-"+s.group) {row->
                main {reset();type(s.keys,edge=s.group=="near")}
                ready(s.keys)
                main {
                    val taps=checkNotNull(evidence())
                    check(taps.size==s.keys.length && taps.zipWithNext().all {it.first.order<it.second.order})
                    val d=delta(s.alternative)
                    check(if(s.group=="near") d!=null && d.isFinite() else d==null)
                    row.put("aligned",taps.size).put("alternative",s.alternative).put("neighborDistanceAvailable",d!=null)
                }
                info(row,s.target)
            }
            test("reverse-up-and-reused-id") {row->
                main {
                    reset()
                    val f=point('f')
                    val a=point('a',7)
                    val n=point('n',7)
                    event(0,f)
                    event(SECOND_DOWN,f,a);event(SECOND_UP,f,a)
                    check(raw().isEmpty())
                    event(SECOND_DOWN,f,n);event(SECOND_UP,f,n)
                    check(raw().isEmpty())
                    event(1,f)
                    check(raw()=="fan" && evidence()?.size==3)
                }
                ready("fan");info(row,"饭")
            }
            test("cancel-same-letter") {row->
                main {
                    reset()
                    val first=point('f',edge=true)
                    val second=point('f',7)
                    event(0,first);event(SECOND_DOWN,first,second)
                    val pair=queued()
                    check(pair.size==2 && pair.all {it.letter=='f'} && 'g' in pair.first().distances)
                    event(MotionEvent.ACTION_POINTER_UP,first,second,flags=MotionEvent.FLAG_CANCELED)
                    check(raw().isEmpty() && cancelled==1)
                    check(queued().single()===pair.last())
                    event(1,second);type("an")
                    val tap=checkNotNull(evidence()).first()
                    row.put("cancelled",cancelled).put("keptSecond",tap===pair.last())
                        .put("rawMatches",raw()=="fan").put("exactZero",tap.dx==0f)
                        .put("noNeighbor",delta("gan")==null).put("fifoWouldMisassign",pair.first().letter==tap.letter &&
                            pair.first().order!=tap.order && 'g' in pair.first().distances && 'g' !in tap.distances)
                    // Android may quantize MotionEvent coordinates. Check the identity of
                    // the surviving DOWN as well as its location inside the key core.
                    check(raw()=="fan" && tap===pair.last() && kotlin.math.abs(tap.dx)<.01f &&
                        delta("gan")==null && row.getBoolean("fifoWouldMisassign"))
                }
                ready("fan");info(row,"饭")
            }
            test("cancel-behind-held-finger-reuse-id") {row->
                main {
                    reset()
                    val initial=cancelled
                    val a=point('a')
                    val edge=point('f',7,edge=true)
                    val center=point('f',7)
                    event(0,a)
                    event(SECOND_DOWN,a,edge)
                    event(SECOND_UP,a,edge,flags=MotionEvent.FLAG_CANCELED)
                    event(SECOND_DOWN,a,center)
                    event(SECOND_UP,a,center)
                    val queue=queued()
                    check(raw().isEmpty() && queue.size==3 && 'g' in queue[1].distances)
                    event(1,a)
                    val kept=checkNotNull(evidence())
                    check(raw()=="af" && kept.size==2 && kept[0]===queue[0] && kept[1]===queue[2])
                    check(delta("ag")==null && cancelled-initial==1)
                    row.put("cancelledBeforeDrain",true).put("keptFirstAndThird",true)
                }
                ready("af");info(row,"阿")
            }
            test("action-cancel") {row->
                main {
                    reset();type("n")
                    val original=evidence()!!.single().order
                    val p=point('h')
                    event(0,p);event(MotionEvent.ACTION_CANCEL,p)
                    type("i")
                    check(raw()=="ni" && evidence()?.first()?.order==original)
                }
                ready("ni");info(row,"你")
            }
            test("delete-retype-late-frame") {row->
                // Observe an actual posted frame without removing it. Replay its stale
                // closure after a same-text edit. Never wait on the main thread.
                val slot=ui {o.slot()}
                var old:Ticket?=null
                var callback:Any?=null
                for(attempt in 1..4) {
                    // Drain the prefix first. Otherwise a fast worker could have
                    // published a shorter prefix before the last DOWN was dispatched.
                    main {reset();type("niha")}
                    ready("niha")
                    main {
                        check(slot.get()==null && settled("niha"))
                        val prefix=query()
                        type("o")
                        old=ticket()
                        check(old!!.query==prefix+1 && old!!.raw=="nihao")
                        row.put("capturedAfterPrefixGeneration",prefix)
                    }
                    val end=SystemClock.uptimeMillis()+1500
                    while(callback==null && SystemClock.uptimeMillis()<end) {
                        callback=slot.get()
                        if(callback==null)SystemClock.sleep(1)
                    }
                    ready("nihao")
                    if(callback!=null && ui {o.query()==old!!.query && o.evidence(old!!)!=null})break
                    callback=null
                }
                main {
                    val previous=checkNotNull(evidence())
                    delete()
                    check(raw()=="niha" && evidence()==previous.dropLast(1))
                    type("o")
                    val newer=checkNotNull(evidence())
                    check(newer.dropLast(1)==previous.dropLast(1) && newer.last().order>previous.last().order)
                    replay(checkNotNull(callback),checkNotNull(old))
                    row.put("oldGeneration",old!!.query).put("staleFrameRejected",rejected==1)
                }
                ready("nihao");info(row,"你好")
                main {
                    check(words().first().w=="你好" && words().first().n==5)
                    space()
                    check(raw().isEmpty() && evidence()==null && text()=="你好")
                    row.put("committed",text())
                }
            }
            test("partial-pick") {row->
                main {reset();type("nihao")}
                ready("nihao")
                val before=ui {checkNotNull(o.evidence())}
                main {ime.onExpand()}
                waitUntil {o.guard();o.settled("nihao") && o.words().any {it.w=="你" && it.n==2}}
                info(row,"你")
                main {
                    select(words().indexOfFirst {it.w=="你" && it.n==2})
                    check(raw()=="hao" && evidence()==before.drop(2))
                    row.put("suffix",raw()).put("sameSuffixTaps",true)
                }
                ready("hao")
                main {
                    if(!kb.isShown)ime.onExpand()
                    check(words().first().w=="好" && words().first().n==3)
                    space()
                    check(raw().isEmpty() && text()=="你好你好")
                    row.put("committed",text())
                }
                waitUntil {o.kb.isShown}
            }
            fun rebind(command:String,id:Int) {
                val old=ui {o.guard();ime.currentInputConnection}
                launch("--es fixture_command "+command)
                waitUntil {ime.currentInputEditorInfo?.fieldId==id && ime.currentInputConnection!=null &&
                    ime.currentInputConnection!==old && ime.isInputViewShown && o.kb.isShown}
                i.waitForIdleSync()
            }
            test("same-field-restart") {row->
                main {reset();type("nihao")}
                ready("nihao")
                val before=ui {o.ticket()}
                rebind("restart",300)
                main {
                    check(raw()==before.raw && evidence(before)==null && evidence()==null)
                    row.put("oldGeneration",before.query).put("changedConnection",true).put("fallback",true)
                }
                ready("nihao");info(row,"你好")
                main {space();check(text()=="你好你好你好");row.put("committed",text())}
            }
            test("switch-editor-and-retype") {row->
                main {reset();type("fan",edge=true)}
                ready("fan")
                val old=ui {o.ticket()}
                rebind("second",301)
                main {
                    check(text()=="乙框保留" && raw().isEmpty() && evidence()==null)
                    type("fan")
                    check(evidence(old)==null && evidence()?.size==3 && delta("gan")==null)
                    row.put("oldGeneration",old.query).put("newField",301)
                }
                ready("fan");info(row,"饭")
            }
            test("floating-resize") {row->
                val before=ui {o.ticket()}
                val width=ui {o.kb.width}
                main {check(prefs.edit().putBoolean(Prefs.FLOAT,true).putFloat(Prefs.FLOAT_WIDTH,.72f).commit())}
                waitUntil {o.guard();o.kb.width in 1 until width}
                main {
                    check(raw()==before.raw && evidence(before)==null && evidence()==null)
                    row.put("oldWidth",width).put("newWidth",kb.width).put("oldGeneration",before.query)
                        .put("generationAfterResize",query()).put("fallback",true)
                    reset();type("fan")
                    check(evidence()?.size==3)
                }
                ready("fan");info(row,"饭")
            }
            test("width-round-trip") {row->
                val old=ui {checkNotNull(o.evidence());o.ticket()}
                val width=ui {o.kb.width}
                // No shadow reads between layouts. Sampling only the end bounds
                // would miss the intervening geometry change.
                main {check(prefs.edit().putFloat(Prefs.FLOAT_WIDTH,.86f).commit())}
                waitUntil {o.kb.width>width}
                val intermediate=ui {o.kb.width}
                main {check(prefs.edit().putFloat(Prefs.FLOAT_WIDTH,.72f).commit())}
                waitUntil {o.kb.width==width}
                main {
                    check(raw()==old.raw && evidence(old)==null && evidence()==null)
                    row.put("startEndWidth",width).put("intermediateWidth",intermediate)
                        .put("oldGeneration",old.query).put("fallback",true)
                }
                ready("fan");info(row,"饭")
            }
            for(mode in listOf("control","missing-tap","wrong-tap"))test(mode) {row->
                main {reset();type("nihao",omit=mode=="missing-tap",wrong=mode=="wrong-tap")}
                ready("nihao");info(row,"你好")
                main {
                    check((evidence()!=null)==(mode=="control"))
                    check(words().first().w=="你好" && words().first().n==5)
                    val old=text()
                    space()
                    check(text()==old+"你好" && raw().isEmpty())
                    row.put("committed","你好").put("fallback",mode!="control")
                }
            }
            check(output.length()==18)
            }
        } catch(t:Throwable) {
            val method=if(t is NoSuchMethodError)t.message?.take(200) else ""
            failure=stage+" "+t.javaClass.simpleName+" "+method+" "+t.stackTrace.filter{it.className.contains("Touch")}.take(4)
        } finally {
            runCatching {ui {
                live?.let {o->
                    o.kb.removeOnLayoutChangeListener(o.resize)
                    if(o.ime.currentInputEditorInfo?.packageName==ctx.packageName+".test") {
                        o.reset()
                        o.ime.requestHideSelf(0)
                    }
                }
            }}.onFailure {failure+=" cleanup "+it.javaClass.simpleName}
            ui {
                val e=prefs.edit().clear()
                saved.forEach {(k,v)->when(v) {
                    is String->e.putString(k,v)
                    is Boolean->e.putBoolean(k,v)
                    is Int->e.putInt(k,v)
                    is Long->e.putLong(k,v)
                    is Float->e.putFloat(k,v)
                    is Set<*> -> @Suppress("UNCHECKED_CAST") e.putStringSet(k,v as Set<String>)
                }}
                if(!e.commit())failure+=" restore"
                SpellingAssist.configure(ctx)
            }
            i.waitForIdleSync()
            val restored=prefs.all==saved
            if(restored && !backup.delete())failure+=" backup"
            val after=hashes()
            val passed=failure.isEmpty() && restored && initial==after
            File(ctx.getExternalFilesDir(null),mode+"/results.json").apply {parentFile?.mkdirs()}.writeText(
                JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("complete",true).put("passed",passed).put("cases",output).put("error",failure)
                    .put("synthetic",true).put("liveIme",true).put("rankingChanged",false)
                    .put("settingsPreserved",restored).put("personalDataPreserved",initial[0]==after[0])
                    .put("statsDataPreserved",initial[1]==after[1]).toString(2))
            check(passed) {failure}
        }
    }
}
