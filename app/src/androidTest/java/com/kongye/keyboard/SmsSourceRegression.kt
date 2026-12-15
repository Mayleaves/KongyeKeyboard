package com.kongye.keyboard

import android.Manifest
import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import android.provider.Telephony
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** No direct receiver invocation or copy. The observer only counts telephony
 * broadcasts and segments. The manifest receiver must produce the receipt. */
object SmsSourceRegression {
    fun run(i: Instrumentation, token: String, mode: String) {
        val ctx = i.targetContext
        check(Build.MODEL.startsWith("sdk_") && Build.HARDWARE in setOf("ranchu","goldfish"))
        check(token.matches(Regex("[0-9a-f]{32}")))
        val locked = mode == "sms-source-locked"
        val guards = mode == "sms-resume-guards"
        val keyguard = ctx.getSystemService(KeyguardManager::class.java)
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        val prefs = Prefs.of(ctx)
        val before = prefs.all.toMap()
        val receipts = ctx.getSharedPreferences("sms_code_expiry",0)
        val saved = receipts.all.toMap()
        val latest = SmsCodeClipboard::class.java.getDeclaredField("latest").apply { isAccessible = true }
        val pending = SmsCodeClipboard::class.java.getDeclaredField("pending").apply { isAccessible = true }
        val previous = latest.get(SmsCodeClipboard)
        fun hash(name: String) = File(ctx.filesDir,name).let {
            if (it.exists()) MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() else null
        }
        val files = listOf("user_lexicon.txt","typing-stats.json","clipboard.json").associateWith(::hash)
        fun unchanged(name: String) = files[name] == hash(name)
        fun waitUntil(ms: Long = 15000, condition: () -> Boolean) {
            val until = SystemClock.elapsedRealtime()+ms
            while (!condition()) {
                check(SystemClock.elapsedRealtime() < until)
                SystemClock.sleep(40)
            }
        }
        val parts = java.util.concurrent.CopyOnWriteArrayList<Int>()
        var splitConfirmed = false
        val diag = JSONObject()
        val present = object: BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_USER_PRESENT)
                    diag.put("userPresent",true).put("lockedAtPresent",keyguard.isDeviceLocked)
            }
        }
        val observer = object: BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
                val segments = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
                if (segments.size == 2) {
                    val left = segments[0].messageBody.orEmpty()
                    val right = segments[1].messageBody.orEmpty()
                    diag.put("leftLength",left.length).put("rightLength",right.length)
                        .put("leftDigits",left.takeLastWhile { it.isDigit() }.length)
                        .put("rightDigits",right.takeWhile { it.isDigit() }.length)
                    splitConfirmed = left.takeLastWhile { it.isDigit() }.length == 3 &&
                        right.takeWhile { it.isDigit() }.length == 3
                }
                parts.add(segments.size)
            }
        }
        val rows = JSONArray()
        var stage = "preconditions"
        var failure = ""
        var registered = false
        var captured = false
        var formStarted = false
        var original: ClipData? = null
        var restored = false
        var step = 0
        fun sample(n: Int) = (100000+(token.take(7).toInt(16)+n)%900000).toString()
        fun status(message: String) = i.sendStatus(0,Bundle().apply { putString("stream",message+"\n") })
        fun record() { rows.put(JSONObject().put("name",stage).put("passed",true)) }
        fun send(label: String, segments: Int = 1) {
            stage = label
            val count = parts.size
            status("KONGYE_PDU_"+token+"_"+step++)
            waitUntil { parts.size > count }
            check(parts.size == count+1 && parts[count] == segments)
        }
        fun receipt() = latest.get(SmsCodeClipboard) as? SmsCodeClipboard.Code
        // The minified app has no Triple getters. Check the change of object
        // identity under lock and compare the actual value only after unlock.
        fun waiting() = pending.get(SmsCodeClipboard)
        fun tree(v: View): List<View> = listOf(v) + if (v is ViewGroup)
            (0 until v.childCount).flatMap { tree(v.getChildAt(it)) } else emptyList()
        fun formShowsLatest(): Boolean {
            var visible = false
            i.runOnMainSync {
                val bar = WindowInspector.getGlobalWindowViews().flatMap(::tree)
                    .filterIsInstance<CandidateBar>().firstOrNull { it.isShown } ?: return@runOnMainSync
                val ime = bar.listener as? KongyeIME ?: return@runOnMainSync
                val e = ime.currentInputEditorInfo ?: return@runOnMainSync
                if (!ime.isInputViewShown || e.packageName != ctx.packageName+".test" ||
                    (e.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)==0 ||
                    (e.inputType and android.text.InputType.TYPE_MASK_VARIATION) !=
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD) return@runOnMainSync
                diag.put("privateFormVisible",true)
                val shown = KongyeIME::class.java.getDeclaredField("pendingSmsCode").apply {
                    isAccessible = true
                }.get(ime) as? SmsCodeClipboard.Code
                visible = shown != null && shown.value == sample(6) && shown.id == receipt()?.id &&
                    CandidateBar::class.java.getDeclaredField("mode").apply { isAccessible = true }.get(bar) ==
                        CandidateBar.Mode.SMS_CODE
            }
            return visible
        }
        fun enabled(value: Boolean) { check(prefs.edit().putBoolean(Prefs.SMS_CODE,value).commit()) }
        fun delivered(n: Int, old: String?) {
            waitUntil {
                val code = receipt()
                code != null && code.value == sample(n) && code.id != old &&
                    SmsCodeClipboard.isCurrent(ctx,code) && SmsCodeClipboard.current(ctx,cm.primaryClip)?.id == code.id
            }
            record()
        }
        fun negative(label: String) {
            val state = receipts.all.toMap()
            val old = receipt()
            send(label)
            SystemClock.sleep(800)
            check(state == receipts.all && old == receipt() && waiting() == null)
            record()
        }
        try {
            check(!keyguard.isDeviceLocked && (!locked || keyguard.isDeviceSecure))
            check(ctx.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED)
            check(android.provider.Settings.Secure.getString(ctx.contentResolver,"default_input_method") ==
                ctx.packageName+"/.KongyeIME")
            check(waiting() == null)
            original = cm.primaryClip
            captured = true
            ctx.registerReceiver(observer,IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION),
                Manifest.permission.BROADCAST_SMS,null,Context.RECEIVER_EXPORTED)
            registered = true
            enabled(true)
            if (guards) {
                // Isolate guards from the radio tests. Stage pending memory
                // directly so expiry can be tested without changing wall time.
                val stagePending = SmsCodeClipboard::class.java.getDeclaredMethod(
                    "afterUnlock",Context::class.java,String::class.java,Long::class.javaPrimitiveType
                ).apply { isAccessible = true }
                val results = mutableListOf<Boolean>()
                i.runOnMainSync {
                    val start = System.currentTimeMillis()-5000L
                    fun stageAt(at: Long) { stagePending.invoke(SmsCodeClipboard,ctx,sample(7),at) }
                    val old = receipts.all.toMap()
                    stageAt(start-SmsCodeClipboard.TTL)
                    SmsCodeClipboard.resumeAfterUnlock()
                    results.add(waiting()==null && receipts.all==old)
                    stageAt(start)
                    enabled(false)
                    SmsCodeClipboard.resumeAfterUnlock()
                    results.add(waiting()==null && receipts.all==old)
                    enabled(true)
                    stageAt(start)
                    cm.setPrimaryClip(ClipData.newPlainText("fixture","ordinary"))
                    SmsCodeClipboard.resumeAfterUnlock()
                    results.add(waiting()==null && receipt()==null &&
                        cm.primaryClip?.getItemAt(0)?.text?.toString()=="ordinary")
                    stageAt(System.currentTimeMillis())
                    SmsCodeClipboard.resumeAfterUnlock()
                    val id = receipt()?.id
                    stageAt(start)
                    SmsCodeClipboard.resumeAfterUnlock()
                    val delivered = receipt()
                    results.add(delivered!=null && delivered.id!=id && delivered.value==sample(7) &&
                        delivered.expires==start+SmsCodeClipboard.TTL)
                    SmsCodeClipboard.resumeAfterUnlock()
                    results.add(waiting()==null && delivered!=null && delivered==receipt())
                }
                listOf("expired","disabled","newer-ordinary-copy","original-expiry","at-most-once")
                    .forEachIndexed { n,label -> stage=label; check(results[n]); record() }
            } else if (locked) {
                ctx.registerReceiver(present,IntentFilter(Intent.ACTION_USER_PRESENT),Context.RECEIVER_NOT_EXPORTED)
                stage = "wait-secure-keyguard"
                i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
                    .executeShellCommand("input keyevent KEYCODE_SLEEP").close()
                waitUntil { keyguard.isDeviceLocked }
                val old = receipts.all.toMap()
                for (n in 5..6) {
                    val prior = waiting()
                    send(if (n == 5) "locked-defer" else "locked-replace")
                    waitUntil { waiting()?.let { it !== prior } == true }
                    check(keyguard.isDeviceLocked && old == receipts.all && SmsCodeClipboard.current(ctx,null) == null)
                    record()
                }
                stage = "unlock-latest-only"
                status("KONGYE_UNLOCK_TEST_AVD")
                waitUntil(90000) { !keyguard.isDeviceLocked }
                SystemClock.sleep(1000)
                diag.put("pendingBeforeForm",waiting()!=null)
                formStarted = true
                ParcelFileDescriptor.AutoCloseInputStream(i.uiAutomation.executeShellCommand(
                    "am start -W -f 0x10008000 -n "+ctx.packageName+
                        ".test/com.kongye.keyboard.SmsFormActivity --ei keyboard_delay_ms 0"
                )).use { it.readBytes() }
                waitUntil { formShowsLatest() }
                delivered(6,old["id"] as? String)
                check(waiting() == null && parts.size == 2)
            } else {
                negative("unmarked-number")
                for (n in 1..2) {
                    val old = receipt()?.id
                    send(if (n == 1) "single-chinese" else "single-english-refresh")
                    delivered(n,old)
                }
                val old = receipt()?.id
                send("joined-across-digits",2)
                check(splitConfirmed)
                delivered(3,old)
                negative("ambiguous-equal-distance")
                enabled(false)
                negative("disabled")
                check(parts.size == 6)
            }
        } catch (t: Throwable) {
            failure = stage+" "+t.javaClass.simpleName
            if (locked) i.runOnMainSync {
                val code = receipt()
                diag.put("stillPending",waiting()!=null).put("lockedAtTimeout",keyguard.isDeviceLocked)
                    .put("receiptCreated",code!=null).put("expectedLatest",code?.value==sample(6))
                    .put("valid",code!=null && SmsCodeClipboard.isCurrent(ctx,code))
                    .put("latestInRam",SmsCodeClipboard.current(ctx,null)?.value==sample(6))
                    .put("markerMatches",SmsCodeClipboard.read(ctx,cm.primaryClip)?.value==sample(6))
            }
            if (captured && locked && keyguard.isDeviceLocked && stage != "unlock-latest-only") {
                status("KONGYE_UNLOCK_TEST_AVD")
                runCatching { waitUntil(90000) { !keyguard.isDeviceLocked } }
            }
        } finally {
            if (locked) runCatching { ctx.unregisterReceiver(present) }
            if (registered) ctx.unregisterReceiver(observer)
            if (captured) i.runOnMainSync {
                SmsCodeClipboard::class.java.getDeclaredMethod("clearPending").apply { isAccessible = true }.invoke(SmsCodeClipboard)
                val edit = receipts.edit().clear()
                saved.forEach { (k,v) -> when (v) {
                    is String -> edit.putString(k,v)
                    is Long -> edit.putLong(k,v)
                } }
                edit.commit()
                latest.set(SmsCodeClipboard,previous)
                SmsCodeClipboard.schedule(ctx)
                val prior = before[Prefs.SMS_CODE] as? Boolean
                if (prior == null) prefs.edit().remove(Prefs.SMS_CODE).commit() else enabled(prior)
                if (!keyguard.isDeviceLocked) {
                    if (formStarted) WindowInspector.getGlobalWindowViews().flatMap(::tree)
                        .filterIsInstance<CandidateBar>().mapNotNull { it.listener as? KongyeIME }.forEach {
                            KongyeIME::class.java.getDeclaredField("ignoreClipUntil").apply { isAccessible = true }
                                .setLong(it,SystemClock.uptimeMillis()+3000)
                        }
                    original?.let { cm.setPrimaryClip(it) } ?: cm.clearPrimaryClip()
                    fun identity(c: ClipData?) = c?.let { listOf(it.description.label?.toString(),
                        (0 until it.itemCount).map { n -> it.getItemAt(n).let { item ->
                            listOf(item.text?.toString(),item.htmlText,item.uri?.toString(),item.intent?.toUri(0))
                        } }) }
                    restored = identity(cm.primaryClip) == identity(original)
                }
            }
            if (formStarted) i.uiAutomation.executeShellCommand("am force-stop "+ctx.packageName+".test").close()
            val preserved = before == prefs.all && saved == receipts.all && previous == receipt() && waiting() == null
            val ok = failure.isEmpty() && rows.length() == (if (locked) 3 else if (guards) 5 else 6) &&
                preserved && restored && files.keys.all(::unchanged)
            File(ctx.getExternalFilesDir(null),mode+"/results.json").apply { parentFile?.mkdirs() }.writeText(
                JSONObject().put("runToken",token).put("complete",true).put("passed",ok)
                    .put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                    .put("error",failure).put("cases",rows).put("broadcastParts",JSONArray(parts))
                    .put("observations",diag)
                    .put("splitConfirmed",if (locked || guards) JSONObject.NULL else splitConfirmed)
                    .put("settingsPreserved",preserved).put("clipboardRestored",restored)
                    .put("historyPreserved",unchanged("clipboard.json")).put("personalDataPreserved",unchanged("user_lexicon.txt"))
                    .put("statsDataPreserved",unchanged("typing-stats.json")).toString(2))
        }
        check(failure.isEmpty()) { failure }
    }
}
