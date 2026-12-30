package com.kongye.keyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.annotation.Keep
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile

/** Optional supplement. Hashing, parsing, ranking and glyph decoding stay off the IME thread. */
@Keep
object RareHandwriting {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Kongye rare ink") }
    private val request = AtomicLong()
    private val font by lazy { Paint().apply { textSize = 64f } }

    private class Loaded(val zip: ZipFile, val index: RareInkIndex) {
        val masks = LruCache<String, Bitmap>(96)
        fun cache(words: List<String>, cancelled: () -> Boolean): Boolean {
            var changed = false
            val rows = words.mapNotNull { word ->
                if (masks.get(word) != null || font.hasGlyph(word)) return@mapNotNull null
                val row = index.row(word)
                if (row < 0) null else row to word
            }
            for ((block, items) in rows.groupBy { it.first / 64 }) {
                if (cancelled()) return false
                val entry = zip.getEntry("glyphs/$block.bin") ?: continue
                require(entry.size in 512L..32768L)
                val bits = ByteArray(entry.size.toInt())
                DataInputStream(zip.getInputStream(entry)).use { it.readFully(bits) }
                for ((row, word) in items) {
                    val offset = (row % 64) * 512
                    val alpha = ByteArray(4096) { i ->
                        if (bits[offset+i/8].toInt() and (128 shr (i%8)) == 0) 0 else -1
                    }
                    val image = Bitmap.createBitmap(64,64,Bitmap.Config.ALPHA_8)
                    image.copyPixelsFromBuffer(ByteBuffer.wrap(alpha))
                    masks.put(word, image)
                    changed = true
                }
            }
            return changed
        }
    }

    // Every import/removal starts a new generation. A late load can only write
    // into the old one. Its ZIP closes after all earlier worker jobs finish.
    private class Generation {
        @Volatile var checked = false
        @Volatile var data: Loaded? = null
    }
    @Volatile private var current = Generation()

    @Synchronized fun invalidate() {
        cancel()
        val old = current
        current = Generation()
        if (old.data != null || !old.checked) worker.execute { runCatching { old.data?.zip?.close() } }
    }

    fun cancel() { request.incrementAndGet() }
    fun glyph(word: String): Bitmap? = current.data?.masks?.get(word)
    fun reading(word: String): String? = current.data?.index?.reading(word)
    internal fun available() = current.data != null

    internal fun prepareGlyphs(words: List<String>, onChanged: () -> Unit) {
        val generation = current
        val data = generation.data ?: return
        val token = request.get()
        fun cancelled() = generation !== current || token != request.get()
        worker.execute {
            if (cancelled()) return@execute
            val changed = runCatching { data.cache(words, ::cancelled) }.getOrDefault(false)
            if (changed) main.post { if (!cancelled()) onChanged() }
        }
    }

    private fun load(ctx: Context, generation: Generation): Loaded? {
        if (current !== generation) return null
        if (generation.checked) return generation.data
        val id = ResourcePacks.RARE_HANDWRITING
        try {
            if (!ResourcePacks.ready(ctx, id)) return null
            val file = ResourcePacks.file(ctx, id)
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    if (current !== generation) return null
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            if (sha != ResourcePacks.pack(ctx,id).files.single().sha256) return null
            val zip = ZipFile(file)
            try {
                val entry = checkNotNull(zip.getEntry("index.bin"))
                require(entry.size in 1L..24_000_000L)
                val index = zip.getInputStream(entry).use { RareInkIndex(it) }
                return Loaded(zip,index).also { generation.data = it }
            } finally {
                if (generation.data == null) zip.close()
            }
        } catch (_: Exception) {
            // An unavailable optional package must leave ordinary handwriting usable.
            return null
        } finally {
            generation.checked = true
        }
    }

    fun prepare(ctx: Context) {
        val generation = current
        if (!generation.checked) {
            val app = ctx.applicationContext
            worker.execute { load(app, generation) }
        }
    }

    /** [strokes] is an immutable snapshot from HandwriteView. */
    fun recognize(ctx: Context, strokes: List<List<FloatArray>>, callback: (List<String>) -> Unit) {
        val generation = current
        val token = request.incrementAndGet()
        fun cancelled() = generation !== current || token != request.get()
        if (generation.checked && generation.data == null) {
            main.post { if (!cancelled()) callback(emptyList()) }
            return
        }
        val app = ctx.applicationContext
        worker.execute {
            if (cancelled()) return@execute
            val result = try {
                val data = load(app, generation)
                if (data == null || cancelled()) emptyList() else {
                    val words = data.index.match(strokes, ::cancelled)
                    data.cache(words, ::cancelled)
                    words
                }
            } catch (_: Exception) { emptyList() }
            if (!cancelled()) main.post { if (!cancelled()) callback(result) }
        }
    }
}
