package com.kongye.keyboard

import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Read-only, compact arrays. No per-character objects or strings are built on load. */
internal class RareInkIndex(stream: InputStream) {
    private data class Group(val ids: IntArray, val codes: ByteArray)
    private val points: IntArray
    private val starts: IntArray
    private val text: ByteArray
    private val features: ByteArray
    private val groups: Array<Group>

    init {
        val input = DataInputStream(stream.buffered(64 * 1024))
        require(input.readInt() == 0x4b594831) // KYH1
        val count = input.readInt().also { require(it in 1..120000) }
        points = IntArray(count) { input.readInt() }
        starts = IntArray(count + 1) { input.readInt() }
        require(starts[0] == 0 && starts.last() in 1..4_000_000)
        for (i in points.indices) {
            require((i == 0 || points[i] > points[i-1]) && Character.isValidCodePoint(points[i]))
            require(starts[i+1] - starts[i] in 0..512)
        }
        text = ByteArray(starts.last()).also { input.readFully(it) }
        features = ByteArray(64 * count).also { input.readFully(it) }
        val longest = input.readInt().also { require(it in 1..96) }
        var remaining = 8_000_000
        groups = Array(longest + 1) { length ->
            val size = if (length == 0) 0 else input.readInt().also { require(it in 0..120000) }
            remaining -= (length + 4) * size
            require(remaining >= 0)
            val ids = IntArray(size) { input.readInt().also { require(it in points.indices) } }
            val codes = ByteArray(size * length).also { input.readFully(it) }
            require(codes.all { it in 0..4 })
            Group(ids, codes)
        }
        require(input.read() == -1)
    }

    fun row(word: String): Int {
        if (word.isEmpty() || Character.charCount(word.codePointAt(0)) != word.length) return -1
        return points.binarySearch(word.codePointAt(0))
    }

    fun reading(word: String): String? {
        val row = row(word)
        if (row < 0 || starts[row] == starts[row+1]) return null
        return String(text, starts[row], starts[row+1] - starts[row], Charsets.UTF_8)
    }

    // Each pen gesture is evidence for several possible stroke classes. In
    // particular a vertical hook, a short falling stroke and a dot are ambiguous.
    private fun costs(line: List<FloatArray>, span: Float): IntArray {
        val x = line[0][0]
        val y = line[0][1]
        val dx = line.last()[0] - x
        val dy = line.last()[1] - y
        val chord = hypot(dx, dy)
        if (chord < .013f * span && line.size <= 2) return intArrayOf(72, 62, 46, 0, 95)
        var length = 0f
        var deviation = 0f
        var bottom = 0f
        var right = 0f
        var left = 0f
        for (i in 1 until line.size) {
            val p = line[i]
            length += hypot(p[0] - line[i-1][0], p[1] - line[i-1][1])
            deviation = maxOf(deviation, abs((p[0]-x) * dy - (p[1]-y) * dx))
            bottom = maxOf(bottom, p[1]-y)
            right = maxOf(right, p[0]-x)
            left = minOf(left, p[0]-x)
        }
        if (length < .013f * span) return intArrayOf(72, 62, 46, 0, 95)
        val bend = deviation / (length * length)
        val hook = bottom > 0 && bottom-dy > .035f * bottom && right-left < .38f * bottom
        if (hook) return intArrayOf(100, 0, 50, 78, 26)
        if (bend > .136f || chord < .77f * length || (right > .45f * length && right-dx > .14f * length))
            return intArrayOf(87, 72, 76, 88, 0)
        val slope = dx / chord.coerceAtLeast(.001f)
        val dot = if (length < .21f * span) 16 else 53
        // Horizontal includes the rising stroke. A long, shallow left sweep is 撇.
        val c = when {
            dx > 0 && dy <= .30f * dx -> intArrayOf(0, 100, 98, if (dy > 0) dot else 90, 90)
            dx > 0 && dy < .54f * dx -> intArrayOf(25, 92, 94, 0, 84)
            slope < -.33f -> intArrayOf(92, 67, 0, dot, 86)
            slope < -.115f -> intArrayOf(98, 12, 0, dot, 76)
            slope < .145f -> intArrayOf(98, 0, if (slope < 0) 20 else 39, dot, 74)
            slope < .31f -> intArrayOf(92, 19, 67, 0, 79)
            else -> intArrayOf(75, 75, 94, 0, 87)
        }
        if (bend > .08f || chord < .88f * length) c[4] = 19
        return c
    }

    // Compare ink density in tightly cropped coordinates. Resample by distance,
    // so slower touches and devices with a higher sampling rate have no extra vote.
    private fun shape(lines: List<List<FloatArray>>, x: Float, y: Float, w: Float, h: Float): IntArray {
        val bins = IntArray(64)
        fun add(u: Float, v: Float) {
            bins[(v*8).toInt().coerceIn(0,7) * 8 + (u*8).toInt().coerceIn(0,7)]++
        }
        for (line in lines) {
            var a = (line.first()[0]-x)/w
            var b = (line.first()[1]-y)/h
            add(a,b)
            var carry = 0f
            for (i in 1 until line.size) {
                val u = (line[i][0]-x)/w
                val v = (line[i][1]-y)/h
                val distance = hypot(u-a, v-b) * 64f
                var step = 1f-carry
                while (step <= distance && distance > 0f) {
                    val t = step/distance
                    add(a + (u-a)*t, b + (v-b)*t)
                    step += 1
                }
                carry = (distance + 1f - step).coerceIn(0f, .99999f)
                a = u
                b = v
            }
        }
        val total = bins.sum().toFloat()
        return IntArray(64) { (255f * sqrt(bins[it]/total)).roundToInt() }
    }

    /** Cost of aligning two sequences that differ by at most one pen lift.
     * Keep the best unchanged and one-edit prefix, avoiding a quadratic DP. */
    private fun distance(costs: Array<IntArray>, codes: ByteArray, start: Int, length: Int, limit: Int): Int {
        var same = 0
        if (costs.size == length) {
            for (i in costs.indices) {
                same += costs[i][codes[start+i].toInt()]
                if (same > limit) break
            }
            return same
        }
        var shifted = 0
        val skipPen = if (costs.size > length) 1 else 0
        for (i in 0 until minOf(costs.size, length)) {
            shifted = minOf(shifted, same) + costs[i+skipPen][codes[start+i+1-skipPen].toInt()]
            same += costs[i][codes[start+i].toInt()]
            if (minOf(shifted, same) > limit) break
        }
        return minOf(shifted, same) + 105
    }

    fun match(lines: List<List<FloatArray>>, cancelled: () -> Boolean): List<String> {
        if (lines.size !in 1..groups.size || lines.any { it.isEmpty() }) return emptyList()
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (line in lines) for (p in line) {
            if (p.size < 2 || !p[0].isFinite() || !p[1].isFinite()) return emptyList()
            minX = minOf(minX,p[0]); minY = minOf(minY,p[1])
            maxX = maxOf(maxX,p[0]); maxY = maxOf(maxY,p[1])
        }
        val span = maxOf(maxX-minX, maxY-minY)
        if (!span.isFinite() || span <= 0) return emptyList()
        val n = lines.size
        val costs = Array(n) { costs(lines[it], span) }
        val density = shape(lines, minX, minY, maxOf(maxX-minX, span*.01f), maxOf(maxY-minY, span*.01f))
        val ids = IntArray(12) { -1 }
        val scores = IntArray(12) { Int.MAX_VALUE }
        val limit = 42 + n * 20
        for (length in intArrayOf(n, n-1, n+1)) {
            if (length !in 1..groups.lastIndex || (length != n && n < 5)) continue
            val group = groups[length]
            for (i in group.ids.indices) {
                if (i % 256 == 0 && cancelled()) return emptyList()
                val row = group.ids[i]
                val cutoff = minOf(limit, scores.last())
                val diff = distance(costs, group.codes, i*length, length, cutoff)
                if (diff > cutoff) continue
                var dot = 0
                for (j in 0..63) dot += density[j] * (features[row*64+j].toInt() and 255)
                // Both signatures have L2 norm 255. Use shape to disambiguate
                // matching orders and prefer readable choices on close scores.
                val score = diff + (65025-dot).coerceAtLeast(0)/112 + if (starts[row]==starts[row+1]) 24 else 0
                if (score >= scores.last()) continue
                val existing = ids.indexOf(row)
                if (existing >= 0 && scores[existing] <= score) continue
                var at = if (existing >= 0) existing else ids.lastIndex
                while (at > 0 && score < scores[at-1]) {
                    ids[at] = ids[at-1]; scores[at] = scores[at-1]; at--
                }
                ids[at] = row
                scores[at] = score
            }
        }
        return ids.filter { it >= 0 }.map { String(Character.toChars(points[it])) }
    }
}
