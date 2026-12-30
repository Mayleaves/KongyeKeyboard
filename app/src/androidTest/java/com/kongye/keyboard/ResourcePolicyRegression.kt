package com.kongye.keyboard

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream

object ResourcePolicyRegression {
    fun run(i:Instrumentation) {
        check(Build.MODEL.startsWith("sdk_") && Build.HARDWARE == "ranchu")
        val ctx=i.targetContext
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        fun await(latch:CountDownLatch)=check(latch.await(15,TimeUnit.SECONDS)) {"SDK local model query timed out"}
        fun installed():Set<String> {
            val done=CountDownLatch(1);var found=emptySet<String>();var failure:Exception?=null
            RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java)
                .addOnSuccessListener {found=it.map {it.language}.toSet()}.addOnFailureListener {failure=it}.addOnCompleteListener {done.countDown()}
            await(done);check(failure==null) {failure.toString()};return found
        }
        check(ResourcePacks.bundled(ctx,"handwriting"))
        check(ctx.assets.open("handwriting-neural/ochwpro.onnx").use {it.readBytes().size}==7001270)
        val rare = ResourcePacks.pack(ctx, ResourcePacks.RARE_HANDWRITING)
        val file = rare.files.single()
        check(!ResourcePacks.bundled(ctx, rare.id) && file.name == "rare-handwriting.kyhw")
        check(file.url.startsWith("https://") && file.url.endsWith("/" + file.name))
        check(file.bytes > 0 && ResourceTransfer.validSha256(file.sha256))
        check(ResourcePacks.file(ctx, file) == File(ctx.noBackupFilesDir, "resources/rare-handwriting/rare-handwriting.kyhw").canonicalFile)
        val wasInstalled = ResourcePacks.ready(ctx, rare.id)
        val initial = ResourcePacks.state(rare.id)
        val occupied = ResourcePacks.installedBytes(ctx, rare.id)
        check(!initial.busy)
        if (!wasInstalled) check(recognize(i).isEmpty())
        for(path in listOf("voice-streaming/model.int8.onnx","voice-punctuation/model.int8.onnx","voice-polish/Qwen3-0.6B-Q8_0.gguf", file.name))
            check(runCatching {ctx.assets.open(path).close()}.isFailure) {"Optional model was packaged: $path"}
        ZipInputStream(ctx.assets.open("rime-data.zip")).use {zip->
            while(true) {val entry=zip.nextEntry ?: break;check(!entry.name.endsWith(".gram"));zip.closeEntry()}
        }
        report("PACKAGE POLICY PASSED: handwriting available in APK; optional speech, polish and large sentence model excluded")
        val p=Prefs.of(ctx);val old=p.getInt(V3Prefs.GLOSS,2);val before=installed()
        check("zh" !in before) {"Use a clean emulator for the missing-resource case"}
        try {
            val query=CountDownLatch(1)
            i.runOnMainSync {
                p.edit().putInt(V3Prefs.GLOSS,1).commit()
                CandidateGloss.reset();CandidateGloss.prepare(ctx)
                HandInk.release();HandInk.prepare {query.countDown()}
            }
            await(query);SystemClock.sleep(300)
            check(!CandidateGloss.available(true))
            check(HandInk.state==3 && "离线资源" in HandInk.status)
            val translated=CountDownLatch(1);var message=""
            i.runOnMainSync {Translator.run(ctx,"你好",target="en") {ok,_,status->
                check(!ok);message=status;if("离线资源" in status)translated.countDown()
            }}
            await(translated)
            check("中文" in message)
            check(installed()==before) {"A passive feature downloaded a model"}
            check(LanguageResources.packs().all {!LanguageResources.state(it).busy})
            report("PASSIVE FEATURE POLICY PASSED: candidate translation, missing-language translation and backup ink did not start downloads; missing models direct users to offline resources")
        } finally {i.runOnMainSync {Translator.cancel();CandidateGloss.reset();p.edit().putInt(V3Prefs.GLOSS,old).commit()}}

        resourceScreen(i)
        check(ResourcePacks.state(rare.id) === initial && ResourcePacks.ready(ctx, rare.id) == wasInstalled &&
            ResourcePacks.installedBytes(ctx, rare.id) == occupied) { "Passive recognition or browsing started a download" }
        report("RARE HANDWRITING PASSIVE POLICY PASSED")
    }

    private fun recognize(i: Instrumentation): List<String> {
        val strokes = RareInkSamples.samples.first { it.first == "𠮷" }.second
        val done = CountDownLatch(1)
        var candidates = emptyList<String>()
        i.runOnMainSync {
            RareHandwriting.recognize(i.targetContext, strokes) { candidates = it; done.countDown() }
        }
        check(done.await(30, TimeUnit.SECONDS)) { "Rare handwriting recognition timed out" }
        return candidates
    }

    /** Real remote requests are only made by the explicit light-pack-rare-handwriting mode.
     * Its loopback sibling serves the staged, digest-pinned pack to the same UI and downloader. */
    fun downloadRare(i: Instrumentation, loopback: Boolean) {
        check(Build.MODEL.startsWith("sdk_") && Build.HARDWARE == "ranchu") { "Dedicated emulator only" }
        val ctx = i.targetContext
        val id = ResourcePacks.RARE_HANDWRITING
        val part = ResourcePacks.pack(ctx, id).files.single()
        val dest = ResourcePacks.file(ctx, part)
        val managed = listOf("", ".sha256", ".part", ".part.sha256").map { File(dest.parentFile, dest.name + it) }
        check(!ResourcePacks.state(id).busy && managed.none { it.exists() }) { "Use a clean emulator, existing files left intact" }
        check(part.url.startsWith("https://") && part.url.endsWith("/" + part.name))
        val before = ResourcePacks.state(id)
        check(recognize(i).isEmpty() && ResourcePacks.state(id) === before)
        try {
            if (loopback) serveLocalPack(i, part) { offset -> resourceScreen(i, download = true, range = offset) }
            else resourceScreen(i, download = true)
            check(managed.none { it.exists() } && !ResourcePacks.ready(ctx, id))
            check(recognize(i).isEmpty() && RareHandwriting.reading("𠮷") == null)
        } finally {
            if (ResourcePacks.state(id).busy) {
                ResourcePacks.cancel(id)
                val deadline = SystemClock.uptimeMillis() + 30000
                while (ResourcePacks.state(id).busy && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(100)
                check(!ResourcePacks.state(id).busy) { "Rare handwriting cleanup blocked" }
            }
            if (managed.any { it.exists() }) {
                val done = CountDownLatch(1)
                ResourcePacks.remove(ctx, id) { _, _ -> done.countDown() }
                check(done.await(30, TimeUnit.SECONDS) && managed.none { it.exists() })
            }
        }
        val source = if (loopback) "LOOPBACK" else "HTTPS"
        i.sendStatus(0, Bundle().apply { putString("stream", "RARE HANDWRITING $source DOWNLOAD UI PASSED: SHA, recognition and deletion\n") })
    }

    private fun serveLocalPack(i: Instrumentation, part: ResourcePacks.Part, exercise: (AtomicLong) -> Unit) {
        val ctx = i.targetContext
        val source = File(checkNotNull(ctx.getExternalFilesDir(null)), "rare-handwriting-test.kyhw")
        check(source.isFile && source.length() == part.bytes) { "Missing matching test fixture: $source" }
        val catalog = ResourcePacks.catalog(ctx)
        val field = ResourcePacks::class.java.getDeclaredField("catalog").apply { isAccessible = true }
        val range = AtomicLong(-1L)
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            while (!server.isClosed) try {
                server.accept().use { client ->
                    client.soTimeout = 5000
                    val reader = client.getInputStream().bufferedReader()
                    var offset = 0L
                    while (true) {
                        val line = reader.readLine().orEmpty()
                        if (line.isEmpty()) break
                        if (line.startsWith("Range:", true)) {
                            offset = line.substringAfter("bytes=").substringBefore('-').toLong()
                            range.set(offset)
                        }
                    }
                    val out = client.getOutputStream()
                    val header = if (offset == 0L) "200 OK" else
                        "206 Partial Content\r\nContent-Range: bytes $offset-${part.bytes - 1}/${part.bytes}"
                    out.write("HTTP/1.1 $header\r\nContent-Length: ${part.bytes - offset}\r\nConnection: close\r\n\r\n".toByteArray())
                    source.inputStream().use { input ->
                        input.channel.position(offset)
                        val chunk = ByteArray(64 * 1024)
                        while (!server.isClosed) {
                            val n = input.read(chunk)
                            if (n < 0) break
                            out.write(chunk, 0, n)
                            if (offset == 0L) SystemClock.sleep(25) // Leave time to tap Cancel on the first transfer.
                        }
                    }
                }
            } catch (_: java.io.IOException) { /* Client cancel or server shutdown. */ }
        }.apply { isDaemon = true; start() }
        try {
            val local = part.copy(url = "http://127.0.0.1:${server.localPort}/" + part.name)
            field.set(null, catalog.map { if (it.id == ResourcePacks.RARE_HANDWRITING) it.copy(files = listOf(local)) else it })
            exercise(range)
        } finally {
            field.set(null, catalog)
            server.close()
            worker.join(1500)
        }
    }

    private fun resourceScreen(i: Instrumentation, download: Boolean = false, range: AtomicLong? = null) {
        val ctx = i.targetContext
        val rare = ResourcePacks.pack(ctx, ResourcePacks.RARE_HANDWRITING)
        val file = rare.files.single()
        val wasInstalled = ResourcePacks.ready(ctx, rare.id)
        val initial = ResourcePacks.state(rare.id)
        fun report(s:String)=i.sendStatus(0,Bundle().apply {putString("stream",s+"\n")})
        val auto=i.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        auto.serviceInfo=auto.serviceInfo.apply {
            flags=flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val activity=i.startActivitySync(Intent(ctx,SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        fun nodes():List<AccessibilityNodeInfo> {
            val out=ArrayList<AccessibilityNodeInfo>()
            fun walk(n:AccessibilityNodeInfo?) {if(n==null)return;out.add(n);repeat(n.childCount){walk(n.getChild(it))}}
            auto.clearCache()
            auto.windows.mapNotNull { it.root }.filter { it.packageName?.toString()==ctx.packageName }.forEach { walk(it) }
            return out
        }
        fun click(target: AccessibilityNodeInfo?): Boolean {
            var node = target
            while (node != null) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                node = node.parent
            }
            return false
        }
        fun open(label:String) {
            val end=SystemClock.uptimeMillis()+20000
            while (SystemClock.uptimeMillis()<end) {
                val page=nodes().filter {it.isVisibleToUser}
                if (click(page.firstOrNull {it.text?.toString()==label})) return
                if(page.any {it.text?.toString()=="搜索设置与功能"})
                    page.firstOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                SystemClock.sleep(160)
            }
            error("Resource entry not reachable from home: $label")
        }
        fun capture(name: String) {
            check(activity.hasWindowFocus())
            val bitmap = checkNotNull(auto.takeScreenshot())
            try {
                File(ctx.getExternalFilesDir(null), name).outputStream().use {
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
        }
        // Other cards have identically labelled controls. Only use nodes between
        // the rare pack and grammar headings, or inside the confirmation dialog.
        fun top(node: AccessibilityNodeInfo) = Rect().also { node.getBoundsInScreen(it) }.top
        val grammar = ResourcePacks.pack(ctx, "grammar").title
        fun card(vararg expected: String): List<AccessibilityNodeInfo> {
            val deadline = SystemClock.uptimeMillis() + 15000
            var labels = emptyList<String>()
            while (SystemClock.uptimeMillis() < deadline) {
                val page = nodes().filter { it.isVisibleToUser }
                val heading = page.firstOrNull { it.text?.toString() == rare.title }
                if (heading != null && activity.hasWindowFocus()) {
                    val start = top(heading)
                    val end = page.firstOrNull { it.text?.toString() == grammar }?.let { top(it) } ?: Int.MAX_VALUE
                    val scoped = page.filter { it.windowId == heading.windowId && top(it) in start until end }
                    labels = scoped.mapNotNull { it.text?.toString() }
                    if (labels.containsAll(expected.toList())) return scoped
                }
                SystemClock.sleep(100)
            }
            error("Rare resource UI expected ${expected.toList()}, saw $labels")
        }
        fun tap(label: String) {
            check(click(card(label).single { it.text?.toString() == label })) { "Could not tap $label" }
        }
        fun waitForTransfer() {
            val deadline = SystemClock.uptimeMillis() + 240000
            while (SystemClock.uptimeMillis() < deadline) {
                val state = ResourcePacks.state(rare.id)
                if (!state.busy && state !== initial) {
                    check(ResourcePacks.ready(ctx, rare.id)) { "Download failed: ${state.message}" }
                    check(state.downloaded == file.bytes && state.total == file.bytes)
                    return
                }
                SystemClock.sleep(100)
            }
            error("Rare handwriting download timed out")
        }
        val wanted=setOf("内置资源","可选增强资源","翻译与备用识别","中文翻译语言包","日文翻译语言包","韩文翻译语言包","备用手写识别",
            rare.title, "本地文件  " + file.name, if (wasInstalled) "重新导入" else "从文件导入")
        val seen=HashSet<String>()
        try {
            open("离线资源")
            val action = when {
                wasInstalled -> "删除"
                ResourcePacks.installedBytes(ctx, rare.id) > 0 -> "继续"
                else -> "下载"
            }
            card(action, "本地文件  " + file.name, if (wasInstalled) "重新导入" else "从文件导入")
            check(ResourcePacks.state(rare.id) === initial && !initial.busy)
            if (download) {
                check(action == "下载")
                val dest = ResourcePacks.file(ctx, file)
                val partial = File(dest.parentFile, dest.name + ".part")
                capture("rare-download-start.png")
                tap("下载")
                if (range != null) {
                    val progress = card("取消")
                    check(progress.any { "% · " in it.text?.toString().orEmpty() })
                    capture("rare-download-progress.png")
                    tap("取消")
                    card("继续", "删除", "从文件导入")
                    val offset = partial.length()
                    check(offset in 1 until file.bytes && !dest.exists() && !ResourcePacks.ready(ctx, rare.id))
                    check(recognize(i).isEmpty())
                    capture("rare-download-paused.png")
                    tap("继续")
                    waitForTransfer()
                    check(range.get() == offset) { "Expected resume at $offset, got ${range.get()}" }
                    report("RARE HANDWRITING CANCEL AND RANGE RESUME PASSED: $offset bytes")
                } else waitForTransfer()
                val installed = card("删除", "重新导入")
                check(installed.any { "· 已安装" in it.text?.toString().orEmpty() } &&
                    installed.none { it.text?.toString() in listOf("下载", "继续", "取消") })
                capture("rare-download-installed.png")
                check(dest.length() == file.bytes && !partial.exists() && !File(dest.parentFile, partial.name + ".sha256").exists())
                val hash = MessageDigest.getInstance("SHA-256")
                dest.inputStream().use { input ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        hash.update(buffer, 0, n)
                    }
                }
                val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                check(digest == file.sha256 && File(dest.parentFile, dest.name + ".sha256").readText() == digest)
                check("𠮷" in recognize(i).take(12) && "jí" in RareHandwriting.reading("𠮷").orEmpty())
                report("RARE HANDWRITING AVAILABLE WITHOUT RESTART: ${dest.length()} bytes $digest")
                tap("删除")
                val end = SystemClock.uptimeMillis() + 10000
                var confirmed = false
                while (SystemClock.uptimeMillis() < end) {
                    val page = nodes().filter { it.isVisibleToUser }
                    val dialog = page.firstOrNull { it.text?.toString() == "删除${rare.title}？" }
                    if (dialog != null && click(page.singleOrNull { it.windowId == dialog.windowId && it.text?.toString() == "删除" })) {
                        confirmed = true
                        break
                    }
                    SystemClock.sleep(100)
                }
                check(confirmed)
                card("下载", "从文件导入")
                capture("rare-download-deleted.png")
                return
            }
            capture("resources307.png")
            for(step in 1..45) {
                SystemClock.sleep(200)
                val page=nodes().filter {it.isVisibleToUser}
                val labels=page.mapNotNull {it.text?.toString()}
                if("内置资源" !in seen && "内置资源" !in labels)continue
                seen.addAll(labels)
                if(seen.containsAll(wanted))break
                page.firstOrNull {it.isScrollable}?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            check(seen.containsAll(wanted)) {"Missing resource UI entries: ${wanted-seen}"}
            report("RESOURCE MANAGEMENT UI PASSED: built-in / optional / translation and backup groups, all language and backup entries reachable")
        } finally {i.runOnMainSync {activity.finish()}}
    }
}
