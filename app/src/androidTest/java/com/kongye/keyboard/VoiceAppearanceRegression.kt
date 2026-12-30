package com.kongye.keyboard

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.PixelCopy
import android.widget.FrameLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Copy the hardware-rendered panel so that the button's elevation shadow is included. */
object VoiceAppearanceRegression {
    fun run(i: Instrumentation) {
        val ctx = i.targetContext
        val activity = i.startActivitySync(Intent(ctx, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val d = ctx.resources.displayMetrics.density
        val main = Handler(Looper.getMainLooper())
        val folder = File(ctx.getExternalFilesDir(null), "voice-appearance").apply { mkdirs() }
        try {
            val gray = Skins.lightOf("dusk_l", "墨夜深灰", Color.rgb(95, 99, 104))
            val blue = Skins.SKY
            val purple = Skins.darkOf("lavender_d", "薰衣草紫", Color.rgb(126, 87, 194))
            val custom = Skins.lightOf("custom", "自定义", Color.rgb(10, 142, 88))
            fun checkPanel(skin: Skin, listening: Boolean, height: Int) {
                lateinit var board: VoiceBoard
                val ready = CountDownLatch(1)
                i.runOnMainSync {
                    board = VoiceBoard(activity, skin, 1, false, {}, {}, {}, {}, {})
                    board.setBackgroundColor(skin.kbBg)
                    board.update(false, "", listening, listening, false)
                    if (listening && skin != gray) board.level(8f)
                    val root = FrameLayout(activity)
                    root.addView(board, FrameLayout.LayoutParams(-1, (height * d).toInt(), Gravity.CENTER))
                    activity.setContentView(root)
                    // Wait for the new surface content, including a few frames of simulated audio.
                    fun frame(left: Int) {
                        if (left == 0) ready.countDown() else board.postOnAnimation { frame(left - 1) }
                    }
                    frame(12)
                }
                check(ready.await(8, TimeUnit.SECONDS))
                val copied = CountDownLatch(1)
                var status = PixelCopy.ERROR_UNKNOWN
                val image = Bitmap.createBitmap(board.width, board.height, Bitmap.Config.ARGB_8888)
                try {
                    i.runOnMainSync {
                        val p = IntArray(2)
                        board.getLocationInWindow(p)
                        val rect = Rect(p[0], p[1], p[0] + board.width, p[1] + board.height)
                        PixelCopy.request(activity.window, rect, image, { status = it; copied.countDown() }, main)
                    }
                    check(copied.await(8, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS)
                    val name = "${skin.id}-${if (listening) "active" else "idle"}"
                    File(folder, "$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    val wave = board.getChildAt(1)
                    val footer = board.getChildAt(board.childCount - 1) as FrameLayout
                    val button = footer.getChildAt(0) as TextView
                    check(button.text == if (listening) "说完了" else "开始说话")
                    val x = image.width / 2
                    val y = footer.top + button.bottom
                    check(!footer.clipToPadding && y < image.height - 1)
                    if (!skin.dark) {
                        val shadow = Color.red(image.getPixel(x, y + d.toInt()))
                        val base = Color.red(image.getPixel(x, image.height - 1))
                        check(shadow < base - 2 && abs(base - Color.red(skin.kbBg)) <= 2) { "$name shadow: $shadow to $base" }
                    }
                    // The main ribbon crosses the accent and button colors at the gradient stops.
                    fun checkStop(u: Float, color: Int) {
                        val column = (image.width * u).toInt()
                        var delta = 255
                        for (row in wave.top until wave.bottom) {
                            val pixel = image.getPixel(column, row)
                            val diff = maxOf(abs(Color.red(pixel) - Color.red(color)), abs(Color.green(pixel) - Color.green(color)),
                                abs(Color.blue(pixel) - Color.blue(color)))
                            delta = minOf(delta, diff)
                        }
                        check(delta <= 18) { "$name wave at $u: channel difference $delta" }
                    }
                    if (listening) {
                        checkStop(.31f, skin.candHi)
                        checkStop(.69f, skin.accBg)
                    } else checkStop(.5f, mix(skin.kbBg, skin.candHi, .36f))
                } finally { image.recycle() }
            }
            checkPanel(gray, true, 212)
            checkPanel(blue, true, 250)
            checkPanel(purple, true, 168)
            checkPanel(custom, false, 212)
            checkPanel(custom, true, 212)
        } finally { i.runOnMainSync { activity.finish() } }
    }
}
