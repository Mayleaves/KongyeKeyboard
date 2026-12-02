package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import java.io.File

/** Display glyphs change, raw keys, canonical readings and phonetic selection do not. */
object UmlautDisplayRegression {
    fun run(i:Instrumentation) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext;val prefs=Prefs.of(ctx);val saved=prefs.all.toMap()
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var v:Any?=null;var e:Throwable?=null;i.runOnMainSync {try{v=f()}catch(t:Throwable){e=t}};e?.let {throw it};return v as T}
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+30000;while(SystemClock.uptimeMillis()<end){if(f())return;SystemClock.sleep(40)};error("Timed out: $label")}
        fun all(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {all(v.getChildAt(it))}else emptyList())
        fun views()=WindowInspector.getGlobalWindowViews().flatMap(::all)
        val seq=KongyeIME::class.java.getDeclaredField("seq").apply {isAccessible=true}
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply {isAccessible=true}
        val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply {isAccessible=true}
        val cands=KongyeIME::class.java.getDeclaredField("cands").apply {isAccessible=true}
        val items=CandidateBar::class.java.getDeclaredField("items").apply {isAccessible=true}
        check(HanReadings.display("nv lv lve shi V")=="nü lü lüe shi V")
        check(HanReadings.display("nv'hai").length=="nv'hai".length)
        val choice=CandidatePinyinSelection()
        check(choice.choose("nv",listOf("nv hai")) && choice.selected==listOf("nv"))
        check(choice.matches("nü hai") && choice.undo())
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        var ime:KongyeIME?=null
        try {
            // This is a display/selection test, not a first-model-load benchmark.
            Lexicon.load(ctx);PinyinEngine.initialize(ctx)
            ui {prefs.edit().putBoolean(Prefs.ZH,true).putBoolean(Prefs.FLOAT,false).putString(Prefs.LAYOUT,"26")
                .putBoolean(Prefs.LEARN,false).putBoolean(Prefs.VAULT,false).putBoolean(V3Prefs.STATS_ENABLED,false)
                .putBoolean(V3Prefs.FUZZY_ENABLED,false)
                .putInt(V3Prefs.READINGS,1).putInt(V3Prefs.GLOSS,2).putInt(V3Prefs.PINYIN_POSITION,0).commit()}
            android.os.ParcelFileDescriptor.AutoCloseInputStream(auto.executeShellCommand("am start -W -f 0x10008000 -n com.kongye.keyboard.test/com.kongye.keyboard.TypingFormActivity --ez show_keyboard true --ez bottom true")).use {it.readBytes()}
            SystemClock.sleep(1200);i.waitForIdleSync()
            waitFor("real keyboard"){ui {views().filterIsInstance<KeyboardView>().any {it.isShown&&!it.preview &&
                (it.listener as? KongyeIME)?.currentInputEditorInfo?.packageName==ctx.packageName+".test"}}}
            val live=ui {views().filterIsInstance<KeyboardView>().first {it.isShown&&!it.preview}.listener as KongyeIME};ime=live
            fun type(raw:String) {
                ui {live.onKey(Key(Kind.RESET))}
                // Let the editor acknowledge removal of the previous composing span.
                i.waitForIdleSync();SystemClock.sleep(120)
                ui {raw.forEach {live.onKey(Key(Kind.LETTER,it.toString()))}}
                waitFor("settled $raw"){ui {resolved.get(live)==raw.map(Char::toString)&&!pending.getBoolean(live)}}
                check(ui {(seq.get(live) as List<*>).joinToString("")==raw}) {
                    ui {"Raw sequence changed: expected=$raw actual=${seq.get(live)} resolved=${resolved.get(live)} pending=${pending.get(live)} before=${live.currentInputConnection?.getTextBeforeCursor(20,0)}"}
                }
            }
            for(raw in listOf("nv","lv","lve","nvhai")) {
                type(raw)
                ui {
                    val tab=views().filterIsInstance<PinyinTab>().first {it.isShown}
                    check(tab.contentDescription.toString().contains('ü') && !tab.contentDescription.toString().contains('v'))
                    @Suppress("UNCHECKED_CAST") val native=cands.get(live) as List<Cand>
                    check(native.any {it.py?.contains('v')==true}) {"Canonical readings were rewritten"}
                    val bar=views().filterIsInstance<CandidateBar>().first {it.isShown && it.listener===live}
                    @Suppress("UNCHECKED_CAST") val shown=items.get(bar) as List<CandItem>
                    check(shown.any {it.py?.contains('ü')==true})
                    check(shown.none {it.py?.contains('v')==true})
                }
            }
            type("nv")
            SystemClock.sleep(150)
            val screenshot=checkNotNull(auto.takeScreenshot())
            File(ctx.getExternalFilesDir(null),"umlaut-display.png").outputStream().use {screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};screenshot.recycle()
            ui {prefs.edit().putInt(V3Prefs.PINYIN_POSITION,1).commit()};type("nv")
            ui {check(views().filterIsInstance<CandidateBar>().first {it.isShown&&it.listener===live}.inputSpelling=="nü")}
            ui {prefs.edit().putInt(V3Prefs.PINYIN_POSITION,2).commit()};type("nv")
            waitFor("app composing nü"){ui {live.currentInputConnection?.getTextBeforeCursor(20,0)?.endsWith("nü")==true}}
            ui {
                @Suppress("UNCHECKED_CAST") val native=cands.get(live) as List<Cand>
                live.onCandidate(native.indexOfFirst {it.w=="女"}.also {check(it>=0)})
            }
            waitFor("女 commit"){ui {live.currentInputConnection?.getTextBeforeCursor(20,0)?.endsWith("女")==true}}
            ui {prefs.edit().putInt(V3Prefs.PINYIN_POSITION,0).commit()};type("nvhai");ui {live.onExpand()}
            fun options()=views().filterIsInstance<TextView>().filter {it.isShown && it.contentDescription?.startsWith("选择拼音 ")==true}
            waitFor("nü phonetic option"){ui {options().any {it.text.toString()=="nü"}}}
            ui {check(options().first {it.text.toString()=="nü"}.performClick())}
            waitFor("next syllable after raw nv choice"){ui {options().any {it.text.toString()=="hai"}}}
            ui {check((seq.get(live) as List<*>).joinToString("")=="nvhai");live.onKey(Key(Kind.DEL))}
            waitFor("undo restores nü option"){ui {options().any {it.text.toString()=="nü"}}}
            ui {live.onKey(Key(Kind.ABC));live.onKey(Key(Kind.RESET));live.onKey(Key(Kind.LANG))}
            SystemClock.sleep(200);ui {live.onKey(Key(Kind.LETTER,"v"))}
            waitFor("English literal v"){ui {live.currentInputConnection?.getTextBeforeCursor(20,0)?.endsWith("v",ignoreCase=true)==true}}
            i.sendStatus(0,Bundle().apply {putString("stream","UMLAUT DISPLAY PASSED: nv/lv/lve/nvhai; candidate readings, bubble/inline/app composing, raw v preserved, option selection/undo, 女 commit and English v\n")})
        } finally {
            ui {ime?.onKey(Key(Kind.RESET));val e=prefs.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()}
        }
    }
}
