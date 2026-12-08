package com.kongye.keyboard

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Emulator-only real editor checks for all three pinyin presentation positions. */
object CompositionBoundaryRegression {
    fun run(i:Instrumentation,token:String) {
        check(android.os.Build.MODEL.startsWith("sdk_")){"Use the dedicated emulator; no phone settings are modified"}
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        val cases=JSONArray();val lifecycle=JSONArray();var activeCase="";var fatal="";var live:KongyeIME?=null
        fun digest():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}else "missing"}
        val personal=digest()
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var value:Any?=null;var failure:Throwable?=null;i.runOnMainSync{try{value=f()}catch(t:Throwable){failure=t}};failure?.let{throw it};return value as T}
        fun tree(v:View):List<View> =listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))}else emptyList())
        fun keyboards()=WindowInspector.getGlobalWindowViews().flatMap(::tree).filterIsInstance<KeyboardView>().filter{it.isShown&&!it.preview}
        fun safe(field:Int=300){val info=checkNotNull(live).currentInputEditorInfo;check(info?.packageName==ctx.packageName+".test"&&info.fieldId==field&&info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)}
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+10000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(10)};error("Timed out: $label")}
        val seq=KongyeIME::class.java.getDeclaredField("seq").apply{isAccessible=true}
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply{isAccessible=true}
        val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply{isAccessible=true}
        val cands=KongyeIME::class.java.getDeclaredField("cands").apply{isAccessible=true}
        val inlineConnection=KongyeIME::class.java.getDeclaredField("appComposingConnection").apply{isAccessible=true}
        fun raw()=(seq.get(live)as List<*>).joinToString("")
        @Suppress("UNCHECKED_CAST") fun words()=cands.get(live)as List<Cand>
        fun snapshot(field:Int=300):JSONObject {safe(field);val e=checkNotNull(live!!.currentInputConnection.getExtractedText(ExtractedTextRequest(),0));check(e.startOffset==0);return JSONObject().put("text",e.text.toString()).put("start",e.selectionStart).put("end",e.selectionEnd)}
        fun type(text:String,field:Int=300){safe(field);text.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
        fun ready(text:String,field:Int=300){waitFor("ready $text"){safe(field);raw()==text&&resolved.get(live)==text.map(Char::toString)&&!pending.getBoolean(live)}}
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun shell(command:String){android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand(command)).use{it.readBytes()}}
        fun command(action:String){shell("am start -W -f 0x20000000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --es fixture_command $action"+if(action=="second")" --ez seed_second true" else "")}
        fun prepare(position:Int){
            if(ui{live!!.currentInputEditorInfo?.fieldId}!=300){command("first");waitFor("first editor"){live!!.currentInputEditorInfo?.fieldId==300}}
            ui{safe();live!!.onKey(Key(Kind.RESET));prefs.edit().putInt(V3Prefs.PINYIN_POSITION,position).commit();val ic=live!!.currentInputConnection;ic.finishComposingText();ic.deleteSurroundingText(1000,1000);ic.commitText("甲乙丙丁",1)}
            i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
        }
        fun case(kind:String,position:Int,body:(JSONObject)->Unit){val row=JSONObject().put("kind",kind).put("position",position);activeCase="$kind:$position";try{prepare(position);body(row);row.put("passed",true)}catch(t:Throwable){row.put("passed",false).put("error",t.javaClass.simpleName+": "+t.message);runCatching{row.put("after",ui{snapshot()}).put("raw",ui{raw()})}};cases.put(row)}
        val backup=File(ctx.filesDir,"composition-boundaries-settings-restore.bin")
        check(!backup.exists()){"Previous boundary test has an unrestored settings backup"}
        android.os.Parcel.obtain().let{p->try{p.writeMap(saved);backup.writeBytes(p.marshall())}finally{p.recycle()}}
        try {
            ui{prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(V3Prefs.STATS_ENABLED,false).putBoolean(Prefs.ASSOC,false).putBoolean(Prefs.ZH,true).putBoolean(Prefs.ABBR,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.VAULT,false).putString(Prefs.LAYOUT,"26").putBoolean(V3Prefs.COMPOSE_RESTORE,true).commit()}
            EngineStartup.start(ctx);EngineStartup.awaitCandidates(listOf("mno"),false){true}
            shell("am start -W -f 0x10008000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez two_fields true --ez bottom true --ei keyboard_delay_ms 0")
            waitFor("independent IME"){keyboards().any{(it.listener as? KongyeIME)?.currentInputEditorInfo?.packageName==ctx.packageName+".test"}}
            live=ui{keyboards().first().listener as KongyeIME}
            ui{safe();live!!.observeTestComposition{event,_->
                if(event=="reset"&&activeCase.endsWith(":2")&&(activeCase.startsWith("editor-")||activeCase.startsWith("partial-"))) {
                    val old=inlineConnection.get(live)as? android.view.inputmethod.InputConnection
                    val extracted=old?.getExtractedText(ExtractedTextRequest(),0)
                    lifecycle.put(JSONObject().put("case",activeCase).put("raw",raw()).put("field",live!!.currentInputEditorInfo?.fieldId).put("sameConnection",old===live!!.currentInputConnection).put("storedConnection",old!=null).put("extracted",extracted?.text?.toString()))
                }
            }}
            for(position in 0..2) {
                for(range in listOf(false,true))case(if(range)"selection-range"else "caret-move",position){row->
                    ui{type("nihao")};ready("nihao");SystemClock.sleep(100);i.waitForIdleSync()
                    row.put("before",ui{snapshot()})
                    ui{safe();check(live!!.currentInputConnection.setSelection(1,if(range)3 else 1))}
                    waitFor("move cancels composition"){raw().isEmpty()};i.waitForIdleSync()
                    val after=ui{snapshot()};row.put("after",after)
                    check(after.getString("text")=="甲乙丙丁"&&after.getInt("start")==1&&after.getInt("end")==if(range)3 else 1){"Clearing inline pinyin changed editor selection"}
                }
                case("partial-pick-backspace",position){row->
                    ui{type("nihao")};ready("nihao")
                    ui{safe();live!!.onExpand()};waitFor("partial candidate"){resolved.get(live)=="nihao".map(Char::toString)&&!pending.getBoolean(live)&&words().any{it.w=="你"&&it.n==2}}
                    ui{safe();live!!.onCandidate(words().indexOfFirst{it.w=="你"&&it.n==2})}
                    ready("hao");ui{safe();live!!.onKey(Key(Kind.DEL))};ready("nihao")
                    ui{safe();live!!.onKey(Key(Kind.SPACE))};waitFor("partial restored committed"){raw().isEmpty()}
                    val after=ui{snapshot()};row.put("after",after);check(after.getString("text")=="甲乙丙丁你好")
                }
                case("editor-switch",position){row->
                    ui{type("nihao")};ready("nihao")
                    command("second");waitFor("second editor"){live!!.currentInputEditorInfo?.fieldId==301&&raw().isEmpty()}
                    ui{type("shuru",301)};ready("shuru",301);ui{safe(301);live!!.onKey(Key(Kind.SPACE))}
                    waitFor("second committed"){safe(301);raw().isEmpty()};val second=ui{snapshot(301)};row.put("second",second)
                    command("first");waitFor("first restored"){live!!.currentInputEditorInfo?.fieldId==300&&raw().isEmpty()}
                    val first=ui{snapshot()};row.put("first",first);check(second.getString("text")=="乙框保留输入"&&first.getString("text")=="甲乙丙丁")
                }
                case("editor-restart",position){row->
                    ui{type("nihao")};ready("nihao");val beforeRestart=ui{live!!.currentInputConnection};command("restart")
                    waitFor("restart delivered to new connection"){live!!.currentInputConnection!=null&&live!!.currentInputConnection!==beforeRestart}
                    if(position in 0..1) {
                        // 4.2.20 intentionally retains unchanged off-editor preedit.
                        // Explicit cancellation, rather than restart itself, starts a new word.
                        waitFor("restart retains previous composition"){safe();raw()=="nihao"}
                        ui{safe();live!!.onKey(Key(Kind.RESET))}
                    } else waitFor("restart clears inline composition"){safe();raw().isEmpty()}
                    ui{type("shuru")};ready("shuru");ui{safe();live!!.onKey(Key(Kind.SPACE))};waitFor("restart new composition committed"){raw().isEmpty()}
                    val after=ui{snapshot()};row.put("after",after);check(after.getString("text")=="甲乙丙丁输入")
                }
            }
            // Preview is inserted in the middle of existing text. Selection
            // endpoints after/inside it must be mapped when that preview is removed.
            for(scenario in 0..3)case("inline-selection-mapping-$scenario",2){row->
                ui{safe();check(live!!.currentInputConnection.setSelection(2,2))}
                i.waitForIdleSync();SystemClock.sleep(100);i.waitForIdleSync()
                ui{type("nihao")};ready("nihao");SystemClock.sleep(100);i.waitForIdleSync()
                val before=ui{snapshot()};row.put("before",before)
                val length=before.getString("text").length
                val a=if(scenario==0)length else if(scenario==3)3 else 1
                val b=when(scenario){0,1->length;2->4;else->4}
                ui{safe();check(live!!.currentInputConnection.setSelection(a,b))}
                waitFor("mapped selection cancels"){raw().isEmpty()};i.waitForIdleSync()
                val after=ui{snapshot()};row.put("after",after)
                val expectedStart=when(scenario){0->4;3->2;else->1}
                val expectedEnd=if(scenario<2)4 else 2
                check(after.getString("text")=="甲乙丙丁"&&after.getInt("start")==expectedStart&&after.getInt("end")==expectedEnd){"Incorrect selection mapping around removed preview"}
            }
            case("application-replaced-preview",2){row->
                ui{type("nihao")};ready("nihao");SystemClock.sleep(100);i.waitForIdleSync()
                ui{safe();live!!.currentInputConnection.commitText("替换",1)}
                waitFor("external replacement cancels old composition"){raw().isEmpty()};i.waitForIdleSync()
                val after=ui{snapshot()};row.put("after",after)
                check(after.getString("text")=="甲乙丙丁替换"&&after.getInt("start")==6&&after.getInt("end")==6){"Application replacement was removed"}
            }
            val beforeReject=ui{live!!.currentInputConnection}
            shell("am start -W -f 0x10008000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez reject_composition true --ez bottom true --ei keyboard_delay_ms 0")
            waitFor("rejecting synthetic host"){live!!.currentInputConnection!==beforeReject&&keyboards().any{(it.listener as? KongyeIME)?.currentInputEditorInfo?.packageName==ctx.packageName+".test"}}
            i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
            case("rejected-inline-preview",2){row->
                ui{safe();val ic=live!!.currentInputConnection;ic.deleteSurroundingText(1000,1000);ic.commitText("甲乙丙丁ni'hao",1);ic.setSelection(4,4)}
                i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
                ui{type("nihao")};ready("nihao");SystemClock.sleep(100);i.waitForIdleSync()
                row.put("before",ui{snapshot()});ui{safe();live!!.currentInputConnection.setSelection(1,1)}
                waitFor("rejected preview cancelled"){raw().isEmpty()};i.waitForIdleSync()
                val after=ui{snapshot()};row.put("after",after)
                check(after.getString("text")=="甲乙丙丁ni'hao"&&after.getInt("start")==1&&after.getInt("end")==1){"Rejected preview removed original editor text"}
            }
            val beforeRejectClear=ui{live!!.currentInputConnection}
            shell("am start -W -f 0x10008000 -n ${ctx.packageName}.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez reject_clear true --ez bottom true --ei keyboard_delay_ms 0")
            waitFor("host rejecting preview removal"){live!!.currentInputConnection!==beforeRejectClear&&keyboards().any{(it.listener as? KongyeIME)?.currentInputEditorInfo?.packageName==ctx.packageName+".test"}}
            i.waitForIdleSync();SystemClock.sleep(150);i.waitForIdleSync()
            case("host-rejects-preview-removal",2){row->
                ui{type("nihao")};ready("nihao");SystemClock.sleep(100);i.waitForIdleSync()
                ui{safe();live!!.currentInputConnection.setSelection(1,1)}
                waitFor("rejected removal cancels composition"){raw().isEmpty()};i.waitForIdleSync()
                // Even when removal is rejected, finish the composing span so a
                // later ordinary insertion cannot replace unrelated preedit text.
                ui{safe();live!!.currentInputConnection.commitText("续",1)};i.waitForIdleSync()
                val after=ui{snapshot()};row.put("after",after)
                check(after.getString("text")=="甲续乙丙丁ni'hao"&&after.getInt("start")==2&&after.getInt("end")==2){"Rejected cleanup left a live composing span"}
            }
        }catch(t:Throwable){fatal=t.javaClass.simpleName+": "+t.message}
        finally {
            runCatching{ui{live?.observeTestComposition(null);live?.takeIf{it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let{it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}}}.onFailure{fatal+="; cleanup "+it.javaClass.simpleName}
            ui{val e=prefs.edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST") e.putStringSet(k,v as Set<String>)}};check(e.commit());if(prefs.all==saved)check(backup.delete())}
            val failures=(0 until cases.length()).count{!cases.getJSONObject(it).getBoolean("passed")}
            File(ctx.getExternalFilesDir(null),"composition-boundaries/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName).put("complete",true).put("passed",fatal.isEmpty()&&cases.length()==22&&failures==0).put("error",fatal).put("cases",cases).put("lifecycle",lifecycle).put("failures",failures).put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",digest()==personal).toString(2))
        }
        check(fatal.isEmpty()&&cases.length()==22&&(0 until cases.length()).all{cases.getJSONObject(it).getBoolean("passed")}&&prefs.all==saved&&digest()==personal){fatal.ifEmpty{"Composition boundary failure; see results.json"}}
    }
}
