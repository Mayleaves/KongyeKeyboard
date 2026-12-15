package com.kongye.keyboard

import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Confined to a synthetic editor; clipboard/prefs restored in memory, no code logged. */
object SmsPriorityRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean) {
        val ctx=i.targetContext
        check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var v:Any?=null;var e:Throwable?=null;i.runOnMainSync{try{v=f()}catch(t:Throwable){e=t}};e?.let{throw it};return v as T}
        fun shell(s:String)=android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(s)).use{it.readBytes()}
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+20000;while(SystemClock.uptimeMillis()<end){if(f())return;SystemClock.sleep(25)};error(label)}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))}else emptyList())
        fun liveBar()=WindowInspector.getGlobalWindowViews().flatMap(::tree).filterIsInstance<CandidateBar>().firstOrNull{it.isShown&&(it.listener as? KongyeIME)?.let {v->v.isInputViewShown&&v.currentInputEditorInfo?.let {e->e.packageName==ctx.packageName+".test"&&(e.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)!=0&&(e.inputType and android.text.InputType.TYPE_MASK_VARIATION) in listOf(android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD)}==true}==true}
        val inlineRow=KongyeIME::class.java.getDeclaredField("inlineRow").apply{isAccessible=true}
        val inlineStrip=KongyeIME::class.java.getDeclaredField("inlineStrip").apply{isAccessible=true}
        val render=KongyeIME::class.java.getDeclaredMethod("renderBar").apply{isAccessible=true}
        val ignore=KongyeIME::class.java.getDeclaredField("ignoreClipUntil").apply{isAccessible=true}
        val mode=CandidateBar::class.java.getDeclaredField("mode").apply{isAccessible=true}
        val prefs=Prefs.of(ctx);val saved=prefs.all.toMap();val smsPrefs=ctx.getSharedPreferences("sms_code_expiry",0);val savedSms=smsPrefs.all.toMap()
        val latestField=SmsCodeClipboard::class.java.getDeclaredField("latest").apply{isAccessible=true};val savedLatest=latestField.get(SmsCodeClipboard)
        val rows=JSONArray();var failure="";var original:ClipData?=null;var captured=false;var clipboardRestored=false;var ime:KongyeIME?=null;var marker:View?=null
        var historyBefore="";var personalBefore="";var diagnostic=JSONObject();val touchTrace=JSONArray()
        fun hash(name:String):String {val f=File(ctx.filesDir,name);return if(!f.exists())"missing"else MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}}
        fun safe(v:KongyeIME){check(v.currentInputEditorInfo?.packageName==ctx.packageName+".test"){"Synthetic editor lost focus; no input sent"}}
        fun restore(p:android.content.SharedPreferences,values:Map<String,*>,keys:Set<String>) {
            val e=p.edit();for(k in keys){val v=values[k];when(v){null->e.remove(k);is Boolean->e.putBoolean(k,v);is String->e.putString(k,v);is Long->e.putLong(k,v);is Int->e.putInt(k,v)}};check(e.commit())
        }
        try {
            // Launch only the test form. Its password field prevents ordinary
            // clipboard import before the preservation snapshot is taken.
            shell("am start -W -f 0x10008000 -n ${ctx.packageName}.test/com.kongye.keyboard.SmsFormActivity --ei keyboard_delay_ms 0")
            var bar:CandidateBar?=null;waitFor("Test keyboard not visible"){bar=ui{liveBar()};bar!=null}
            i.waitForIdleSync();val b=checkNotNull(bar);val v=ui{b.listener as KongyeIME};ime=v
            ui{safe(v);original=ctx.getSystemService(ClipboardManager::class.java).primaryClip;captured=true
                prefs.edit().putBoolean(Prefs.SMS_CODE,true).putBoolean(Prefs.VAULT,false).commit()}
            ClipStore.withFiles(ctx,false){}
            historyBefore=hash("clipboard.json");personalBefore=hash("user_lexicon.txt")
            val row=ui{inlineRow.get(v) as android.widget.LinearLayout}
            ui{check(row.childCount==0){"Unexpected autofill data in synthetic fixture"};marker=android.widget.TextView(ctx).apply{text="密码空间 · 合成预览"};row.addView(marker);render.invoke(v)}
            fun visibleInline()=ui{(inlineStrip.get(v)as View).visibility==View.VISIBLE}
            fun sms()=ui{mode.get(b)==CandidateBar.Mode.SMS_CODE}
            fun record(label:String){rows.put(JSONObject().put("name",label).put("passed",true))}
            fun copy(value:String){ui{safe(v);check(SmsCodeClipboard.copy(ctx,value))};waitFor("OTP did not take priority"){sms()&&!visibleInline()}}
            fun tap(close:Boolean=false) {
                waitFor("SMS control layout pending"){ui{safe(v);b.isLaidOut&&!b.isLayoutRequested&&b.width>0&&b.height>0}}
                i.waitForIdleSync()
                val point=IntArray(2);val xy=ui{safe(v);b.getLocationOnScreen(point);floatArrayOf(point[0]+if(close)b.width-20*ctx.resources.displayMetrics.density else b.width/2f,point[1]+b.height/2f)}
                val geometry=ui{val rect=android.graphics.Rect();val visible=b.getGlobalVisibleRect(rect);val point=IntArray(2);b.getLocationOnScreen(point);val item=JSONObject().put("closing",close).put("viewWidth",b.width).put("viewHeight",b.height).put("globalX",xy[0]).put("globalY",xy[1]).put("globalVisible",visible).put("pointInsideVisible",rect.contains(xy[0].toInt(),xy[1].toInt()));touchTrace.put(item);item}
                check(geometry.getBoolean("pointInsideVisible")){"SMS touch coordinate outside visible control"}
                val start=SystemClock.uptimeMillis();for(action in intArrayOf(0,1)){val event=android.view.MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,xy[0],xy[1],0);event.source=android.view.InputDevice.SOURCE_TOUCHSCREEN;try{check(auto.injectInputEvent(event,true))}finally{event.recycle()}}
            }
            check(visibleInline());copy("483921");record("password field: new OTP supersedes inline autofill")
            check(ui{safe(v);v.currentInputConnection.getTextBeforeCursor(20,0).isNullOrEmpty()});record("receiving OTP does not insert automatically")
            tap(true);waitFor("Dismiss did not restore autofill"){!sms()&&visibleInline()};record("dismiss restores password-space suggestion")
            copy("654321");tap();waitFor("OTP paste failed"){ui{safe(v);v.currentInputConnection.getTextBeforeCursor(20,0)?.toString()=="654321"}}
            waitFor("Paste did not restore autofill"){!sms()&&visibleInline()};record("tap inserts code once and restores autofill")
            ui{safe(v);v.currentInputConnection.deleteSurroundingText(64,64)}
            copy("712345");ui{SmsCodeClipboard.expire(ctx,System.currentTimeMillis()+SmsCodeClipboard.TTL+1)}
            waitFor("Expired OTP retained priority"){!sms()&&visibleInline()};record("expiry restores autofill")
            copy("823456");ui{ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("合成普通内容","ordinary-fixture"))}
            waitFor("Replaced OTP retained priority"){!sms()&&visibleInline()};record("ordinary clipboard ignored in password field")
            copy("934567");ui{check(ClipboardTransfer.copy(ctx.getSystemService(ClipboardManager::class.java),ClipData.newPlainText("合成内部复制","own-fixture")))}
            waitFor("Own clipboard copy retained stale OTP"){!sms()&&visibleInline()};record("keyboard-owned copy also removes stale OTP")
            copy("945678");ui{prefs.edit().putBoolean(Prefs.SMS_CODE,false).commit();render.invoke(v)}
            check(!sms()&&visibleInline());record("disabled SMS switch removes priority")
            ui{prefs.edit().putBoolean(Prefs.SMS_CODE,true).commit();row.removeView(marker);marker=null}
            // Reopening as a numeric password tests the initial-focus clipboard
            // path, rather than only the clipboard-change listener.
            shell("am start -W -f 0x10008000 -n ${ctx.packageName}.test/com.kongye.keyboard.SmsFormActivity --ei kind 18 --ei keyboard_delay_ms 0")
            waitFor("Numeric OTP not read on focus"){ui{liveBar()?.let{mode.get(it)==CandidateBar.Mode.SMS_CODE}==true}}
            record("numeric password: existing OTP detected on focus")
            check(hash("clipboard.json")==historyBefore&&hash("user_lexicon.txt")==personalBefore)
            record("no clipboard history or user lexicon writes")
        }catch(t:Throwable){failure=t.javaClass.simpleName+": "+t.message
            diagnostic=ui {val v=ime;val b=liveBar();val pending=if(v!=null)KongyeIME::class.java.getDeclaredField("pendingSmsCode").apply{isAccessible=true}.get(v)as? SmsCodeClipboard.Code else null
                val dismissed=if(v!=null)KongyeIME::class.java.getDeclaredField("dismissedSmsId").apply{isAccessible=true}.get(v)as String else ""
                JSONObject().put("testEditorOwned",v?.currentInputEditorInfo?.packageName==ctx.packageName+".test").put("barMode",b?.let{mode.get(it).toString()}).put("pendingPresent",pending!=null).put("pendingDismissed",pending!=null&&pending.id==dismissed).put("inlineChildren",if(v!=null)(inlineRow.get(v)as? ViewGroup)?.childCount else null).put("inlineVisible",v?.let{(inlineStrip.get(it)as? View)?.visibility==View.VISIBLE})}
            ime?.let {v->
                ui{safe(v);v.onSmsCodeDismiss()}
                diagnostic.put("directDismissClears",ui{liveBar()?.let{mode.get(it)!=CandidateBar.Mode.SMS_CODE}==true}).put("touchTrace",touchTrace)
            }
        }
        finally {
            ui {
                ime?.let{v->ignore.setLong(v,SystemClock.uptimeMillis()+3000);marker?.let{(it.parent as? ViewGroup)?.removeView(it)}}
                if(captured)runCatching{
                    val cm=ctx.getSystemService(ClipboardManager::class.java);original?.let{cm.setPrimaryClip(it)}?:cm.clearPrimaryClip()
                    // Compare only in memory; never put clipboard values into a
                    // report, assertion message, screenshot or persisted backup.
                    fun identity(c:ClipData?):List<Any?>?=c?.let{listOf(it.description.label?.toString(),(0 until it.itemCount).map{n->it.getItemAt(n).let{item->listOf(item.text?.toString(),item.htmlText,item.uri?.toString(),item.intent?.toUri(0))}})}
                    clipboardRestored=identity(cm.primaryClip)==identity(original)
                    check(clipboardRestored)
                }.onFailure{failure+="; clipboard restore failed"}
                restore(smsPrefs,savedSms,(smsPrefs.all.keys+savedSms.keys).toSet());latestField.set(SmsCodeClipboard,savedLatest);SmsCodeClipboard.schedule(ctx)
                restore(prefs,saved,setOf(Prefs.SMS_CODE,Prefs.VAULT))
                ime?.let{runCatching{render.invoke(it)}}
            }
            shell("am force-stop ${ctx.packageName}.test")
            val preserved=prefs.all==saved&&smsPrefs.all==savedSms
            File(ctx.getExternalFilesDir(null),"sms-priority/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true)
                .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("passed",failure.isEmpty()&&rows.length()==10&&preserved&&clipboardRestored).put("error",failure).put("cases",rows).put("diagnostic",diagnostic).put("settingsPreserved",preserved).put("clipboardRestored",clipboardRestored)
                .put("historyPreserved",historyBefore.isNotEmpty()&&hash("clipboard.json")==historyBefore).put("personalDataPreserved",personalBefore.isNotEmpty()&&hash("user_lexicon.txt")==personalBefore).toString(2))
        }
        check(failure.isEmpty()&&rows.length()==10&&prefs.all==saved&&smsPrefs.all==savedSms&&clipboardRestored){failure}
    }
}
