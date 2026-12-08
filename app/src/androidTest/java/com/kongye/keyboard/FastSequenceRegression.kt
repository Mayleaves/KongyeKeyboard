package com.kongye.keyboard
import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Continuous A/commit/delete/B without a quiet interval inside the pair. */
object FastSequenceRegression {
 fun run(i:Instrumentation,token:String,authorized:Boolean){
  check(android.os.Build.MODEL.startsWith("sdk_")||authorized)
  val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap();val rows=JSONArray();val controls=JSONArray();val motionCases=JSONArray();val trace=JSONArray();var error="";var live:KongyeIME?=null;var stage="setup"
  fun digest():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
  val personal=digest()
  val restoreFile=File(ctx.filesDir,"fast-sequence-settings-restore.bin")
  val changedKeys=listOf(Prefs.LEARN,V3Prefs.STATS_ENABLED,Prefs.ASSOC,Prefs.ZH,Prefs.ABBR,Prefs.FLOAT,Prefs.VAULT,Prefs.LAYOUT,V3Prefs.PINYIN_POSITION)
  check(!restoreFile.exists()){"An interrupted test has a pending settings backup; restore it before rerunning"}
  android.os.Parcel.obtain().let{p->try{p.writeMap(saved.filterKeys{it in changedKeys});restoreFile.writeBytes(p.marshall())}finally{p.recycle()}}

  @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T{var v:Any?=null;var e:Throwable?=null;i.runOnMainSync{try{v=f()}catch(t:Throwable){e=t}};e?.let{throw it};return v as T}
  fun tree(v:View):List<View> =listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))}else emptyList())
  fun keyboards()=WindowInspector.getGlobalWindowViews().flatMap(::tree).filterIsInstance<KeyboardView>().filter{it.isShown&&!it.preview}
  fun safe(){val info=checkNotNull(live).currentInputEditorInfo;check(info?.packageName==ctx.packageName+".test"&&info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)}
  fun waitFor(name:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+10000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(10)};error("Timed out: $name")}
  val seq=KongyeIME::class.java.getDeclaredField("seq").apply{isAccessible=true};val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply{isAccessible=true};val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply{isAccessible=true};val cands=KongyeIME::class.java.getDeclaredField("cands").apply{isAccessible=true}
  fun raw()=(seq.get(live)as List<*>).joinToString("")
  @Suppress("UNCHECKED_CAST") fun words()=cands.get(live)as List<Cand>
  fun type(raw:String){safe();raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
  val keyboardRows=KeyboardView::class.java.getDeclaredField("rows").apply{isAccessible=true}
  fun motionType(text:String,overlap:Boolean){
   safe();val board=keyboards().first{it.listener===live}
   @Suppress("UNCHECKED_CAST") val keys=(keyboardRows.get(board)as List<Row>).flatMap{it.keys}.filter{it.kind==Kind.LETTER}.associateBy{it.letters}
   fun send(action:Int,letters:List<Char>){
    val now=SystemClock.uptimeMillis()
    val properties=letters.mapIndexed{n,_->android.view.MotionEvent.PointerProperties().apply{id=if(n==0)7 else 11;toolType=android.view.MotionEvent.TOOL_TYPE_FINGER}}.toTypedArray()
    val coords=letters.map{c->val key=keys.getValue(c.toString());android.view.MotionEvent.PointerCoords().apply{x=key.rect.centerX();y=key.rect.centerY();pressure=1f;size=.1f}}.toTypedArray()
    val event=android.view.MotionEvent.obtain(now,now,action,letters.size,properties,coords,0,0,1f,1f,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0)
    try{check(board.onTouchEvent(event))}finally{event.recycle()}
   }
   for(group in text.chunked(if(overlap)3 else 1)){
    send(android.view.MotionEvent.ACTION_DOWN,listOf(group[0]))
    for(c in group.drop(1)){send(android.view.MotionEvent.ACTION_POINTER_DOWN or (1 shl 8),listOf(group[0],c));send(android.view.MotionEvent.ACTION_POINTER_UP or (1 shl 8),listOf(group[0],c))}
    send(android.view.MotionEvent.ACTION_UP,listOf(group[0]))
   }
  }
  val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
  try{
   ui{prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.STATS_ENABLED,false).putBoolean(Prefs.ASSOC,false).putBoolean(Prefs.ZH,true).putBoolean(Prefs.ABBR,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.VAULT,false).putString(Prefs.LAYOUT,"26").putInt(V3Prefs.PINYIN_POSITION,0).commit()}
   EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
   android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand("am start -W -f 0x10008000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0")).use{it.readBytes()}
   waitFor("synthetic keyboard"){keyboards().any{(it.listener as? KongyeIME)?.currentInputEditorInfo?.packageName==ctx.packageName+".test"}}
   live=ui{keyboards().first().listener as KongyeIME}
   ui{safe();live!!.observeTestComposition{event,data->if(trace.length()<3000)trace.put(JSONObject().put("at",SystemClock.uptimeMillis()).put("stage",stage).put("event",event).put("data",JSONArray(data.toList())).put("raw",raw()).put("stack",Thread.currentThread().stackTrace.filter{it.className==KongyeIME::class.java.name}.take(5).joinToString(";")))}}
   val cases=listOf(arrayOf("nihao","你好","shuru"),arrayOf("jintian","今天","mingtian"))
   for(injected in listOf(false,true))for(gap in if(injected)listOf(0L)else listOf(0L,16L,50L,150L))for(tap in listOf(false,true))for(deleteA in listOf(false,true))for((a,text,b)in cases){
    stage="prepare-$a-$b-$gap-$tap-$deleteA-$injected"
    ui{safe();live!!.onKey(Key(Kind.RESET));live!!.currentInputConnection.finishComposingText();live!!.currentInputConnection.deleteSurroundingText(1000,1000)}
    i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
    ui{type(a)};waitFor("A ready"){safe();raw()==a&&resolved.get(live)==a.map(Char::toString)&&!pending.getBoolean(live)}
    ui{safe();check(words().first().w==text);if(tap)live!!.onCandidate(0)else live!!.onKey(Key(Kind.SPACE));if(deleteA)repeat(text.length){live!!.onKey(Key(Kind.DEL))};stage="B-$a-$b-$gap-$tap-$deleteA-$injected";if(gap==0L){type(b);if(injected)live!!.onUpdateSelection(if(deleteA)text.length else 0,if(deleteA)text.length else 0,if(deleteA)0 else text.length,if(deleteA)0 else text.length,-1,-1)}}
    if(gap>0){SystemClock.sleep(gap);ui{type(b)}}
    SystemClock.sleep(250);i.waitForIdleSync()
    val observed=ui{safe();raw()};val before=ui{live!!.currentInputConnection.getTextBeforeCursor(100,0)?.toString().orEmpty()};var committed=""
    if(observed==b){waitFor("B ready"){safe();resolved.get(live)==b.map(Char::toString)&&!pending.getBoolean(live)};ui{live!!.onKey(Key(Kind.SPACE))};waitFor("B committed"){safe();raw().isEmpty()};committed=ui{live!!.currentInputConnection.getTextBeforeCursor(100,0)?.toString().orEmpty()}}
    val target=if(b=="shuru")"输入"else "明天"
    rows.put(JSONObject().put("a",a).put("b",b).put("gapMs",gap).put("tap",tap).put("deleteA",deleteA).put("controlledLateCallback",injected).put("observedRaw",observed).put("editorBeforeCommit",before).put("committed",committed).put("passed",observed==b&&before==(if(deleteA)"" else text)&&committed==(if(deleteA)"" else text)+target))
   }
   // Repeat zero-gap handoff via production single/overlapping-finger touch events.
   for(overlap in listOf(false,true))for(deleteA in listOf(false,true))for((a,text,b)in cases){
    stage="motion-prepare-$a-$b-$overlap-$deleteA"
    ui{safe();live!!.onKey(Key(Kind.RESET));live!!.currentInputConnection.finishComposingText();live!!.currentInputConnection.deleteSurroundingText(1000,1000)}
    i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
    ui{motionType(a,overlap)};waitFor("motion A ready"){raw()==a&&resolved.get(live)==a.map(Char::toString)&&!pending.getBoolean(live)}
    var dispatchMs=0.0
    ui{safe();check(words().first().w==text);live!!.onCandidate(0);if(deleteA)repeat(text.length){live!!.onKey(Key(Kind.DEL))};stage="motion-B-$a-$b-$overlap-$deleteA";val start=SystemClock.elapsedRealtimeNanos();motionType(b,overlap);dispatchMs=(SystemClock.elapsedRealtimeNanos()-start)/1e6}
    SystemClock.sleep(250);i.waitForIdleSync()
    val observed=ui{safe();raw()};val before=ui{live!!.currentInputConnection.getTextBeforeCursor(100,0)?.toString().orEmpty()};var committed=""
    if(observed==b){waitFor("motion B ready"){resolved.get(live)==b.map(Char::toString)&&!pending.getBoolean(live)};ui{live!!.onKey(Key(Kind.SPACE))};waitFor("motion B committed"){raw().isEmpty()};committed=ui{live!!.currentInputConnection.getTextBeforeCursor(100,0)?.toString().orEmpty()}}
    val target=if(b=="shuru")"输入"else "明天"
    motionCases.put(JSONObject().put("a",a).put("b",b).put("overlap",overlap).put("deleteA",deleteA).put("gapMs",0).put("dispatchMs",dispatchMs).put("observedRaw",observed).put("committed",committed).put("passed",observed==b&&before==(if(deleteA)"" else text)&&committed==(if(deleteA)"" else text)+target))
   }
   // Moving the real editor selection must still cancel off-editor pinyin.
   for(range in listOf(false,true)) {
    stage="real-editor-move-$range"
    ui{safe();live!!.onKey(Key(Kind.RESET));live!!.currentInputConnection.finishComposingText();live!!.currentInputConnection.deleteSurroundingText(1000,1000);live!!.currentInputConnection.commitText("甲乙丙丁",1)}
    i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
    ui{type("nihao")};waitFor("move composition ready"){raw()=="nihao"&&resolved.get(live)=="nihao".map(Char::toString)&&!pending.getBoolean(live)}
    ui{safe();check(live!!.currentInputConnection.setSelection(1,if(range)3 else 1))}
    waitFor("actual editor move cancels"){raw().isEmpty()}
    val selected=ui{live!!.currentInputConnection.getSelectedText(0)?.toString().orEmpty()}
    controls.put(JSONObject().put("kind",if(range)"selection-range" else "caret-move").put("passed",selected==(if(range)"乙丙" else "")))
   }
   // A notification for an intermediate selection is stale if the editor has
   // already returned to the anchor. It must not discard the current input.
   stage="stale-intermediate-selection"
   ui{safe();live!!.onKey(Key(Kind.RESET));live!!.currentInputConnection.setSelection(4,4)}
   i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
   ui{type("shuru");live!!.onUpdateSelection(4,4,2,2,-1,-1)}
   SystemClock.sleep(250);i.waitForIdleSync()
   controls.put(JSONObject().put("kind","stale-intermediate-selection").put("passed",ui{raw()=="shuru"}))
  }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
  finally{
   runCatching{ui{live?.observeTestComposition(null);live?.takeIf{it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let{it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}}}.onFailure{error+="; cleanup: "+it.javaClass.simpleName}
   ui{val e=prefs.edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};check(e.commit());if(prefs.all==saved)check(restoreFile.delete())}
   val failures=(0 until rows.length()).count{!rows.getJSONObject(it).getBoolean("passed")}
   File(ctx.getExternalFilesDir(null),"fast-sequence/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("passed",error.isEmpty()&&rows.length()==40&&failures==0&&motionCases.length()==8&&(0 until motionCases.length()).all{motionCases.getJSONObject(it).getBoolean("passed")}&&controls.length()==3&&(0 until controls.length()).all{controls.getJSONObject(it).getBoolean("passed")}).put("error",error).put("failures",failures).put("cases",rows).put("controls",controls).put("motionCases",motionCases).put("trace",trace).put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",digest()==personal).toString(2))
  }
  check(error.isEmpty()&&rows.length()==40&&(0 until rows.length()).all{rows.getJSONObject(it).getBoolean("passed")}&&motionCases.length()==8&&(0 until motionCases.length()).all{motionCases.getJSONObject(it).getBoolean("passed")}&&controls.length()==3&&(0 until controls.length()).all{controls.getJSONObject(it).getBoolean("passed")}&&prefs.all==saved&&digest()==personal){error.ifEmpty{"Continuous composition lost input; see trace"}}
 }
}
