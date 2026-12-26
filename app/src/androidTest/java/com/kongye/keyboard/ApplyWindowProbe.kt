package com.kongye.keyboard

import android.os.Debug
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Only the dedicated emulator's synthetic editor uses this probe. Both arms mark
 * the first actual apply and the following pre-draw for each last keystroke.
 * Only the first four windows in the sampling arm wake the observer. The
 * observer retains only categories and the nearest KongyeIME call site.
 * Never keep the stack, method arguments, paths or editor data.
 */
internal class ApplyWindowProbe(private val enabled: Boolean) {
    private companion object {
        const val LIMIT = 16
        const val BUDGET_NS = 32_000_000L
        const val DELAY_NS = 1_000_000L
    }

    private class Window(val revision: Int, val origin: Long, val sample: Boolean) {
        var stage = ""
        var opened = 0L
        var cpuStart = 0L
        var cpu = 0L
        @Volatile var preDraw = 0L
        val attempts = ArrayList<Attempt>(LIMIT)
    }

    private class Attempt(val begin: Long, val end: Long, val category: String,
                          val detail: String, val method: String, val line: Int)

    private val main = Looper.getMainLooper().thread
    private val windows = ArrayList<Window>(32)
    private val requests = LinkedBlockingQueue<Window>()
    @Volatile private var stop = false
    @Volatile private var failure: Throwable? = null
    private val worker = Thread({
        try {
            while (!stop) capture(requests.take())
        } catch (e: InterruptedException) {
            if (!stop) failure = e
        } catch (e: Throwable) {
            failure = e
        }
    }, "KongyeApplyProbe").apply { isDaemon = true }

    fun start() {
        check(android.os.Build.HARDWARE == "ranchu" && android.os.Build.MODEL.startsWith("sdk_"))
        // Both arms create the same parked thread outside all measured windows.
        worker.start()
    }

    fun arm(revision: Int, start: Long, pass: Int) {
        check(Thread.currentThread() === main && revision >= 0)
        check(windows.isEmpty() || windows.last().preDraw > 0)
        windows.add(Window(revision, start, enabled && pass == 0))
    }

    fun onApply(revision: Int, stage: String, now: Long) {
        val w = windows.lastOrNull() ?: return
        if (revision != w.revision || w.opened != 0L) return
        check(Thread.currentThread() === main)
        w.cpuStart = Debug.threadCpuTimeNanos()
        w.stage = stage
        w.opened = now
        if (w.sample) requests.add(w)
    }

    fun onPreDraw(revision: Int) {
        val w = windows.lastOrNull() ?: return
        if (w.revision != revision || w.opened == 0L || w.preDraw != 0L) return
        w.preDraw = System.nanoTime()
        w.cpu = Debug.threadCpuTimeNanos() - w.cpuStart
    }

    private fun capture(w: Window) {
        repeat(LIMIT) {
            val begin = System.nanoTime()
            if (stop || w.preDraw != 0L || begin - w.opened >= BUDGET_NS) return
            val trace = main.stackTrace
            val end = System.nanoTime()
            // An in-flight read can straddle preDraw. Keep its bounds so the
            // host can exclude it from in-window evidence without hiding cost.
            // Keep the R8 position for offline mapping against this exact APK.
            val site = trace.firstOrNull { it.className == KongyeIME::class.java.name }
            w.attempts.add(Attempt(begin, end, classify(trace), detail(trace),
                site?.methodName.orEmpty(), site?.lineNumber ?: -1))
            if (w.preDraw != 0L || stop) return
            TimeUnit.NANOSECONDS.sleep(DELAY_NS)
        }
    }

    private fun detail(trace: Array<StackTraceElement>): String {
        for (f in trace) {
            val name = f.className
            when (name) {
                EnglishInput::class.java.name -> return when (f.methodName) {
                    "load" -> "englishLoad"
                    "recognize" -> "englishRecognize"
                    else -> "englishOther"
                }
                PinyinExpressions::class.java.name -> return if (f.methodName.startsWith("withNumberSymbols")) "symbols" else "expressions"
                CandidatePinyinSelection::class.java.name -> return "candidatePinyin"
                V3Prefs::class.java.name, "android.app.SharedPreferencesImpl" -> return "preferences"
            }
        }
        for (f in trace) {
            val name = f.className
            when {
                name.startsWith("java.lang.Character") || name.startsWith("android.icu.") -> return "unicode"
                name.startsWith("java.io.") || name.startsWith("android.content.res.AssetManager") -> return "io"
                name.startsWith("android.graphics.Typeface") || name.startsWith("android.graphics.fonts.") -> return "font"
                name == "java.lang.ClassLoader" || name == "dalvik.system.BaseDexClassLoader" -> return "classLoad"
            }
        }
        return "none"
    }

    private fun classify(trace: Array<StackTraceElement>): String {
        // Require both frames for a text measurement. Do not guess the meaning
        // of obfuscated IME methods or infer a cache miss from layout alone.
        val bar = CandidateBar::class.java.name
        if (trace.any { it.className == bar && (it.methodName == "measureThrough" || it.methodName == "updateLongCandidate") } &&
            trace.any { it.className == "android.graphics.Paint" && it.methodName.contains("measureText", true) })
            return "candidateMeasure"
        if (trace.any { it.className == ApplyWindowProbe::class.java.name || it.className == KeyboardResponseProbe::class.java.name })
            return "observer"
        for (f in trace) {
            val name = f.className
            val method = f.methodName
            when {
                name == bar -> return when (method) {
                    "layoutItems", "measureThrough", "boundedScroll", "updateLongCandidate" -> "candidateLayout"
                    else -> "candidateOther"
                }
                name == PinyinTab::class.java.name -> return "compose"
                name == Lexicon::class.java.name && method == "streamingDisplay" ||
                    name == SpellingAssist::class.java.name && (method == "presentation" || method == "feedback") ||
                    name == EnglishInput::class.java.name && method == "literalSpelling" ||
                    name == HanReadings::class.java.name && method == "display" -> return "pinyin"
                name == KongyeIME::class.java.name -> return "ime"
                name == "android.view.ThreadedRenderer" || name == "android.graphics.HardwareRenderer" -> return "renderer"
                name == "android.os.MessageQueue" -> return "queue"
                name.startsWith("android.view.") && (method == "layout" || method == "measure" ||
                    method == "onLayout" || method == "onMeasure" || method == "performTraversals") -> return "hostLayout"
            }
        }
        return "other"
    }

    fun finish() {
        stop = true
        worker.interrupt()
        worker.join(3000)
        check(!worker.isAlive)
        failure?.let { throw it }
    }

    fun report(ime: KongyeIME): JSONObject {
        check(stop && !worker.isAlive && windows.size == 32)
        return JSONObject().put("version", 2).put("enabled", enabled).put("finished", true)
            .put("mixed", V3Prefs.enabled(ime, V3Prefs.MIXED, true))
            .put("recognizeEnglish", V3Prefs.enabled(ime, V3Prefs.RECOGNIZE_ENGLISH, true))
            .put("limit", LIMIT).put("budgetNs", BUDGET_NS).put("delayNs", DELAY_NS)
            .put("windows", JSONArray(windows.map { w ->
                check(w.opened > w.origin && w.preDraw >= w.opened && w.cpu >= 0L)
                JSONObject().put("revision", w.revision).put("stage", w.stage)
                    .put("openNs", w.opened - w.origin).put("preDrawNs", w.preDraw - w.origin)
                    .put("cpuNs", w.cpu)
                    .put("sites", JSONArray(w.attempts.map { a ->
                        JSONArray().put(a.detail).put(a.method).put(a.line)
                    }))
                    .put("attempts", JSONArray(w.attempts.map { a ->
                        JSONArray().put(a.begin - w.origin).put(a.end - w.origin).put(a.category)
                    }))
            }))
    }
}
