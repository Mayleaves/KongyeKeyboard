package com.kongye.keyboard

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic phonetic selection: complete words and shorter selectable prefixes coexist. */
object PhoneticPrefixRegression {
    fun run(i:Instrumentation,token:String,authorized:Boolean=false) {
        check(android.os.Build.MODEL.startsWith("sdk_") || authorized)
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        fun hash():String {val f=File(ctx.filesDir,"user_lexicon.txt");return if(f.exists())MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}else "missing"}
        val before=hash();val rows=JSONArray();val failures=JSONArray();var error="";var live:KongyeIME?=null
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var r:Any?=null;var e:Throwable?=null;i.runOnMainSync{try{r=f()}catch(t:Throwable){e=t}};e?.let{throw it};return r as T}
        fun tree(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap{tree(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::tree)
        fun safe(){val info=checkNotNull(live).currentInputEditorInfo;check(info?.packageName==ctx.packageName+".test"&&info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING!=0)}
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+30000;while(SystemClock.uptimeMillis()<end){if(ui(f))return;SystemClock.sleep(30)};error("Timed out: $label")}
        val seq=KongyeIME::class.java.getDeclaredField("seq").apply{isAccessible=true}
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply{isAccessible=true}
        val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply{isAccessible=true}
        val candidates=KongyeIME::class.java.getDeclaredField("cands").apply{isAccessible=true}
        @Suppress("UNCHECKED_CAST") fun words()=candidates.get(live)as List<Cand>
        fun page()=views().filterIsInstance<ExpandedCandidates>().first{it.isShown}
        fun visible():List<String>{val grid=tree(page()).filterIsInstance<CandFlowView>().single();@Suppress("UNCHECKED_CAST") return CandFlowView::class.java.getDeclaredField("items").apply{isAccessible=true}.get(grid)as List<String>}
        fun choose(sound:String)=ui{safe();tree(page()).filterIsInstance<TextView>().first{it.contentDescription=="选择拼音 $sound"}.performClick()}
        fun record(raw:String,stage:String){ui{safe();rows.put(JSONObject().put("input",raw).put("stage",stage).put("rawKeys",seq.get(live).toString()).put("visible",JSONArray(visible()))
            .put("candidates",JSONArray().apply{words().take(120).forEach{put(JSONObject().put("word",it.w).put("reading",it.py).put("n",it.n))}}))}}
        try {
            val model=CandidatePinyinSelection()
            model.restore("nihaozhongguo".map(Char::toString),listOf("ni","hao","zhong"))
            check(model.matches("ni")&&model.matches("ni hao")&&model.matches("ni hao zhong guo"))
            check(!model.matches("li")&&!model.matches("ni hai")&&!model.matches("ni hao zong guo")&&!model.matches(null)&&!model.matches(""))
            check(model.options(listOf("ni","ni hao","ni hao zhong guo"))==listOf("guo"))
            check(model.undo()&&model.options(listOf("ni","ni hao","ni hao zhong guo"))==listOf("zhong"))
            ui {prefs.edit().putBoolean(Prefs.LEARN,false).putBoolean(Prefs.ABBR,true).putBoolean(Prefs.ZH,true).putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.VAULT,false)
                .putString(Prefs.LAYOUT,"26").putBoolean(V3Prefs.STATS_ENABLED,false).putBoolean(V3Prefs.CORRECTION_ENABLED,true)
                .putBoolean(V3Prefs.CORRECT_NEAR,true).putBoolean(V3Prefs.CORRECT_SWAP,true).putBoolean(V3Prefs.CORRECT_EXTRA,false).putBoolean(V3Prefs.CORRECT_MISSING,false)
                .putBoolean(V3Prefs.FUZZY_ENABLED,false).putInt(V3Prefs.PINYIN_POSITION,0).commit()}
            Lexicon.load(ctx);PinyinEngine.initialize(ctx)
            val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true --ei keyboard_delay_ms 0")).use{it.readBytes()}
            waitFor("independent IME"){views().filterIsInstance<KeyboardView>().any{it.isShown&&!it.preview&&(it.listener as? KongyeIME)?.let{v->v.isInputViewShown&&v.currentInputEditorInfo?.packageName==ctx.packageName+".test"}==true}}
            live=ui{views().filterIsInstance<KeyboardView>().first{it.isShown&&!it.preview}.listener as KongyeIME};SpellingAssist.configure(ctx)
            // All labels fixed before the filtering change, including near-miss readings.
            for(f in listOf(listOf("loushu","lou","shu","漏","输"),listOf("nihao","ni","hao","你","好"),listOf("bianji","bian","ji","编","辑"))) {
                val raw=f[0];val keys=raw.map(Char::toString)
                ui{safe();if(views().any{it is ExpandedCandidates&&it.isShown})live!!.onExpand();live!!.onKey(Key(Kind.RESET));raw.forEach{live!!.onKey(Key(Kind.LETTER,it.toString()))}}
                waitFor("$raw settled"){resolved.get(live)==keys&&!pending.getBoolean(live)}
                ui{safe();live!!.onExpand()}
                waitFor("$raw expanded"){views().any{it is ExpandedCandidates&&it.isShown}&&resolved.get(live)==keys&&!pending.getBoolean(live)}
                record(raw,"expanded")
                check(choose(f[1]));record(raw,"first-phonetic")
                check(choose(f[2]));record(raw,"both-phonetics")
                if(raw=="loushu") {
                    // Capture the settled panel, after the app/panel transition.
                    // This delay is screenshot-only, never an input timing fix.
                    SystemClock.sleep(500)
                    i.waitForIdleSync()
                    checkNotNull(auto.takeScreenshot()).also{image->
                        File(ctx.getExternalFilesDir(null),"phonetic-prefix/loushu-selected.png").apply{parentFile?.mkdirs()}.outputStream().use{image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                        image.recycle()
                    }
                }
                ui{safe();if(f[3] !in visible())failures.put("$raw: full phonetic selection removed prefix ${f[3]}")
                    check((seq.get(live)as List<*>)==keys){"Phonetic selection changed raw keys"}
                    check(words().all{c->val sounds=CandidatePinyinSelection().syllables(c.py);val n=minOf(2,sounds.size);n>0&&sounds.take(n)==f.subList(1,3).take(n)}){"Unrelated reading survived filter"}
                    val toggle=tree(page()).filterIsInstance<TextView>().first{it.contentDescription?.startsWith("词/字")==true}
                    check(toggle.performClick());check(f[3] in visible()&&visible().all{it.codePointCount(0,it.length)==1}){"Single-character mode lost matching prefix"}
                    check(toggle.performClick())}
                // Undo phonetic selection must restore the earlier candidate set.
                ui{safe();tree(page()).first{it.contentDescription=="删除"}.performClick()};record(raw,"undo-second-phonetic")
                check(choose(f[2]))
                val index=ui{safe();words().indexOfFirst{it.w==f[3]&&it.n==f[1].length}}
                if(index>=0) {
                    ui{safe();live!!.onCandidate(index)}
                    val suffix=raw.drop(f[1].length).map(Char::toString)
                    waitFor("$raw remaining syllable"){resolved.get(live)==suffix&&!pending.getBoolean(live)}
                    ui{safe();check((seq.get(live)as List<*>)==suffix);val next=words().indexOfFirst{it.w==f[4]&&it.n==suffix.size};check(next>=0);live!!.onCandidate(next)}
                    waitFor("$raw selected text"){safe();(seq.get(live)as List<*>).isEmpty()&&live!!.currentInputConnection?.getTextBeforeCursor(40,0)?.toString()==f[3]+f[4]}
                    ui{safe();repeat(2){live!!.onKey(Key(Kind.DEL))}}
                    waitFor("$raw deleted"){safe();live!!.currentInputConnection?.getTextBeforeCursor(40,0).isNullOrEmpty()}
                    rows.put(JSONObject().put("input",raw).put("stage","partial-pick-complete").put("text",f[3]+f[4]).put("passed",true))
                }
                ui{safe();live!!.onKey(Key(Kind.RESET))};i.waitForIdleSync();SystemClock.sleep(150)
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            ui{live?.takeIf{it.currentInputEditorInfo?.packageName==ctx.packageName+".test"}?.let{it.onKey(Key(Kind.RESET));it.requestHideSelf(0)}
                val e=prefs.edit().clear();saved.forEach{(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};check(e.commit());SpellingAssist.configure(ctx)}
            File(ctx.getExternalFilesDir(null),"phonetic-prefix/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("complete",true).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("error",error).put("passed",error.isEmpty()&&failures.length()==0&&rows.length()==15).put("failures",failures).put("cases",rows)
                .put("settingsPreserved",prefs.all==saved).put("personalDataPreserved",hash()==before).toString(2))
        }
        check(error.isEmpty()&&prefs.all==saved&&hash()==before){error}
    }
}
