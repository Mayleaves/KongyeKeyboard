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

/** Preserve off-editor preedit only across an unchanged same-field restart. */
object RestartCompositionRegression {
 fun run(i:Instrumentation,token:String,authorized:Boolean){
  check(android.os.Build.MODEL.startsWith("sdk_")||authorized){"Physical restart regression requires explicit authorization"}
  val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap();val rows=JSONArray();var fatal="";var live:KongyeIME?=null
  fun hash():String{val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
  val personal=hash()
  @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T{var v:Any?=null;var e:Throwable?=null;i.runOnMainSync{try{v=f()}catch(t:Throwable){e=t}};e?.let{throw it};return v as T}
  fun tree(v:View):List<View> =listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))}else emptyList())
  fun boards()=WindowInspector.getGlobalWindowViews().flatMap(::tree).filterIsInstance<KeyboardView>().filter{it.isShown&&!it.preview}
  fun safe(){val info=checkNotNull(live).currentInputEditorInfo;check(info?.packageName==ctx.packageName+".test"&&info.fieldId==300&&info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)}
  fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+10000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(10)};error("Timed out: $label")}
  val seq=KongyeIME::class.java.getDeclaredField("seq").apply{isAccessible=true}
  val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply{isAccessible=true}
  val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply{isAccessible=true}
  val cands=KongyeIME::class.java.getDeclaredField("cands").apply{isAccessible=true}
  fun raw()=(seq.get(live)as List<*>).joinToString("")
  @Suppress("UNCHECKED_CAST") fun words()=cands.get(live)as List<Cand>
  fun text():String{safe();return checkNotNull(live!!.currentInputConnection.getExtractedText(ExtractedTextRequest(),0)).text.toString()}
  fun ready(s:String){waitFor("candidate $s"){safe();raw()==s&&resolved.get(live)==s.map(Char::toString)&&!pending.getBoolean(live)}}
  val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
  fun shell(s:String){android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(s)).use{it.readBytes()}}
  val backup=File(ctx.filesDir,"composition-restart-settings-restore.bin");check(!backup.exists())
  android.os.Parcel.obtain().let{p->try{p.writeMap(saved);backup.writeBytes(p.marshall())}finally{p.recycle()}}
  try{
   ui{prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.STATS_ENABLED,false).putBoolean(Prefs.ASSOC,false).putBoolean(Prefs.ZH,true).putBoolean(Prefs.ABBR,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.VAULT,false).putString(Prefs.LAYOUT,"26").commit()}
   EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
   for(position in 0..1)for(kind in listOf("unchanged","partial","immediate","rewrite","move","recreate","cancel","options","unavailable")){
    ui{prefs.edit().putInt(V3Prefs.PINYIN_POSITION,position).commit()}
    val previous=ui{live?.currentInputConnection}
    shell("am start -W -f 0x10008000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0"+(if(kind=="unavailable")" --ez reject_surrounding true"else ""))
    waitFor("new editor"){boards().any{(it.listener as? KongyeIME)?.let{v->v.currentInputEditorInfo?.packageName==ctx.packageName+".test"&&v.currentInputEditorInfo?.fieldId==300&&v.currentInputConnection!=null&&v.currentInputConnection!==previous}==true}}
    live=ui{boards().first().listener as KongyeIME}
    i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
    ui{safe();live!!.currentInputConnection.commitText("甲乙丙丁",1)}
    i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
    val input=if(kind=="immediate")"jintian"else "nihao"
    ui{safe();input.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
    if(kind!="immediate")ready(input)
    if(kind=="partial"){
     ui{safe();live!!.onExpand()};waitFor("partial ni"){safe();!pending.getBoolean(live)&&words().any{it.w=="你"&&it.n==2}}
     ui{safe();live!!.onCandidate(words().indexOfFirst{it.w=="你"&&it.n==2})};ready("hao")
    }
    val before=ui{safe();raw()};val optionsBefore=ui{live!!.currentInputEditorInfo.imeOptions};val pendingAtRequest=ui{pending.getBoolean(live)}
    if(kind=="cancel")ui{safe();live!!.onKey(Key(Kind.RESET))}
    val old=ui{live!!.currentInputConnection}
    val command=when(kind){"rewrite"->"rewrite-restart";"move"->"move-restart";"options"->"options-restart";"recreate"->"recreate";else->"restart"}
    shell("am start -W -f 0x20000000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --es fixture_command $command")
    waitFor("rebound editor"){val info=live!!.currentInputEditorInfo;info?.packageName==ctx.packageName+".test"&&info.fieldId==300&&live!!.currentInputConnection!=null&&live!!.currentInputConnection!==old}
    i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
    val after=ui{safe();raw()};val optionsAfter=ui{live!!.currentInputEditorInfo.imeOptions};val host=ui{text()};val preserve=kind in listOf("unchanged","partial","immediate");var committed=""
    if(preserve&&after==before){ready(before);ui{safe();live!!.onKey(Key(Kind.SPACE))};waitFor("retained composition committed"){safe();raw().isEmpty()};committed=ui{text()}}
    val expectedText=if(kind=="rewrite")"新甲乙丙"else "甲乙丙丁"
    val target=if(kind=="immediate")"今天"else "你好"
    rows.put(JSONObject().put("position",position).put("kind",kind).put("rawBefore",before).put("rawAfter",after).put("pendingAtRequest",pendingAtRequest).put("optionsBefore",optionsBefore).put("optionsAfter",optionsAfter).put("hostAfterRestart",host).put("committed",committed).put("passed",if(preserve)after==before&&host==expectedText&&committed==expectedText+target else after.isEmpty()&&host==expectedText&&(kind!="options"||optionsBefore!=optionsAfter)))
   }
  }catch(t:Throwable){fatal=t.javaClass.simpleName+": "+t.message+"; "+t.stackTrace.take(4).joinToString(";")}
  finally{
   runCatching{ui{live?.takeIf{it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let{it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}}}.onFailure{fatal+="; cleanup "+it.javaClass.simpleName}
   ui{val e=prefs.edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};check(e.commit());if(prefs.all==saved)check(backup.delete())}
   val failures=(0 until rows.length()).count{!rows.getJSONObject(it).getBoolean("passed")}
   File(ctx.getExternalFilesDir(null),"composition-restart/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("complete",true).put("physicalUiAuthorized",authorized).put("passed",fatal.isEmpty()&&rows.length()==18&&failures==0).put("error",fatal).put("cases",rows).put("failures",failures).put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash()==personal).toString(2))
  }
  check(fatal.isEmpty()&&rows.length()==18&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&prefs.all==saved&&hash()==personal){fatal.ifEmpty{"Unchanged same-field restart dropped preedit"}}
 }
}
