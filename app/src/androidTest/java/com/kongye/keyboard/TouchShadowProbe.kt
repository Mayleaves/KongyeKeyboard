package com.kongye.keyboard

import android.app.Instrumentation
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Synthetic-only experiment. Copy scalars, never retain a View, Key or pointer ID.
 * A raw string match alone cannot distinguish a late reply after delete/retype. */
internal class TapShadow {
    data class Tap(val order: Long, val session: Long, val layout: Long, val letter: Char,
                   val dx: Float, val dy: Float, val distances: Map<Char,Float>)
    private val taps = mutableListOf<Tap>()
    private var sequence = 0L
    private var session = 0L
    private var layout = 0L
    var revision = 0L
        private set

    fun capture(decision: TouchResolver.Decision, sample: TouchResolver.Sample): Tap? {
        val k = decision.key ?: return null
        val letter = k.letters.singleOrNull()?.takeIf { k.kind == Kind.LETTER && it in 'a'..'z' } ?: return null
        val r = k.rect
        if (r.isEmpty) return null
        val distances = decision.choices.take(3).mapNotNull { candidate ->
            val c = candidate.key.letters.singleOrNull() ?: return@mapNotNull null
            if (candidate.key.kind != Kind.LETTER || c !in 'a'..'z' || !candidate.distance.isFinite()) null
            else c to candidate.distance
        }.toMap()
        if (letter !in distances) return null
        return Tap(++sequence,session,layout,letter,(sample.x-r.centerX())/r.width(),
            (sample.y-r.centerY())/r.height(),distances)
    }

    fun reset(resize: Boolean = false) {
        if (resize) layout++ else session++
        revision++
        taps.clear()
    }

    private fun matches(raw: String) = raw.length == taps.size && taps.indices.all { taps[it].letter == raw[it] }

    fun accept(raw: String, tap: Tap?) {
        if (tap == null || tap.session != session || tap.layout != layout ||
            tap.order <= (taps.lastOrNull()?.order ?: 0L) || raw.length != taps.size+1 ||
            raw.last() != tap.letter || !matches(raw.dropLast(1)) || raw.length > 64) {
            reset()
            return
        }
        taps.add(tap)
        revision++
    }

    fun trim(raw: String, dropFirst: Int, dropLast: Int) {
        if (dropFirst !in 0..taps.size || dropLast !in 0..(taps.size-dropFirst)) return reset()
        session++ // Any pending DOWN predating the edit is stale.
        repeat(dropFirst) { taps.removeAt(0) }
        repeat(dropLast) { taps.removeAt(taps.lastIndex) }
        revision++
        if (taps.isEmpty() || !matches(raw)) reset()
    }

    fun aligned(raw: String, generation: Long): List<Tap>? =
        if (generation == revision && taps.isNotEmpty() && matches(raw)) taps.toList() else null

    // Diagnostic only. A distance delta is not a probability. Unequal lengths,
    // swaps and compound edits must not be explained as a single neighboring tap.
    fun distanceDelta(raw: String, alternative: String, generation: Long): Float? {
        val evidence = aligned(raw,generation) ?: return null
        if (alternative.length != raw.length) return null
        val index = raw.indices.singleOrNull { raw[it] != alternative[it] } ?: return null
        val d = evidence[index].distances
        return (d[alternative[index]] ?: return null) - (d[raw[index]] ?: return null)
    }
}

/** Exercises a real KeyboardView with MotionEvents on the main thread. The
 * edit operations are explicit simulations, not live editor lifecycle claims. */
object TouchShadowProbe {
    private data class Point(val id: Int, val x: Float, val y: Float)

    fun run(i: Instrumentation, token: String) {
        check(Build.MODEL.startsWith("sdk_") && Build.HARDWARE == "ranchu")
        val ctx = i.targetContext
        val prefs = Prefs.of(ctx)
        val saved = prefs.all.toMap()
        fun hash(name: String) = File(ctx.filesDir,name).let {
            if (it.exists()) MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() else null
        }
        val personal = hash("user_lexicon.txt")
        val stats = hash("typing-stats.json")
        val cases = JSONArray()
        var failure = ""
        var stage = "setup"
        i.runOnMainSync {
            try {
                val keys = Layouts.letters(true)
                val letters = keys.flatMap { it.keys }.filter { it.kind == Kind.LETTER }.associateBy { it.letters }
                val board = KeyboardView(ctx)
                val shadow = TapShadow()
                val queue = mutableListOf<TapShadow.Tap?>()
                var raw = ""
                board.swipeEnabled = false
                board.glideEnabled = false
                board.letterLong = 2
                board.listener = object: KeyboardView.Listener {
                    override fun onKey(key: Key) {
                        check(key.kind == Kind.LETTER)
                        raw += key.letters
                        shadow.accept(raw,if (queue.isEmpty()) null else queue.removeAt(0))
                    }
                    override fun onLongKey(key: Key) {}
                    override fun onPress(key: Key) {}
                    override fun onCursorMove(dx: Int,dy: Int) {}
                    override fun onSwipeDel(down: Boolean) {}
                }
                board.setup(Skins.KONGYE,keys)
                val width = ctx.resources.displayMetrics.widthPixels
                board.layout(0,0,width,board.desiredHeight())
                val ordered = KeyboardView::class.java.getDeclaredField("orderedLetters").apply { isAccessible=true }
                fun point(letter: String, id: Int = 3, shift: Float = 0f): Point {
                    val rect = letters.getValue(letter).rect
                    return Point(id,rect.centerX()+shift*rect.width(),rect.centerY())
                }
                fun event(action: Int, vararg points: Point) {
                    val props = points.map { MotionEvent.PointerProperties().apply {
                        id=it.id; toolType=MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
                    val coords = points.map { MotionEvent.PointerCoords().apply {
                        x=it.x; y=it.y; pressure=1f; size=.1f } }.toTypedArray()
                    val now = SystemClock.uptimeMillis()
                    val e = MotionEvent.obtain(now,now,action,points.size,props,coords,0,0,1f,1f,0,0,
                        InputDevice.SOURCE_TOUCHSCREEN,0)
                    try {
                        board.onTouchEvent(e)
                        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                            val presses = ordered.get(board) as List<*>
                            val press = checkNotNull(presses.lastOrNull())
                            fun field(name: String) = press.javaClass.getDeclaredField(name).apply {
                                isAccessible = true
                            }.get(press)
                            check(presses.size == queue.size+1)
                            queue.add(shadow.capture(field("decision") as TouchResolver.Decision,
                                field("sample") as TouchResolver.Sample))
                        }
                        if (e.actionMasked == MotionEvent.ACTION_CANCEL) queue.clear()
                    } finally { e.recycle() }
                }
                fun tap(p: Point) { event(0,p); event(1,p) }
                fun type(s: String) { for (c in s) tap(point(c.toString())) }
                fun aligned() = shadow.aligned(raw,shadow.revision)
                fun start() { raw=""; shadow.reset(); check(queue.isEmpty()) }
                fun test(label: String, block: () -> Unit) {
                    stage=label
                    block()
                    cases.put(JSONObject().put("name",label).put("passed",true))
                }
                test("reverse-lift-reused-id") {
                    val a=point("a",7,.15f)
                    val b=point("s",11,-.2f)
                    val c=point("d",11,.25f)
                    event(0,a)
                    for (other in listOf(b,c)) {
                        event(5 or (1 shl 8),a,other)
                        event(6 or (1 shl 8),a,other)
                        check(raw.isEmpty())
                    }
                    event(1,a)
                    check(raw=="asd")
                    val offsets=checkNotNull(aligned()).map { it.dx }
                    check(offsets[0]>.1f && offsets[1] < -.1f && offsets[2]>.2f)
                }
                test("backspace-retype-stale-reply") {
                    val old=shadow.revision
                    raw=raw.dropLast(1)
                    shadow.trim(raw,0,1)
                    check(aligned()?.size==2)
                    type("d")
                    check(raw=="asd" && aligned()?.last()?.dx==0f && shadow.aligned(raw,old)==null)
                }
                test("partial-selection-retains-suffix") {
                    start()
                    type("nihao")
                    val old=checkNotNull(aligned())
                    raw=raw.drop(2)
                    shadow.trim(raw,2,0)
                    check(raw=="hao" && aligned()==old.drop(2))
                }
                test("cancel-does-not-shift") {
                    event(0,point("s"))
                    event(3,point("s"))
                    type("a")
                    check(raw=="haoa" && aligned()?.size==4)
                }
                test("missing-evidence") {
                    start()
                    type("n")
                    event(0,point("i"))
                    queue.clear()
                    event(1,point("i"))
                    type("hao")
                    check(raw=="nihao" && aligned()==null)
                }
                test("wrong-letter") {
                    start()
                    event(0,point("f"))
                    queue[0]=queue[0]?.copy(letter='g')
                    event(1,point("f"))
                    check(raw=="f" && aligned()==null)
                }
                test("new-field-while-down") {
                    start()
                    event(0,point("f"))
                    shadow.reset()
                    event(1,point("f"))
                    check(raw=="f" && aligned()==null)
                }
                test("resize-invalidates") {
                    start()
                    type("fan")
                    check(aligned()?.size==3)
                    board.layout(0,0,width*3/4,board.desiredHeight())
                    shadow.reset(resize=true)
                    check(aligned()==null)
                    start()
                    type("fan")
                    check(aligned()?.size==3)
                }

                test("edge-versus-centre") {
                    start()
                    type("fan")
                    check(shadow.distanceDelta(raw,"gan",shadow.revision)==null)
                    start()
                    val f=letters.getValue("f").rect
                    val g=letters.getValue("g").rect
                    tap(Point(3,(f.right+g.left)/2f-1f,f.centerY()))
                    type("an")
                    check(raw=="fan")
                    val delta=checkNotNull(shadow.distanceDelta(raw,"gan",shadow.revision))
                    check(delta.isFinite() && delta>=0f)
                }
                for ((label,source,target) in listOf(
                    arrayOf("missing-letter","nhao","nihao"),
                    arrayOf("swap","dabuchuali","dabuchulai"),
                    arrayOf("compound","nhso","nihao"),
                    arrayOf("explicit-boundary","nue","nu'e"),
                    arrayOf("protected-spelling","nve","nue"),
                    arrayOf("long-swap","tingbuchuali","tingbuchulai"))) {
                    test(label) {
                        start()
                        type(source)
                        check(raw==source && aligned()?.size==raw.length)
                        check(shadow.distanceDelta(raw,target,shadow.revision)==null)
                    }
                }
            } catch (e: Throwable) { failure=stage+" "+e.javaClass.simpleName }
        }
        val settings=saved==prefs.all
        val personalOk=personal==hash("user_lexicon.txt")
        val statsOk=stats==hash("typing-stats.json")
        val ok=failure.isEmpty() && cases.length()==15 && settings && personalOk && statsOk
        File(ctx.getExternalFilesDir(null),"touch-shadow/results.json").apply { parentFile?.mkdirs() }.writeText(
            JSONObject().put("runToken",token).put("appVersion",ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName)
                .put("complete",true).put("cases",cases).put("passed",ok).put("error",failure)
                .put("settingsPreserved",settings).put("personalDataPreserved",personalOk).put("statsDataPreserved",statsOk)
                .put("synthetic",true).put("liveIme",false).put("candidateRankingMeasured",false).toString(2))
        check(ok) { failure }
    }
}
