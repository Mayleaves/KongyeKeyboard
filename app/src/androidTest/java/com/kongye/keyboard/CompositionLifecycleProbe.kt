package com.kongye.keyboard

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Emulator-only diagnostics. A completed probe does not mean the residual preedit is fixed. */
object CompositionLifecycleProbe {
 fun run(i:Instrumentation,token:String) {
  check(android.os.Build.MODEL.startsWith("sdk_"))
  val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
  val rows=JSONArray();val events=JSONArray();var stage="setup";var fatal="";var live:KongyeIME?=null
  fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}else "missing"}
  val personal=hash()
  @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var v:Any?=null;var error:Throwable?=null;i.runOnMainSync{try{v=f()}catch(t:Throwable){error=t}};error?.let{throw it};return v as T}
  fun tree(v:View):List<View> =listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))}else emptyList())
  fun keyboards()=WindowInspector.getGlobalWindowViews().flatMap(::tree).filterIsInstance<KeyboardView>().filter{it.isShown&&!it.preview}
  fun safe(field:Int?=null){val info=checkNotNull(live).currentInputEditorInfo;check(info?.packageName==ctx.packageName+".test"&&info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0&&(field==null||info.fieldId==field))}
  fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+10000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(10)};error("Timed out: $label")}
  val seq=KongyeIME::class.java.getDeclaredField("seq").apply{isAccessible=true}
  val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply{isAccessible=true}
  val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply{isAccessible=true}
  val stored=KongyeIME::class.java.getDeclaredField("appComposingConnection").apply{isAccessible=true}
  fun raw()=(seq.get(live)as List<*>).joinToString("")
  fun text(field:Int):String {safe(field);return checkNotNull(live!!.currentInputConnection.getExtractedText(ExtractedTextRequest(),0)).text.toString()}
  val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
  fun shell(command:String):String=android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(command)).use{it.readBytes().toString(Charsets.UTF_8)}
  fun command(value:String){shell("am start -W -f 0x20000000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --es fixture_command $value"+(if(value=="second")" --ez seed_second true"else "")+(if(value=="dump-trace")" --es trace_name $stage"else ""))}
  fun node(n:android.view.accessibility.AccessibilityNodeInfo?):android.view.accessibility.AccessibilityNodeInfo? {
   if(n==null)return null
   if(n.packageName?.toString()==ctx.packageName+".test"&&n.contentDescription?.toString()=="第二独立输入测试框"&&n.isVisibleToUser&&!n.isPassword)return n
   for(k in 0 until n.childCount)node(n.getChild(k))?.let{return it}
   return null
  }
  val backup=File(ctx.filesDir,"composition-lifecycle-settings-restore.bin")
  check(!backup.exists()){"Pending lifecycle settings backup must be restored first"}
  android.os.Parcel.obtain().let{p->try{p.writeMap(saved);backup.writeBytes(p.marshall())}finally{p.recycle()}}
  var restored=false;var personalPreserved=false;var complete=false
  try {
   ui{prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.STATS_ENABLED,false).putBoolean(Prefs.ASSOC,false).putBoolean(Prefs.ZH,true).putBoolean(Prefs.ABBR,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.VAULT,false).putString(Prefs.LAYOUT,"26").putInt(V3Prefs.PINYIN_POSITION,2).commit()}
   EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
   for(kind in listOf("request-focus","touch-focus","restart")) {
    stage="prepare-$kind"
    val previous=ui{live?.currentInputConnection}
    shell("am start -W -f 0x10008000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --ez two_fields true --ez trace_connections true --es trace_token $token --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0")
    waitFor("fresh independent editor"){keyboards().any{(it.listener as? KongyeIME)?.let{v->v.currentInputEditorInfo?.packageName==ctx.packageName+".test"&&v.currentInputEditorInfo?.fieldId==300&&v.currentInputConnection!=null&&v.currentInputConnection!==previous}==true}}
    live=ui{keyboards().first().listener as KongyeIME}
    ui{safe(300);live!!.observeTestComposition{event,data->
     if(events.length()<300 && !stage.startsWith("prepare"))runCatching{
      val at=SystemClock.uptimeMillis();val nano=SystemClock.elapsedRealtimeNanos();val old=stored.get(live)as? android.view.inputmethod.InputConnection
      val ext=old?.getExtractedText(ExtractedTextRequest(),0)
      events.put(JSONObject().put("at",at).put("nano",nano).put("case",stage).put("event",event).put("data",JSONArray(data.toList())).put("raw",raw()).put("currentField",live!!.currentInputEditorInfo?.fieldId).put("stored",old!=null).put("sameConnection",old===live!!.currentInputConnection).put("storedReadable",ext!=null).put("storedText",ext?.text?.toString()))
     }
    }}
    i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
    ui{safe(300);live!!.onKey(Key(Kind.RESET));val ic=live!!.currentInputConnection;ic.finishComposingText();ic.deleteSurroundingText(1000,1000);ic.commitText("甲乙丙丁",1)}
    i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
    ui{safe(300);"nihao".forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
    waitFor("inline preedit ready"){safe(300);raw()=="nihao"&&resolved.get(live)=="nihao".map(Char::toString)&&!pending.getBoolean(live)}
    i.waitForIdleSync();SystemClock.sleep(100);i.waitForIdleSync()
    val before=ui{text(300)};check(before.contains("ni'hao"))
    stage=kind;val actionNano=SystemClock.elapsedRealtimeNanos()
    if(kind=="touch-focus") {
     safe(300);val root=auto.rootInActiveWindow;check(root?.packageName?.toString()==ctx.packageName+".test")
     val field=checkNotNull(node(root));val bounds=android.graphics.Rect();field.getBoundsInScreen(bounds);check(!bounds.isEmpty)
     val down=SystemClock.uptimeMillis()
     for(action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)){
      ui{safe();check(live!!.currentInputEditorInfo.fieldId in setOf(300,301))}
      val e=android.view.MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,bounds.centerX().toFloat(),bounds.centerY().toFloat(),0);e.source=android.view.InputDevice.SOURCE_TOUCHSCREEN
      try{check(auto.injectInputEvent(e,true))}finally{e.recycle()}
     }
    } else command(if(kind=="restart")"restart"else "second")
    val target=if(kind=="restart")300 else 301
    waitFor("new field composition reset"){safe();live!!.currentInputEditorInfo.fieldId==target&&raw().isEmpty()}
    i.waitForIdleSync();SystemClock.sleep(100);i.waitForIdleSync()
    val targetText=ui{text(target)}
    if(target==301){command("first");waitFor("return to source"){safe();live!!.currentInputEditorInfo.fieldId==300&&raw().isEmpty()};i.waitForIdleSync()}
    val sourceAfter=ui{text(300)}
    command("dump-trace")
    rows.put(JSONObject().put("kind",kind).put("actionNano",actionNano).put("sourceBefore",before).put("targetText",targetText).put("sourceAfter",sourceAfter).put("residual",sourceAfter.contains("ni'hao")).put("hostFile","composition-lifecycle-host-$kind.json"))
   }
   complete=rows.length()==3&&(0 until events.length()).any{events.getJSONObject(it).getString("event")=="finish-view-entry"}
  }catch(t:Throwable){fatal=stage+": "+t.javaClass.simpleName+": "+t.message+"; "+t.stackTrace.take(4).joinToString(";")}
  finally{
   runCatching{ui{live?.observeTestComposition(null);live?.takeIf{it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let{it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}}}.onFailure{fatal+="; cleanup "+it.javaClass.simpleName}
   ui{val edit=prefs.edit().clear();saved.forEach{(k,v)->when(v){is String->edit.putString(k,v);is Boolean->edit.putBoolean(k,v);is Int->edit.putInt(k,v);is Long->edit.putLong(k,v);is Float->edit.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")edit.putStringSet(k,v as Set<String>)}};check(edit.commit());restored=prefs.all==saved;if(restored)check(backup.delete())}
   personalPreserved=hash()==personal
   val failures=(0 until rows.length()).count{rows.getJSONObject(it).getBoolean("residual")}
   File(ctx.getExternalFilesDir(null),"composition-lifecycle/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("complete",true).put("diagnosticComplete",complete&&fatal.isEmpty()).put("passed",complete&&fatal.isEmpty()&&failures==0).put("error",fatal).put("cases",rows).put("failures",failures).put("imeEvents",events).put("settingsPreserved",restored).put("personalDataPreserved",personalPreserved).toString(2))
  }
  check(complete&&fatal.isEmpty()&&restored&&personalPreserved){fatal.ifEmpty{"Incomplete lifecycle diagnostic"}}
 }
}
