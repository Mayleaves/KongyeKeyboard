package com.kongye.keyboard

import android.content.Context
import java.io.DataInputStream

/** Test APK only. Exact, prefix and one-edit searches share a single copy of
 * the asset. The short preferred block precedes the sorted TSV in the same
 * byte array. Only accepted candidates are converted to Strings. */
internal class UnifiedEnglishIndex(ctx: Context, common: List<String>, brands: Set<String>) {
    private val bytes: ByteArray
    private val preferredCount: Int
    // A row is an offset and a six-bit length. First the preferred rows, then
    // the strictly ordered asset rows (verified in the independent parity run).
    private val rows: IntArray
    private val lengths = IntArray(34)
    private val byLength: IntArray
    val size: Int get() = rows.size
    val dataBytes: Int get() = bytes.size + 4 * (rows.size + lengths.size + byLength.size)

    init {
        val preferred = (common + brands).distinct()
        preferredCount = preferred.size
        val header = preferred.sumOf { it.length }
        bytes = ctx.assets.open("glide-english.tsv").use { asset ->
            // AssetInputStream reports the full uncompressed length.
            val count = asset.available()
            require(count > 0 && count + header < 1 shl 25)
            ByteArray(header + count).also {
                DataInputStream(asset).readFully(it, header, count)
                check(asset.read() == -1)
            }
        }
        var records = IntArray(preferredCount + (bytes.size - header) / 10 + 1)
        var start = 0
        for (i in preferred.indices) {
            val word = preferred[i]
            require(word.length in 1..32 && word.all { it in 'a'..'z' })
            records[i] = (start shl 6) or word.length
            for (c in word) bytes[start++] = c.code.toByte()
        }
        var end = preferredCount
        while (start < bytes.size) {
            var p = start
            while (p < bytes.size && bytes[p].toInt() in 97..122) p++
            val len = p - start
            if (len in 2..32 && p < bytes.size && bytes[p].toInt() == 9) {
                if (end == records.size) records = records.copyOf(end * 2)
                records[end++] = (start shl 6) or len
            }
            while (p < bytes.size && bytes[p].toInt() != 10) p++
            start = p + 1
        }
        // Drop duplicates by binary-searching just the small preferred list.
        // Do all searches before compacting so binary search sees sorted rows.
        val duplicates = IntArray(preferredCount + 1) { end }
        for (i in preferred.indices) {
            val key = preferred[i]
            val at = lowerBound(records, end, key)
            if (at < end && compare(records[at], key) == 0) duplicates[i] = at
        }
        duplicates.sort()
        var skip = 0
        for (i in 0 until end) {
            if (i == duplicates[skip]) {
                skip++
                continue
            }
            val row = records[i]
            records[i - skip] = row
            lengths[row and 63]++
        }
        rows = records.copyOf(end - skip)
        // Stable counting sort. Filling backwards leaves lengths[n] pointing
        // at the start of bucket n, including empty buckets and the sentinel.
        for (i in 1 until lengths.size) lengths[i] += lengths[i - 1]
        byLength = IntArray(rows.size)
        for (i in rows.indices.reversed()) {
            val row = rows[i]
            val len = row and 63
            byLength[--lengths[len]] = row ushr 6
        }
    }

    private fun compare(row: Int, key: String): Int {
        val at = row ushr 6
        val length = row and 63
        for (i in 0 until minOf(length, key.length)) {
            val delta = bytes[at + i].toInt() - key[i].code
            if (delta != 0) return delta
        }
        return length - key.length
    }

    private fun lowerBound(records: IntArray, end: Int, key: String): Int {
        var lo = preferredCount
        var hi = end
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compare(records[mid], key) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    operator fun contains(raw: String): Boolean {
        if (raw.length !in 1..32) return false
        for (i in 0 until preferredCount) {
            if ((rows[i] and 63) == raw.length && compare(rows[i], raw) == 0) return true
        }
        val at = lowerBound(rows, size, raw)
        return at < size && compare(rows[at], raw) == 0
    }

    private fun word(row: Int) = String(bytes, row ushr 6, row and 63, Charsets.US_ASCII)
    fun ordered(): List<String> = List(size) { word(rows[it]) }

    private fun startsWith(row: Int, lower: String): Boolean {
        if ((row and 63) < lower.length) return false
        val at = row ushr 6
        for (i in lower.indices) if (bytes[at + i].toInt() != lower[i].code) return false
        return true
    }

    fun prefix(lower: String): List<String> {
        if (lower.length !in 1..32) return emptyList()
        val matches = ArrayList<String>(12)
        for (i in 0 until preferredCount) {
            if (startsWith(rows[i], lower)) matches.add(word(rows[i]))
            if (matches.size == 12) return matches
        }
        var pos = lowerBound(rows, size, lower)
        while (pos < size && matches.size < 12 && startsWith(rows[pos], lower)) {
            matches.add(word(rows[pos++]))
        }
        return matches
    }

    /** After the first difference there can be just one substitution, one
     * adjacent swap, or one skipped code unit on the longer side. */
    private fun withinOne(at: Int, len: Int, key: String): Boolean {
        var i = 0
        val limit = minOf(len, key.length)
        while (i < limit && bytes[at + i].toInt() == key[i].code) i++
        if (i == limit) return true
        if (len == key.length) {
            if (i + 1 == len) return true
            if (bytes[at + i + 1].toInt() != key[i + 1].code &&
                (bytes[at + i].toInt() != key[i + 1].code || bytes[at + i + 1].toInt() != key[i].code)) {
                return false
            }
            i += 2
        }
        var j = i
        if (len > key.length) i++ else if (len < key.length) j++
        while (i < len) {
            if (bytes[at + i].toInt() != key[j].code) return false
            i++
            j++
        }
        return true
    }

    fun nearby(lower: String): List<String> {
        if (lower.length !in 3..33) return emptyList()
        val matches = ArrayList<String>(8)
        for (len in maxOf(3, lower.length - 1)..minOf(32, lower.length + 1)) {
            for (i in lengths[len] until lengths[len + 1]) {
                val at = byLength[i]
                if (withinOne(at, len, lower)) {
                    matches.add(String(bytes, at, len, Charsets.US_ASCII))
                    if (matches.size == 8) return matches
                }
            }
        }
        return matches
    }
}
