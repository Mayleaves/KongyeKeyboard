package com.kongye.keyboard

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.StaticLayout
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Installed-pack lookup on the real half-screen pad, followed by actual bar/grid touch dispatch.
 * Only the throwaway editor in the emulator test APK may be read or captured. */
internal object RareHandwritingUi {
    private data class Hit(val view: View, val x: Float, val y: Float, val rank: Int)

    private fun children(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { children(v.getChildAt(it)) } else emptyList()

    private fun views() = WindowInspector.getGlobalWindowViews().flatMap(::children).filter { it.isShown }
    private fun field(obj: Any, key: String) = obj.javaClass.getDeclaredField(key).apply { isAccessible = true }.get(obj)

    private fun touch(view: View, down: Long, at: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, at, action, x, y, 0)
        try { check(view.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    private fun tap(hit: Hit) {
        val now = SystemClock.uptimeMillis()
        touch(hit.view, now, now, MotionEvent.ACTION_DOWN, hit.x, hit.y)
        touch(hit.view, now, now + 16, MotionEvent.ACTION_UP, hit.x, hit.y)
    }

    private fun write(pad: HandwriteView, strokes: List<List<FloatArray>>) {
        val bounds = pad.writingBounds()
        // Leave the expand button in the upper left outside the writing square.
        bounds.left += 46f * pad.resources.displayMetrics.density
        val scale = minOf(bounds.width(), bounds.height()) * .0088f
        check(!pad.fullScreen && pad.empty && scale > 0f)
        var at = SystemClock.uptimeMillis()
        for (stroke in strokes) {
            val down = at
            val points = if (stroke.size == 1) stroke + stroke else stroke
            points.forEachIndexed { index, p ->
                val action = when (index) {
                    0 -> MotionEvent.ACTION_DOWN
                    points.lastIndex -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                touch(pad, down, at, action, bounds.centerX() + (p[0] - 50) * scale,
                    bounds.centerY() + (p[1] - 50) * scale)
                at += 16
            }
        }
        check(pad.inkStrokes().size == strokes.size) { "Handwriting pad dropped strokes" }
    }

    private fun barHit(bar: CandidateBar, target: String, reading: String, scroll: Boolean): Hit? {
        val frame = field(bar, "drawn") ?: return null
        @Suppress("UNCHECKED_CAST") val items = field(frame, "list") as List<CandItem>
        val index = items.indexOfFirst { it.w == target }
        if (index < 0) return null
        val item = items[index]
        check(item.py == reading) { "Wrong bar pronunciation for $target, expected $reading" }
        check(Paint().hasGlyph(target) || item.glyph != null) { "No drawable bar character for $target" }
        val limit = bar.width - 44 * bar.resources.displayMetrics.density * bar.uiScale
        val y = bar.height / 2f
        val measured = index < (field(frame, "count") as Int)
        val left = if (measured) (field(frame, "starts") as FloatArray)[index] - (field(frame, "scroll") as Float) else limit
        val width = if (measured) (field(frame, "widths") as FloatArray)[index] else 0f
        if (measured && left >= 0 && left + width <= limit) return Hit(bar, left + width / 2, y, index + 1)
        if (scroll) {
            // Move by less than one viewport. Cancel the drag to suppress velocity-based flinging.
            val distance = (left + width / 2 - limit / 2).coerceIn(-limit * .65f, limit * .65f)
            val now = SystemClock.uptimeMillis()
            val start = if (distance > 0) limit * .85f else limit * .15f
            touch(bar, now, now, MotionEvent.ACTION_DOWN, start, y)
            touch(bar, now, now + 50, MotionEvent.ACTION_MOVE, start - distance, y)
            touch(bar, now, now + 60, MotionEvent.ACTION_CANCEL, start - distance, y)
        }
        return null
    }

    private fun gridHit(target: String, reading: String, scroll: Boolean): Hit? {
        val grid = views().filterIsInstance<CandFlowView>().firstOrNull {
            it.fitReadings && it.isLaidOut && !it.isLayoutRequested
        } ?: return null
        val index = (field(grid, "items") as List<*>).indexOf(target)
        if (index < 0) return null
        val box = (field(grid, "boxes") as List<*>).getOrNull(index) as? RectF ?: return null
        val hint = (field(grid, "hintLayouts") as List<*>).getOrNull(index) as? StaticLayout ?: return null
        check(hint.text.toString() == reading && hint.lineCount > 0 &&
            (0 until hint.lineCount).none { hint.getEllipsisCount(it) > 0 }) { "Wrong or clipped grid pronunciation for $target" }
        check(Paint().hasGlyph(target) || RareHandwriting.glyph(target) != null) { "No drawable grid character for $target" }
        val visible = Rect()
        val region = Rect().apply { box.round(this) }
        if (!grid.getLocalVisibleRect(visible) || !visible.contains(region)) {
            if (scroll) grid.requestRectangleOnScreen(region, true)
            return null
        }
        return Hit(grid, box.centerX(), box.centerY(), index + 1)
    }

    fun run(i: Instrumentation) {
        check(android.os.Build.MODEL.startsWith("sdk_") && android.os.Build.HARDWARE == "ranchu")
        val ctx = i.targetContext
        check(ResourcePacks.ready(ctx, ResourcePacks.RARE_HANDWRITING))
        val testPackage = ctx.packageName + ".test"
        val folder = File(checkNotNull(ctx.getExternalFilesDir(null)), "rare-handwriting")
        check(folder.mkdirs() || folder.isDirectory)
        val prefs = Prefs.of(ctx)
        val options = mapOf(Prefs.ZH to true, Prefs.FLOAT to false, Prefs.VAULT to false, Prefs.ASSOC to false,
            Prefs.LEARN to false, V3Prefs.STATS_ENABLED to false, V3Prefs.HAND_TONE to true)
        val saved = options.keys.associateWith { if (prefs.contains(it)) prefs.getBoolean(it, false) else null }
        var current: KongyeIME? = null

        fun <T> ui(body: () -> T): T {
            var result: Result<T>? = null
            i.runOnMainSync { result = runCatching(body) }
            return checkNotNull(result).getOrThrow()
        }
        fun waitFor(label: String, condition: () -> Boolean) {
            val end = SystemClock.uptimeMillis() + 30000
            while (SystemClock.uptimeMillis() < end) {
                if (ui(condition)) return
                SystemClock.sleep(50)
            }
            error("Timed out waiting for $label")
        }
        fun isTest(ime: KongyeIME): Boolean {
            val info = ime.currentInputEditorInfo ?: return false
            return ime.isInputViewShown && ime.currentInputConnection != null && info.packageName == testPackage &&
                info.fieldId == 300 && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        }
        fun safe() = checkNotNull(current).also { check(isTest(it)) { "Lost independent test editor" } }
        fun editor() = views().filterIsInstance<KeyboardView>().filterNot { it.preview }
            .mapNotNull { it.listener as? KongyeIME }.firstOrNull(::isTest)
        fun editorText(): String {
            val ic = checkNotNull(safe().currentInputConnection)
            check(ic.getSelectedText(0).isNullOrEmpty() && ic.getTextAfterCursor(1, 0).isNullOrEmpty())
            return checkNotNull(ic.getTextBeforeCursor(32, 0)).toString()
        }
        fun pad() = views().filterIsInstance<HandwriteView>().firstOrNull { it.isLaidOut && !it.isLayoutRequested }
        fun bar() = views().filterIsInstance<CandidateBar>().first { it.listener === safe() }
        fun capture(name: String) {
            i.waitForIdleSync()
            // Copy only the IME surface. The accessibility active root can be
            // temporarily null when the handwriting panel first takes focus.
            val ready = CountDownLatch(1)
            var code = PixelCopy.ERROR_UNKNOWN
            val image = ui {
                val window = checkNotNull(safe().window.window)
                val decor = window.decorView
                check(decor.isAttachedToWindow && decor.isShown && decor.context.packageName == ctx.packageName)
                Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    PixelCopy.request(window, bitmap, { status -> code = status; ready.countDown() }, Handler(Looper.getMainLooper()))
                }
            }
            try {
                check(ready.await(8, TimeUnit.SECONDS) && code == PixelCopy.SUCCESS) { "IME capture failed: $code" }
                ui { safe() }
                File(folder, "$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { image.recycle() }
        }
        try {
            ui { check(prefs.edit().apply { options.forEach { (k, v) -> putBoolean(k, v) } }.commit()) }
            val previous = ui { editor()?.currentInputConnection }
            i.context.startActivity(Intent().setClassName(testPackage, "com.kongye.keyboard.TypingFormActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra("show_keyboard", true).putExtra("bottom", true).putExtra("landscape", false))
            waitFor("independent typing form") {
                current = editor()?.takeIf { it.currentInputConnection !== previous }
                current != null && editorText().isEmpty()
            }
            i.waitForIdleSync()
            ui { safe().onTool("handwrite") }
            var expected = ""
            for ((point, reading) in listOf(0x20BB7 to "jí", 0x2A6A5 to "zhé")) {
                val target = String(Character.toChars(point))
                val strokes = RareInkSamples.samples.single { it.first == target }.second
                for (expanded in listOf(false, true)) {
                    val mode = if (expanded) "expanded" else "bar"
                    waitFor("half-screen pad") { safe(); pad()?.let { !it.fullScreen && it.empty } == true }
                    ui { safe(); write(checkNotNull(pad()), strokes) }
                    waitFor("$target and $reading in the displayed bar") { barHit(bar(), target, reading, true) != null }
                    if (expanded) {
                        ui {
                            val strip = bar()
                            val expandX = strip.width - 22 * strip.resources.displayMetrics.density * strip.uiScale
                            tap(Hit(strip, expandX, strip.height / 2f, 0))
                        }
                        waitFor("$target and $reading in the expanded grid") { safe(); gridHit(target, reading, true) != null }
                    }
                    SystemClock.sleep(250)
                    capture("u" + point.toString(16) + "-" + mode)
                    val rank = ui {
                        safe()
                        val hit = if (expanded) gridHit(target, reading, false) else barHit(bar(), target, reading, false)
                        checkNotNull(hit) { "$target disappeared before tap" }.also(::tap).rank
                    }
                    expected += target
                    waitFor("single $target commit from $mode") { pad()?.empty == true && editorText() == expected }
                    i.sendStatus(0, Bundle().apply {
                        putString("stream", "RARE HANDWRITING UI $mode #$rank $target $reading U+" +
                            point.toString(16).uppercase() + " committed once\n")
                    })
                }
            }
            ui { check(editorText().codePointCount(0, expected.length) == 4) }
            i.sendStatus(0, Bundle().apply { putString("stream", "RARE HANDWRITING UI PASSED\n") })
        } finally {
            ui {
                try { current?.takeIf(::isTest)?.onKey(Key(Kind.ABC)) } finally {
                    check(prefs.edit().apply {
                        saved.forEach { (key, value) -> if (value == null) remove(key) else putBoolean(key, value) }
                    }.commit())
                }
            }
        }
    }
}
