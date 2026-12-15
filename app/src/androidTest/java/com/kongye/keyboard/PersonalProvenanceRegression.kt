package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Bundle
import android.os.Parcel
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Actual import -> fresh process load -> clear; synthetic dictionary, emulator only. */
object PersonalProvenanceRegression {
    fun run(i:Instrumentation,token:String,mode:String) {
        check(android.os.Build.MODEL.startsWith("sdk_")){"Personal lifecycle fixture requires dedicated emulator"}
        val ctx=i.targetContext;val prefs=Prefs.of(ctx)
        val dir=File(ctx.filesDir,"qa-personal-provenance").apply{mkdirs()}
        val backup=File(dir,"before.bin");val marker=File(dir,"stage.json")
        val names=listOf("user_lexicon.txt","typing-stats.json")
        data class Snapshot(val settings:Map<String,Any?>,val bytes:List<ByteArray?>)
        fun snapshot():Snapshot=Snapshot(prefs.all.toMap(),names.map{File(ctx.filesDir,it).takeIf{f->f.exists()}?.readBytes()})
        fun same(a:Snapshot,b:Snapshot)=a.settings==b.settings&&a.bytes.indices.all {n->val x=a.bytes[n];val y=b.bytes[n];if(x==null||y==null)x==null&&y==null else x.contentEquals(y)}
        fun writeBackup(s:Snapshot) {val p=Parcel.obtain();try{p.writeMap(s.settings);s.bytes.forEach {p.writeInt(if(it==null)0 else 1);if(it!=null)p.writeByteArray(it)};backup.writeBytes(p.marshall())}finally{p.recycle()}}
        @Suppress("UNCHECKED_CAST") fun readBackup():Snapshot {val p=Parcel.obtain();try{val bytes=backup.readBytes();p.unmarshall(bytes,0,bytes.size);p.setDataPosition(0);val settings=p.readHashMap(null)as Map<String,Any?>;return Snapshot(settings,List(names.size){if(p.readInt()==0)null else p.createByteArray()})}finally{p.recycle()}}
        fun restore(s:Snapshot) {
            Lexicon.flushUserWrites()
            val edit=prefs.edit().clear();for((k,v)in s.settings)when(v){is String->edit.putString(k,v);is Boolean->edit.putBoolean(k,v);is Int->edit.putInt(k,v);is Long->edit.putLong(k,v);is Float->edit.putFloat(k,v);is Set<*> -> @Suppress("UNCHECKED_CAST")edit.putStringSet(k,v as Set<String>);else->error("Unsupported preference")};check(edit.commit())
            names.forEachIndexed{n,name->val f=File(ctx.filesDir,name);val bytes=s.bytes[n];if(bytes==null){if(f.exists())check(f.delete())}else f.writeBytes(bytes)}
            check(same(s,snapshot())){"Original emulator state was not restored"}
            if(marker.exists())check(marker.delete())
            check(backup.delete())
        }
        val rows=JSONArray();var error="";var restored=false;var staged=false;var before:Snapshot?=null;var sourcePid:Int?=null
        val personal=File(ctx.filesDir,"user_lexicon.txt")
        fun fixed(kind:String):String="ting bu chu lai le\nting 听 64\nbu 不 79\nchu 出 70\nlai 来 72\nle 了 72\nbu'chu'lai 不出来 53\n"+when(kind){"fixed"->"ting'bu'chu'lai 听不出来 45\n";"override"->"ting'bu'chu'le 听不出来 35\n";else->""}
        val kind=mode.substringAfterLast('-');val importing=mode.startsWith("personal-provenance-import-");val clearing=mode.startsWith("personal-provenance-clear-")
        try {
            if(mode=="personal-provenance-restore") {
                before=if(backup.exists())readBackup()else snapshot()
                if(backup.exists())restore(before!!)else check(!marker.exists())
                restored=true;rows.put(JSONObject().put("kind","emergency-cleanup").put("passed",true))
            } else {
                check(!Lexicon.ready){"Fresh instrumentation process already loaded Lexicon"}
                if(importing) {
                    check(kind in listOf("only","fixed","override"));check(!backup.exists()&&!marker.exists()){"Finish interrupted fixture restoration first"}
                    before=snapshot();writeBackup(before!!)
                    marker.writeText(JSONObject().put("kind",kind).put("sourcePid",android.os.Process.myPid()).put("sourceToken",token).toString())
                    Lexicon.loadFrom(fixed(kind).byteInputStream(),null,true);Lexicon.compactForNative()
                    Lexicon.restoreBackupText(ctx,"P\t听不出来\tting'bu'chu'lai\t3\t0\n");Lexicon.flushUserWrites()
                    check(personal.readText().contains("P\t听不出来\tting'bu'chu'lai\t3\t0"))
                    rows.put(JSONObject().put("kind","actual-backup-import").put("fixture",kind).put("persisted",true).put("passed",true));staged=true
                } else if(clearing) {
                    check(backup.exists()&&marker.exists());before=readBackup()
                    val stage=JSONObject(marker.readText());check(stage.getString("kind")==kind);sourcePid=stage.getInt("sourcePid")
                    check(sourcePid!=android.os.Process.myPid());check(personal.exists())
                    rows.put(JSONObject().put("kind","new-process").put("passed",true))
                    Lexicon.loadFrom(fixed(kind).byteInputStream(),personal,true);Lexicon.compactForNative();Lexicon.learningEnabled=true
                    check(Lexicon.userCandidates("tingbuchulai".map(Char::toString),true).any{it.w=="听不出来"})
                    rows.put(JSONObject().put("kind","loaded-imported-personal-word").put("passed",true))
                    check(Lexicon.retainedCompoundCandidates("tingbuchulai"){true}.none{it.w=="听不出来"})
                    rows.put(JSONObject().put("kind","current-personal-not-fixed-evidence").put("passed",true))
                    Lexicon.clearUser(ctx)
                    check(!personal.exists()&&Lexicon.userCount()==0&&Lexicon.userCandidates("tingbuchulai".map(Char::toString),true).isEmpty())
                    rows.put(JSONObject().put("kind","actual-clear-api").put("passed",true))
                    @Suppress("UNCHECKED_CAST")val tags=Lexicon::class.java.getDeclaredField("personalReadingMetadata").apply{isAccessible=true}.get(Lexicon)as MutableSet<String>
                    val tagged="听不出来" in tags;check(tagged==(kind!="fixed"))
                    check(Lexicon.knownWord("听不出来")&&Lexicon.pinyinOf("听不出来")=="ting bu chu lai")
                    rows.put(JSONObject().put("kind","cached-reading-origin-retained").put("personalOrigin",tagged).put("passed",true))
                    val after=Lexicon.retainedCompoundCandidates("tingbuchulai"){true}.any{it.w=="听不出来"};check(after==(kind=="fixed"))
                    rows.put(JSONObject().put("kind","post-clear-fixed-evidence").put("offered",after).put("expected",kind=="fixed").put("passed",true))
                    if(tagged) {
                        tags.remove("听不出来")
                        try {check(Lexicon.retainedCompoundCandidates("tingbuchulai"){true}.any{it.w=="听不出来"})}finally{tags.add("听不出来")}
                    } else check(after)
                    rows.put(JSONObject().put("kind","origin-guard-negative-control").put("guardNeeded",tagged).put("passed",true))
                } else {
                    check(mode=="personal-provenance-fixed-reload");check(!backup.exists()&&!marker.exists());before=snapshot()
                    Lexicon.loadFrom(fixed("fixed").byteInputStream(),null,true);Lexicon.compactForNative()
                    check(Lexicon.retainedCompoundCandidates("tingbuchulai"){true}.any{it.w=="听不出来"})
                    rows.put(JSONObject().put("kind","fresh-fixed-word-still-available").put("passed",true));restored=same(before!!,snapshot())
                }
            }
        }catch(t:Throwable){error=t.javaClass.simpleName+": "+t.message}
        finally {
            if(!staged&&backup.exists())runCatching {if(before==null)before=readBackup();restore(before!!);restored=true}.onFailure{error+="; restore: "+it.message}
            val current=snapshot();val original=before
            val settingsSame=original!=null&&original.settings==current.settings
            val statsSame=original!=null&&((original.bytes[1]==null&&current.bytes[1]==null)||(original.bytes[1]!=null&&current.bytes[1]!=null&&original.bytes[1]!!.contentEquals(current.bytes[1]!!)))
            val allSame=original!=null&&same(original,current)
            if(clearing&&restored)rows.put(JSONObject().put("kind","original-state-restored").put("passed",allSame))
            val expected=if(clearing)8 else 1
            val passed=error.isEmpty()&&rows.length()==expected&&settingsSame&&statsSame&&(if(importing)staged&&backup.exists()&&marker.exists()else allSame&&restored)
            File(ctx.getExternalFilesDir(null),"$mode/results.json").apply{parentFile?.mkdirs()}.writeText(JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("complete",true).put("passed",passed).put("error",error).put("cases",rows).put("phase",mode).put("pid",android.os.Process.myPid()).put("sourcePid",sourcePid?:JSONObject.NULL)
                .put("settingsPreserved",settingsSame).put("statsDataPreserved",statsSame).put("personalDataPreserved",allSame).put("stagedImport",staged).put("restorationVerified",restored&&allSame).put("snapshotStored",backup.exists()).toString(2))
            check(passed){error.ifEmpty{"Personal provenance contract failed"}}
        }
        i.sendStatus(0,Bundle().apply{putString("stream","PERSONAL PROVENANCE PHASE PASSED: $mode\n")})
    }
}
