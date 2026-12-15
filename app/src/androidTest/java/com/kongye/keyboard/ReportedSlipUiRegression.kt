package com.kongye.keyboard

import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Disposable-editor integration, with separately reported spelling and edge-layout results. */
object ReportedSlipUiRegression {
    @JvmOverloads fun run(i:Instrumentation,token:String,authorized:Boolean,edge:Boolean,sentenceOnly:Boolean=false,swapPriorityOnly:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_") || authorized&&!edge)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash(n:String):String {val f=File(ctx.filesDir,n);return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}else "missing"}
        val personal=hash("user_lexicon.txt");val stats=hash("typing-stats.json")
        var live:KongyeIME?=null;var error="";val rows=JSONArray()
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
                shell("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ez landscape $landscape --ei keyboard_delay_ms 0")
                waitFor("protected editor"){views().filterIsInstance<KeyboardView>().any{it.isShown&&!it.preview&&(it.listener as? KongyeIME)?.let{v->v.isInputViewShown&&v.currentInputConnection!=null&&v.currentInputEditorInfo?.packageName==ctx.packageName+".test"&&v.resources.configuration.orientation==(if(landscape)Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT)}==true}}
                live=ui{views().filterIsInstance<KeyboardView>().first{it.isShown&&!it.preview}.listener as KongyeIME}
                SystemClock.sleep(300);i.waitForIdleSync()
                if(edge) {
                    for(corner in listOf("top-left","top-right","middle","bottom")) {
                        ui{safe();live!!.onKey(Key(Kind.RESET));place.invoke(live,if(corner=="top-right")100000f else 0f,if(corner=="bottom")100000f else if(corner=="middle")100f else 0f)
                            "bh".forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                        waitFor("edge spelling"){safe();views().filterIsInstance<PinyinTab>().any{it.isShown&&it.width>0&&!it.isLayoutRequested}&&resolved.get(live)==listOf("b","h")&&!pending.getBoolean(live)}
                        for(expand in listOf(false,true)) {
                            if(expand)ui{safe();val tab=views().filterIsInstance<PinyinTab>().first{it.isShown};val time=SystemClock.uptimeMillis();for((a,t)in listOf(MotionEvent.ACTION_DOWN to time,MotionEvent.ACTION_UP to time+30)){val e=MotionEvent.obtain(time,t,a,tab.width/2f,tab.height/2f,0);try{tab.dispatchTouchEvent(e)}finally{e.recycle()}}}
                            i.waitForIdleSync();SystemClock.sleep(100)
                            waitFor("stable expanded spelling"){safe();views().filterIsInstance<PinyinTab>().any{it.isShown&&it.expanded==expand&&!it.isLayoutRequested}}
                            rows.put(ui{safe();val tab=views().filterIsInstance<PinyinTab>().first{it.isShown};val col=column.get(live)as ViewGroup;val bar=views().filterIsInstance<CandidateBar>().first{it.isShown&&it.listener===live}
                                val t=IntArray(2);val b=IntArray(2);tab.getLocationInWindow(t);bar.getLocationInWindow(b)
                                val visible=Rect();val full=tab.getLocalVisibleRect(visible)&&visible.contains(0,0,tab.width-1,tab.height-1)
                                JSONObject().put("landscape",landscape).put("corner",corner).put("expanded",tab.expanded).put("requestedExpanded",expand)
                                    .put("tabTop",t[1]).put("tabBottom",t[1]+tab.height).put("barTop",b[1]).put("columnTop",col.y).put("paddingTop",col.paddingTop)
                                    .put("tabWidth",tab.width).put("tabHeight",tab.height).put("visibleRect",visible.toShortString())
                                    .put("fullyVisible",full).put("rawPreserved",seq.get(live)==listOf("b","h"))
                                    .put("passed",full&&t[1]+tab.height<=b[1]+2&&seq.get(live)==listOf("b","h")&&tab.expanded==expand)})
                            if(corner=="top-left"&&!expand){ui{safe()};auto.takeScreenshot()?.also{bitmap->File(ctx.getExternalFilesDir(null),"floating-edge-${if(landscape)"landscape"else "portrait"}.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}}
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
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            ui{live?.takeIf{it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let{it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}
                val e=prefs.edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*>->@Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit();SpellingAssist.configure(ctx)}
            File(ctx.getExternalFilesDir(null),"$mode/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject()
                .put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("cases",rows).put("error",error)
                .put("passed",error.isEmpty()&&rows.length()==expected&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")})
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats).toString(2))
        }
        check(error.isEmpty()&&rows.length()==expected&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&prefs.all==saved&&hash("user_lexicon.txt")==personal&&hash("typing-stats.json")==stats){error.ifEmpty{"Inspect edge overlap rows"}}
        i.sendStatus(0,Bundle().apply{putString("stream","REPORTED SLIP / FLOATING EDGE CHECKS PASSED\n")})
    }
}
