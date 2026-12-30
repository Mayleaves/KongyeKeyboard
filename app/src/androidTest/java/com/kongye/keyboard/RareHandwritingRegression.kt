package com.kongye.keyboard

import android.app.Instrumentation
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Dedicated emulator. Stage the matching .kyhw in the target app's external files directory. */
object RareHandwritingRegression {
    fun run(i: Instrumentation, token: String) {
        check(Build.MODEL.startsWith("sdk_") && Build.HARDWARE == "ranchu") { "Dedicated emulator only" }
        val ctx = i.targetContext
        val id = ResourcePacks.RARE_HANDWRITING
        val external = checkNotNull(ctx.getExternalFilesDir(null))
        val source = File(external, "rare-handwriting-test.kyhw")
        val dest = ResourcePacks.file(ctx, id)
        // remove() also erases incomplete downloads and verification markers.
        val managed = listOf("", ".sha256", ".part", ".part.sha256").map { File(dest.parentFile, dest.name + it) }
        check(!ResourcePacks.state(id).busy && managed.none { it.exists() }) {
            "Existing rare handwriting data left untouched. Use a clean emulator."
        }
        check(source.isFile) { "Missing fixture ${source.path}" }
        fun report(text: String) = i.sendStatus(0, Bundle().apply { putString("stream", text + "\n") })

        fun recognize(strokes: List<List<FloatArray>>): List<String> {
            val done = CountDownLatch(1)
            var result = emptyList<String>()
            var mainThread = false
            i.runOnMainSync {
                RareHandwriting.recognize(ctx, strokes) {
                    mainThread = Looper.myLooper() == Looper.getMainLooper()
                    result = it.toList()
                    done.countDown()
                }
            }
            check(done.await(30, TimeUnit.SECONDS)) { "Recognition timed out (${strokes.size} strokes)" }
            check(mainThread) { "Rare handwriting callback ran off the main thread" }
            return result
        }

        val samples = RareInkSamples.samples
        val rows = JSONArray()
        val failures = mutableListOf<String>()
        val misses = mutableListOf<String>()
        var imported = false
        var removed = false
        val result = JSONObject().put("runToken", token)
            .put("appVersion", ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName)
            .put("cases", rows)
        try {
            val complete = CountDownLatch(1)
            var message = ""
            val start = SystemClock.elapsedRealtime()
            i.runOnMainSync {
                ResourcePacks.importRareHandwriting(ctx, Uri.fromFile(source)) { ok, text ->
                    imported = ok
                    message = text
                    complete.countDown()
                }
            }
            if (!complete.await(90, TimeUnit.SECONDS)) {
                ResourcePacks.cancel(id)
                complete.await(15, TimeUnit.SECONDS)
                error("Rare handwriting import timed out")
            }
            check(imported && ResourcePacks.ready(ctx, id)) { "Import failed: $message" }
            result.put("importMs", SystemClock.elapsedRealtime() - start)
            report("Rare handwriting import: $message, ${dest.length()} bytes, ${result.getLong("importMs")} ms")

            var replay: Pair<String, List<String>>? = null
            for ((word, strokes) in samples) {
                val before = SystemClock.elapsedRealtime()
                val words = recognize(strokes)
                val ms = SystemClock.elapsedRealtime() - before
                val rank = words.indexOf(word) + 1
                val reading = RareHandwriting.reading(word).orEmpty()
                if (reading.isBlank()) failures.add("No reading for $word")
                if (rank !in 1..12) misses.add(word) else if (replay == null) replay = word to words
                rows.put(JSONObject().put("target", word).put("strokes", strokes.size)
                    .put("rank", rank).put("reading", reading).put("totalMs", ms).put("top12", JSONArray(words.take(12))))
                report("$word (${strokes.size} strokes): rank=$rank reading=$reading ${ms}ms top12=${words.take(12)}")
            }
            val hits = samples.size - misses.size
            report("Rare handwriting top12=$hits/${samples.size} misses=$misses")
            if (hits < 15) failures.add("Only $hits/${samples.size} in top 12: $misses")
            for ((word, expected) in mapOf("闇" to "àn", "𠮷" to "jí", "𪚥" to "zhé")) {
                val reading = RareHandwriting.reading(word)
                if (expected !in reading.orEmpty().split(" / ")) failures.add("Expected $word $expected, got $reading")
            }

            val (word, previous) = checkNotNull(replay) { "No successful recognition to replay" }
            val ink = samples.first { it.first == word }.second
            i.runOnMainSync { RareHandwriting.invalidate() }
            val reloadStart = SystemClock.elapsedRealtime()
            check(recognize(ink) == previous && !RareHandwriting.reading(word).isNullOrEmpty()) {
                "Offline reload changed results for $word"
            }
            result.put("reloadMs", SystemClock.elapsedRealtime() - reloadStart)

            // Cancel before a queued main-thread callback can display stale candidates.
            val stale = CountDownLatch(1)
            i.runOnMainSync {
                RareHandwriting.recognize(ctx, ink) { if (it.isNotEmpty()) stale.countDown() }
                RareHandwriting.cancel()
            }
            check(!stale.await(400, TimeUnit.MILLISECONDS)) { "Cancelled recognition delivered candidates" }
            check(recognize(ink) == previous) { "Recognition did not recover after cancel()" }
            report("Offline reload and cancellation passed")
            RareHandwritingUi.run(i)
            check(stale.count == 1L) { "Cancelled recognition delivered late candidates" }
        } catch (failure: Throwable) {
            failures.add(failure.toString())
            throw failure
        } finally {
            try {
                if (imported) {
                    val done = CountDownLatch(1)
                    var ok = false
                    var reason = ""
                    i.runOnMainSync {
                        ResourcePacks.remove(ctx, id) { success, text ->
                            ok = success
                            reason = text
                            done.countDown()
                        }
                    }
                    check(done.await(30, TimeUnit.SECONDS) && ok) { "Removal failed: $reason" }
                    check(!ResourcePacks.ready(ctx, id) && managed.none { it.exists() })
                    check(recognize(samples.first().second).isEmpty() &&
                        RareHandwriting.reading("𠮷") == null && RareHandwriting.glyph("𪚥") == null) {
                        "Removed pack still provides recognition, readings or glyphs"
                    }
                    removed = true
                    report("Test pack removed and disabled")
                }
            } finally {
                val file = File(external, "rare-handwriting/results.json")
                file.parentFile?.mkdirs()
                file.writeText(result.put("complete", rows.length() == samples.size && removed)
                    .put("misses", JSONArray(misses)).put("removed", removed)
                    .put("failures", JSONArray(failures)).toString(2))
            }
        }
        check(failures.isEmpty()) { failures.joinToString() }
        report("RARE HANDWRITING PASSED: top12=${samples.size - misses.size}/${samples.size}")
    }
}
