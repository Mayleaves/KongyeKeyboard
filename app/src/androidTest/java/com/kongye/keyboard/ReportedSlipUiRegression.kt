package com.kongye.keyboard

import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Region
import android.inputmethodservice.InputMethodService
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Disposable-editor integration, with separately reported spelling and edge-layout results. */
object ReportedSlipUiRegression {
    // Read the actual IME surface. Drawing the column into a software Canvas
    // would miss hardware outline clipping, and a screenshot includes the host.
    private fun checkHeader(ime: KongyeIME, col: ViewGroup, tab: PinyinTab, bar: CandidateBar,
                            row: JSONObject): CountDownLatch {
        fun bounds(v: View): Rect {
            val p = IntArray(2)
            v.getLocationInWindow(p)
            return Rect(p[0], p[1], p[0] + v.width, p[1] + v.height)
        }
        val body = bounds(col)
        val bubble = bounds(tab)
        val candidates = bounds(bar)
        val gap = Region(body.left, body.top, body.right, body.top + col.paddingTop)
        val parent = col.parent as ViewGroup
        for (index in 0 until parent.childCount) {
            val overlay = parent.getChildAt(index)
            if (overlay !== col && overlay.isShown) gap.op(bounds(overlay), Region.Op.DIFFERENCE)
        }
        val insets = InputMethodService.Insets()
        ime.onComputeInsets(insets)
        val touches = insets.touchableRegion
        val passThrough = !Region(gap).op(touches, Region.Op.INTERSECT)
        val touchOK = insets.touchableInsets == InputMethodService.Insets.TOUCHABLE_INSETS_REGION &&
            passThrough && touches.contains(bubble.centerX(), bubble.centerY()) &&
            touches.contains(candidates.centerX(), candidates.centerY())
        row.put("gapPassThrough", passThrough).put("touchOK", touchOK)

        val area = Rect(body.left, minOf(body.top, bubble.top), body.right, candidates.bottom)
        val image = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        PixelCopy.request(checkNotNull(ime.window.window), Rect(area), image, { status ->
            try {
                row.put("pixelCopy", status)
                var rendered = false
                if (status == PixelCopy.SUCCESS) {
                    fun alpha(x: Int, y: Int) = Color.alpha(image.getPixel(x - area.left, y - area.top))
                    val keyAlpha = alpha(candidates.centerX(), candidates.centerY())
                    val tabAlpha = alpha(bubble.centerX(), bubble.centerY())
                    // Sample away from the rounded lower edge and its soft shadow.
                    val y = body.top + col.paddingTop / 3
                    val free = (1..9).map { body.left + it * body.width() / 10 }.filter { gap.contains(it, y) }
                    val maxAlpha = free.maxOfOrNull { alpha(it, y) } ?: 0
                    row.put("candidateAlpha", keyAlpha).put("bubbleAlpha", tabAlpha)
                        .put("gapSamples", free.size).put("maxGapAlpha", maxAlpha)
                    rendered = keyAlpha > 32 && tabAlpha > 32 &&
                        (col.paddingTop == 0 || free.isNotEmpty() && maxAlpha * 2 < keyAlpha)
                }
                row.put("passed", row.getBoolean("passed") && touchOK && rendered)
            } finally {
                image.recycle()
                done.countDown()
            }
        }, col.handler)
        return done
    }

    @JvmOverloads fun run(i:Instrumentation,token:String,authorized:Boolean,edge:Boolean,sentenceOnly:Boolean=false,swapPriorityOnly:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_") || authorized&&!edge)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        var live:KongyeIME?=null;var error="";val rows=JSONArray()
        val singleLetter=JSONObject()
        val expected=if(edge)16 else if(swapPriorityOnly)8 else if(sentenceOnly)6 else 8
        val mode=if(edge)"floating-spelling-edge"else if(swapPriorityOnly)"swap-priority-ui"else if(sentenceOnly)"sentence-swap-ui"else "reported-slips-ui"
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var result:Any?=null;var failure:Throwable?=null;i.runOnMainSync{try{result=f()}catch(t:Throwable){failure=t}};failure?.let{throw it};return result as T}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::tree)
        fun safe(){val info=checkNotNull(live).currentInputEditorInfo;check(info?.packageName==ctx.packageName+".test"&&info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)}
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+30000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(35)};error("Timed out: $label")}
        val seq=KongyeIME::class.java.getDeclaredField("seq").apply{isAccessible=true}
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply{isAccessible=true}
        val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply{isAccessible=true}
        val candidates=KongyeIME::class.java.getDeclaredField("cands").apply{isAccessible=true}
        val column=KongyeIME::class.java.getDeclaredField("col").apply{isAccessible=true}
        val place=KongyeIME::class.java.getDeclaredMethod("placeFloat",Float::class.javaPrimitiveType,Float::class.javaPrimitiveType).apply{isAccessible=true}
        @Suppress("UNCHECKED_CAST") fun words()=candidates.get(live)as List<Cand>
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun shell(s:String){android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(s)).use{it.readBytes()}}
        try {
            prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.STATS_ENABLED,false).putBoolean(Prefs.VAULT,false)
                .putBoolean(Prefs.ZH,true).putBoolean(Prefs.ABBR,true).putBoolean(Prefs.SPLIT_LAYOUT,false)
                .putBoolean(V3Prefs.ORIENTATION_LAYOUT,false).putString(Prefs.LAYOUT,"26").putInt(V3Prefs.PINYIN_POSITION,0)
                .putBoolean(V3Prefs.CORRECTION_ENABLED,true).putBoolean(V3Prefs.CORRECT_NEAR,true).putBoolean(V3Prefs.CORRECT_SWAP,true)
                .putBoolean(V3Prefs.CORRECT_EXTRA,false).putBoolean(V3Prefs.CORRECT_MISSING,false).putBoolean(V3Prefs.FUZZY_ENABLED,false)
                .also{V3Prefs.saveFloating(ctx,edge,it)}.commit()
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true};PinyinEngine.initialize(ctx)
            for(landscape in if(edge)listOf(false,true)else listOf(false)) {
                val show=if(edge)"--ez rotation_reopen true" else "--ez show_keyboard true"
                shell("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity $show --ez bottom true --ez landscape $landscape --ei keyboard_delay_ms 0")
                waitFor("protected editor"){views().filterIsInstance<KeyboardView>().any{it.isShown&&!it.preview&&(it.listener as? KongyeIME)?.let{v->v.isInputViewShown&&v.currentInputConnection!=null&&v.currentInputEditorInfo?.packageName==ctx.packageName+".test"&&v.resources.configuration.orientation==(if(landscape)Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT)}==true}}
                live=ui{views().filterIsInstance<KeyboardView>().first{it.isShown&&!it.preview}.listener as KongyeIME}
                SystemClock.sleep(300);i.waitForIdleSync()
                if(edge) {
                    // Rotation can briefly leave the previous editor attached. Wait for
                    // one focused, laid-out input view before sending any test keys.
                    var connection:android.view.inputmethod.InputConnection?=null
                    var panel:View?=null
                    var stableSince=0L
                    waitFor("stable floating editor landscape=$landscape") {
                        val ime=views().filterIsInstance<KeyboardView>().firstOrNull { it.isShown&&!it.preview }
                            ?.listener as? KongyeIME ?: run { stableSince=SystemClock.uptimeMillis();return@waitFor false }
                        live=ime
                        val col=column.get(ime) as? ViewGroup
                        val ic=ime.currentInputConnection
                        val now=SystemClock.uptimeMillis()
                        if(ic==null || !ime.isInputViewShown || ime.currentInputEditorInfo?.fieldId!=300 ||
                            col==null || !col.isAttachedToWindow || !col.isShown || col.isLayoutRequested ||
                            col.width<=0 || col.height<=0 || (col.rootView.width>col.rootView.height)!=landscape) {
                            stableSince=now
                            false
                        } else {
                            safe()
                            if(connection!==ic || panel!==col)stableSince=now
                            connection=ic
                            panel=col
                            now-stableSince>=700L
                        }
                    }
                    for(corner in listOf("top-left","top-right","middle","bottom")) {
                        ui{safe();live!!.onKey(Key(Kind.RESET));place.invoke(live,if(corner=="top-right")100000f else 0f,if(corner=="bottom")100000f else if(corner=="middle")100f else 0f)
                            "bh".forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                        waitFor("edge spelling"){safe();views().filterIsInstance<PinyinTab>().any{it.isShown&&it.width>0&&!it.isLayoutRequested}&&resolved.get(live)==listOf("b","h")&&!pending.getBoolean(live)}
                        for(expand in listOf(false,true)) {
                            if(expand)ui{safe();val tab=views().filterIsInstance<PinyinTab>().first{it.isShown};val time=SystemClock.uptimeMillis();for((a,t)in listOf(MotionEvent.ACTION_DOWN to time,MotionEvent.ACTION_UP to time+30)){val e=MotionEvent.obtain(time,t,a,tab.width/2f,tab.height/2f,0);try{tab.dispatchTouchEvent(e)}finally{e.recycle()}}}
                            i.waitForIdleSync();SystemClock.sleep(100)
                            waitFor("spelling landscape=$landscape corner=$corner expanded=$expand"){
                                safe()
                                check(live!!.currentInputConnection===connection && seq.get(live)==listOf("b","h")) {
                                    "Lost protected editor or bh at landscape=$landscape corner=$corner expanded=$expand, sameConnection=${live!!.currentInputConnection===connection}"
                                }
                                views().filterIsInstance<PinyinTab>().any{it.isShown&&it.expanded==expand&&!it.isLayoutRequested}
                            }
                            val row=JSONObject()
                            val copied=ui{safe();val tab=views().filterIsInstance<PinyinTab>().first{it.isShown};val col=column.get(live)as ViewGroup;val bar=views().filterIsInstance<CandidateBar>().first{it.isShown&&it.listener===live}
                                val t=IntArray(2);val b=IntArray(2);tab.getLocationInWindow(t);bar.getLocationInWindow(b)
                                val visible=Rect();val full=tab.getLocalVisibleRect(visible)&&visible.contains(0,0,tab.width-1,tab.height-1)
                                row.put("landscape",landscape).put("corner",corner).put("expanded",tab.expanded).put("requestedExpanded",expand)
                                    .put("tabTop",t[1]).put("tabBottom",t[1]+tab.height).put("barTop",b[1]).put("columnTop",col.y).put("paddingTop",col.paddingTop)
                                    .put("tabWidth",tab.width).put("tabHeight",tab.height).put("visibleRect",visible.toShortString())
                                    .put("fullyVisible",full).put("rawPreserved",seq.get(live)==listOf("b","h"))
                                    .put("passed",full&&t[1]+tab.height<=b[1]+2&&seq.get(live)==listOf("b","h")&&tab.expanded==expand)
                                checkHeader(checkNotNull(live),col,tab,bar,row)}
                            check(copied.await(5,TimeUnit.SECONDS)){"IME header PixelCopy timed out"}
                            rows.put(row)
                            if(corner=="top-left"&&!expand){ui{safe()};auto.takeScreenshot()?.also{bitmap->File(ctx.getExternalFilesDir(null),"floating-edge-${if(landscape)"landscape"else "portrait"}.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}}
                        }
                    }
                    if (landscape) {
                        ui {
                            safe()
                            live!!.onKey(Key(Kind.RESET))
                            place.invoke(live, 100000f, 0f)
                            live!!.onKey(Key(Kind.LETTER, "h"))
                        }
                        waitFor("single h settled") {
                            safe()
                            resolved.get(live)==listOf("h") && !pending.getBoolean(live) &&
                                views().filterIsInstance<PinyinTab>().any { it.isShown && !it.expanded && !it.isLayoutRequested } &&
                                (column.get(live) as ViewGroup).paddingTop>0
                        }
                        val committed=CountDownLatch(1)
                        ui {
                            safe()
                            val bar=views().filterIsInstance<CandidateBar>().first {it.isShown && it.listener===live}
                            val items=CandidateBar::class.java.getDeclaredField("items").apply {isAccessible=true}
                            val first=(items.get(bar) as List<*>).firstOrNull() as? CandItem
                            check(first!=null && first.w==words().firstOrNull()?.w)
                            singleLetter.put("first",first.w)
                            bar.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                            bar.invalidate()
                        }
                        check(committed.await(5,TimeUnit.SECONDS)) { "Candidate frame not submitted" }
                        val ready=ui {
                            safe()
                            val bubble=views().filterIsInstance<PinyinTab>().first {it.isShown}
                            val candidatesBar=views().filterIsInstance<CandidateBar>().first {it.isShown && it.listener===live}
                            val col=column.get(live) as ViewGroup
                            singleLetter.put("input","h").put("passed",seq.get(live)==listOf("h") &&
                                bubble.y+bubble.height<=col.y+col.paddingTop+2)
                            checkHeader(checkNotNull(live),col,bubble,candidatesBar,singleLetter)
                        }
                        check(ready.await(5,TimeUnit.SECONDS) && singleLetter.getBoolean("passed")) { "Single h: $singleLetter" }
                        ui{safe()}
                        checkNotNull(auto.takeScreenshot()).also { bitmap ->
                            File(ctx.getExternalFilesDir(null),"floating-edge-landscape-h.png").outputStream().use {
                                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                            }
                            bitmap.recycle()
                        }
                    }
                    ui{safe();live!!.onKey(Key(Kind.RESET))};i.waitForIdleSync()
                    waitFor("edge header reclaimed"){safe();(column.get(live)as ViewGroup).paddingTop==0}
                }else {
                    val probes=if(sentenceOnly)listOf("shuobuchuali" to "说不出来","xiangbuchuali" to "想不出来").flatMap{(r,w)->listOf(2,3,15).map{listOf(r,w,it.toString(),"true")}}+
                        if(swapPriorityOnly)listOf(listOf("dabuchuali","打不出来","3","true"),listOf("dabuchuali","打不出来","15","true"))else emptyList()
                        else listOf(listOf("nhao","你好","3","true"),listOf("nhao","你好","15","true"),listOf("dabuchuali","打不出来","3","true"),listOf("dabuchuali","打不出来","15","true"),
                        listOf("nhao","你好","8","false"),listOf("nhao","你好","15","false"),listOf("dabuchuali","打不出来","3","false"),listOf("dabuchuali","打不出来","15","false"))
                    for(p in probes) {
                        val raw=p[0];val target=p[1];val mask=p[2].toInt();val abbr=p[3].toBoolean()
                        ui{safe();prefs.edit().putBoolean(Prefs.ABBR,abbr).putBoolean(V3Prefs.CORRECT_NEAR,mask and 1!=0).putBoolean(V3Prefs.CORRECT_SWAP,mask and 2!=0).putBoolean(V3Prefs.CORRECT_EXTRA,mask and 4!=0).putBoolean(V3Prefs.CORRECT_MISSING,mask and 8!=0).commit();SpellingAssist.configure(ctx)
                            live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                        waitFor("reported slip candidates"){safe();resolved.get(live)==raw.map(Char::toString)&&!pending.getBoolean(live)}
                        val rank=ui{safe();check(seq.get(live)==raw.map(Char::toString));val at=words().indexOfFirst{it.w==target&&it.n==raw.length};check(at>=0){"Missing $raw -> $target"}
                            if(sentenceOnly) {
                                val bar=views().filterIsInstance<CandidateBar>().first{it.isShown&&it.listener===live}
                                val starts=CandidateBar::class.java.getDeclaredField("starts").apply{isAccessible=true}.get(bar)as FloatArray
                                val widths=CandidateBar::class.java.getDeclaredField("widths").apply{isAccessible=true}.get(bar)as FloatArray
                                val scroll=CandidateBar::class.java.getDeclaredField("scrollPos").apply{isAccessible=true}.getFloat(bar)
                                val x=starts[at]+widths[at]/2-scroll;check(at<3&&x>0&&x<bar.width-44*ctx.resources.displayMetrics.density*bar.uiScale){"Sentence candidate not visible"}
                                val time=SystemClock.uptimeMillis();for((a,t)in listOf(MotionEvent.ACTION_DOWN to time,MotionEvent.ACTION_UP to time+30)){val e=MotionEvent.obtain(time,t,a,x,bar.height/2f,0).apply{source=android.view.InputDevice.SOURCE_TOUCHSCREEN};try{check(bar.dispatchTouchEvent(e))}finally{e.recycle()}}
                            } else live!!.onCandidate(at);at+1}
                        waitFor("complete reported commit"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(80,0)?.toString()==target}
                        ui{safe();repeat(target.codePointCount(0,target.length)){live!!.onKey(Key(Kind.DEL))}}
                        waitFor("reported delete"){safe();live!!.currentInputConnection?.getTextBeforeCursor(80,0).isNullOrEmpty()}
                        rows.put(JSONObject().put("input",raw).put("target",target).put("mask",mask).put("abbr",abbr).put("rank",rank).put("visibleBarTouch",sentenceOnly).put("rawPreserved",true).put("completeCommit",true).put("passed",true))
                        i.waitForIdleSync();SystemClock.sleep(150)
                    }
                }
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message
            if(edge) {
                error+=ui {
                    val ime=live
                    val col=ime?.let { column.get(it) as? View }
                    val tab=views().filterIsInstance<PinyinTab>().firstOrNull { it.isShown }
                    " shown=${ime?.isInputViewShown} field=${ime?.currentInputEditorInfo?.fieldId} connected=${ime?.currentInputConnection!=null}"+
                        " col=${col?.width}x${col?.height} decor=${col?.rootView?.width}x${col?.rootView?.height} layout=${col?.isLayoutRequested} tabExpanded=${tab?.expanded}"
                }
                error+=" at "+t.stackTrace.take(5).joinToString()
            }}
        finally {
            ui{live?.takeIf{it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let{it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}
                val e=prefs.edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*>->@Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit();SpellingAssist.configure(ctx)}
            File(ctx.getExternalFilesDir(null),"$mode/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("error",error)
                .apply {if(edge)put("singleLetter",singleLetter)}
                .put("passed",error.isEmpty()&&rows.length()==expected&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==expected&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&prefs.all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect edge overlap rows"}}
        i.sendStatus(0,Bundle().apply{putString("stream","REPORTED SLIP / FLOATING EDGE CHECKS PASSED\n")})
    }
}
