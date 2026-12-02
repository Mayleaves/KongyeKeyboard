package com.kongye.keyboard

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.inspector.WindowInspector
import java.io.File

/** Separate instrumentation processes check actual persistence; dedicated emulator only. */
object PhraseLearningRegression {
    fun run(i:Instrumentation,phase:String) {
        check(android.os.Build.MODEL.startsWith("sdk_"))
        val ctx=i.targetContext;val p=Prefs.of(ctx)
        val folder=File(ctx.getExternalFilesDir(null),"phrase-learning").apply {mkdirs()}
        val backup=File(folder,"personal-before.txt");val marker=File(folder,"restore-needed")
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        Lexicon.load(ctx);PinyinEngine.initialize(ctx)
        if(phase=="reload" || phase=="restore") {
            check(marker.exists()&&backup.exists()) {"Missing isolated-test backup"}
            val oldLearning=Lexicon.learningEnabled
            try {
                if(phase=="reload") {
                    check(marker.readText()!=android.os.Process.myPid().toString()) {"Persistence check reused the learning process"}
                    Lexicon.learningEnabled=true
                    check(File(ctx.filesDir,"user_lexicon.txt").readText().contains("P\t花漾四季\thua'yang'si'ji\t"))
                    for(raw in listOf("huayangsiji","hysj","hua'yang'si'ji"))
                        check(PinyinEngine.candidates(raw.map(Char::toString)).first().w=="花漾四季") {"Restart lost $raw"}
                    report("Fresh process loaded 花漾四季 first for full spelling, initials and manual boundaries")
                }
            } finally {
                Lexicon.restoreBackupText(ctx,backup.readText());Lexicon.learningEnabled=oldLearning
                check(Lexicon.backupText()==backup.readText());marker.delete()
                report("Personal learning fixture restored after $phase")
            }
            return
        }
        check(phase=="learn"&&!marker.exists()) {"Finish previous fixture cleanup before running"}
        Lexicon.flushUserWrites();backup.writeText(Lexicon.backupText());marker.writeText(android.os.Process.myPid().toString())
        val saved=p.all.toMap();val oldLearning=Lexicon.learningEnabled
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        auto.serviceInfo=auto.serviceInfo.apply {flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS}
        @Suppress("UNCHECKED_CAST") fun <T> ui(f:()->T):T {var value:Any?=null;var error:Throwable?=null;i.runOnMainSync {try{value=f()}catch(t:Throwable){error=t}};error?.let {throw it};return value as T}
        fun tree(n:Node?):List<Node> = if(n==null)emptyList() else listOf(n)+(0 until n.childCount).flatMap {tree(n.getChild(it))}
        fun nodes():List<Node>{auto.clearCache();return auto.windows.flatMap {tree(it.root)}}
        fun waitFor(label:String,f:()->Boolean){val end=SystemClock.uptimeMillis()+20000;while(SystemClock.uptimeMillis()<end){if(f())return;SystemClock.sleep(50)};error("Timed out: $label")}
        fun views(v:View):List<View> = listOf(v)+(if(v is ViewGroup)(0 until v.childCount).flatMap {views(v.getChildAt(it))} else emptyList())
        fun keyboard()=WindowInspector.getGlobalWindowViews().flatMap(::views).filterIsInstance<KeyboardView>().firstOrNull {it.isShown&&!it.preview}
        val cands=KongyeIME::class.java.getDeclaredField("cands").apply {isAccessible=true}
        val resolved=KongyeIME::class.java.getDeclaredField("resolvedKeys").apply {isAccessible=true}
        val pending=KongyeIME::class.java.getDeclaredField("candidatesPending").apply {isAccessible=true}
        val seq=KongyeIME::class.java.getDeclaredField("seq").apply {isAccessible=true}
        val learnField=KongyeIME::class.java.getDeclaredField("learnField").apply {isAccessible=true}
        var success=false
        try {
            Lexicon.restoreBackupText(ctx,"");Lexicon.learningEnabled=true
            ui {p.edit().putBoolean(Prefs.LEARN,true).putBoolean(Prefs.ZH,true).putString(Prefs.LAYOUT,"26")
                .putBoolean(Prefs.FLOAT,false).putBoolean(Prefs.VAULT,false).putBoolean(Prefs.ASSOC,false)
                .putBoolean(V3Prefs.STATS_ENABLED,false).putBoolean(V3Prefs.MIXED,false).commit()}
            val intent=Intent().setClassName(ctx.packageName+".test","com.kongye.keyboard.TypingFormActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("learning",true).putExtra("show_keyboard",true).putExtra("bottom",true)
            i.context.startActivity(intent)
            // An already visible IME can belong to the editor being replaced.
            // Wait for the newly launched test field and its delayed show request
            // before sending letters; onStartInput otherwise clears that input.
            waitFor("focused test editor"){nodes().any {it.contentDescription?.toString()=="独立输入测试框" && it.isFocused}}
            i.waitForIdleSync();SystemClock.sleep(800)
            waitFor("real IME"){ui {
                val current=keyboard()?.listener as? KongyeIME
                current!=null && current.isInputViewShown && current.currentInputConnection!=null &&
                    current.currentInputEditorInfo?.packageName==ctx.packageName+".test"
            }}
            val ime=ui {keyboard()!!.listener as KongyeIME}
            fun type(raw:String) {
                ui {ime.onKey(Key(Kind.RESET))}
                for(c in raw)ui {ime.onKey(Key(Kind.LETTER,c.toString()))}
                try {waitFor("settled $raw"){ui {resolved.get(ime)==raw.map(Char::toString)&&!pending.getBoolean(ime)}}}
                catch(t:Throwable){report(ui {"Unsettled $raw: keys=${seq.get(ime)}, resolved=${resolved.get(ime)}, pending=${pending.getBoolean(ime)}"});throw t}
            }
            @Suppress("UNCHECKED_CAST") fun candidates()=ui {(cands.get(ime) as List<Cand>).toList()}
            fun choose(word:String) {
                if(candidates().none {it.w==word}) {
                    ui {ime.onExpand()}
                    waitFor("expanded $word"){candidates().any {it.w==word}&&!ui {pending.getBoolean(ime)}}
                }
                val index=candidates().indexOfFirst {it.w==word};check(index>=0)
                report("Selecting $word at $index with ${candidates()[index].py}")
                ui {ime.onCandidate(index)}
                waitFor("remaining after $word"){ui {!(seq.get(ime) as List<*>).isNotEmpty()||!pending.getBoolean(ime)}}
            }
            type("nihao");val before=Lexicon.backupText();ui {ime.onKey(Key(Kind.SPACE))}
            check(Lexicon.backupText()==before) {"Automatic first candidate was learned"}
            type("huayangsiji")
            choose("花");choose("漾")
            check(!Lexicon.backupText().contains("花漾四季")) {"Incomplete composition learned too early"}
            choose("四季")
            waitFor("whole phrase learned"){Lexicon.backupText().contains("P\t花漾四季\thua'yang'si'ji\t")}
            for(raw in listOf("huayangsiji","hysj","hua'yang'si'ji"))
                check(PinyinEngine.candidates(raw.map(Char::toString)).first().w=="花漾四季") {"Learned phrase not first: $raw"}
            val learned=Lexicon.backupText()
            // Toggling learning ignores all saved preferences without deleting them.
            ui {p.edit().putBoolean(Prefs.LEARN,false).commit()};Lexicon.learningEnabled=false
            check(Lexicon.userCandidates("huayangsiji".map(Char::toString),true).isEmpty())
            type("huayangshijie");choose("花");choose("漾");choose("世界")
            check(Lexicon.backupText()==learned) {"Learning-off wrote a phrase"}
            ui {p.edit().putBoolean(Prefs.LEARN,true).commit();learnField.setBoolean(ime,false)};Lexicon.learningEnabled=true
            type("huayangshijie");choose("花");choose("漾");choose("世界")
            check(Lexicon.backupText()==learned) {"No-personalized-learning field wrote a phrase"}
            ui {learnField.setBoolean(ime,true)}
            type("huayangshijie");choose("花");choose("漾")
            ui {ime.onKey(Key(Kind.RESET))}
            check(Lexicon.backupText()==learned) {"Cancelled composition learned provisional picks"}
            Lexicon.save();Lexicon.flushUserWrites()
            check(File(ctx.filesDir,"user_lexicon.txt").readText()==learned)
            report("PHRASE LEARNING PREPARED: 花 + 漾 + 四季 stored canonically and ranked first; first/default/off/sensitive/cancel controls passed; saved for fresh-process reload")
            success=true
        } finally {
            ui {val e=p.edit().clear();saved.forEach {(k,v)->when(v){is String->e.putString(k,v);is Boolean->e.putBoolean(k,v);is Int->e.putInt(k,v);is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")e.putStringSet(k,v as Set<String>)}};e.commit()}
            Lexicon.learningEnabled=oldLearning
            if(!success){Lexicon.restoreBackupText(ctx,backup.readText());marker.delete();report("Failed probe restored personal learning backup")}
        }
    }
}
