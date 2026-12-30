package com.kongye.keyboard

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Untimed membership oracle. The index never replaces either production map. */
object ExactLookupParity {
    @Suppress("UNCHECKED_CAST")
    fun verify(ctx: Context, contains: (String) -> Boolean): JSONObject {
        check(Build.HARDWARE == "ranchu" && Build.MODEL.startsWith("sdk_"))
        val common = EnglishInput::class.java.getDeclaredField("common")
            .apply { isAccessible = true }.get(null) as List<String>
        val names = EnglishInput::class.java.getDeclaredField("names")
            .apply { isAccessible = true }.get(null) as Map<String, String>
        val loaded = EnglishInput::class.java.getDeclaredField("vocabulary")
            .apply { isAccessible = true }.get(null) as Map<String, List<String>>
        val words = linkedSetOf<String>()
        val format = Regex("[a-z]{2,32}\t[0-9]+")
        ctx.assets.open("glide-english.tsv").bufferedReader().useLines { lines ->
            var previous = ""
            lines.forEachIndexed { n, line ->
                check(format.matches(line)) { "Invalid English TSV row ${n+1}" }
                val word = line.substringBefore('\t')
                check(previous < word && words.add(word)) { "Unsorted English TSV row ${n+1}" }
                previous = word
            }
        }
        val assetCount = words.size
        check(assetCount > 0 && "a" in common && names.isNotEmpty())
        words.addAll(common)
        words.addAll(names.keys)
        check(loaded.all { (key, list) -> list.all { it.take(1) == key } })
        check(loaded.values.sumOf { it.size } == words.size && loaded.values.flatten().toSet() == words) {
            "Source vocabulary and EnglishInput differ"
        }
        val misses = hashSetOf<String>()
        fun tryMiss(word: String) {
            if (word.length in 1..32 && word !in words) misses.add(word)
        }
        for (a in 'a'..'z') {
            tryMiss(a.toString())
            for (b in 'a'..'z') tryMiss("$a$b")
        }
        for (word in words) {
            val stem = word.dropLast(1)
            tryMiss(stem)
            tryMiss(word + 'a')
            tryMiss(word + 'z')
            if (word.last() > 'a') tryMiss(stem + (word.last() - 1))
            if (word.last() < 'z') tryMiss(stem + (word.last() + 1))
        }
        tryMiss("a".repeat(32))
        tryMiss("z".repeat(32))
        val pairs = words.count { it.length == 2 }
        val absentPairs = misses.count { it.length == 2 }
        check(pairs + absentPairs == 676 && absentPairs > 0 && misses.size > assetCount)
        fun verifySet(keys: Set<String>, expected: Boolean): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (raw in keys.sorted()) {
                check(contains(raw) == expected) { "Exact membership mismatch: $raw expected=$expected" }
                digest.update(raw.toByteArray())
                digest.update(10.toByte())
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        return JSONObject().put("assetCount", assetCount).put("commonCount", common.size)
            .put("brandCount", names.size).put("vocabularyCount", words.size)
            .put("twoLetterHits", pairs).put("twoLetterMisses", absentPairs)
            .put("missCount", misses.size).put("positiveSha256", verifySet(words, true))
            .put("negativeSha256", verifySet(misses, false))
            .put("productionPages", productionPages(ctx)).put("passed", true)
    }

    /** Check the release engine separately, after all timed work. No editor or UI. */
    private fun productionPages(ctx: Context): JSONArray {
        check(V3Prefs.enabled(ctx, V3Prefs.MIXED) && V3Prefs.enabled(ctx, V3Prefs.EN_CORRECT) &&
            V3Prefs.enabled(ctx, V3Prefs.RECOGNIZE_ENGLISH) && !Lexicon.learningEnabled)
        val rows = JSONArray()
        fun record(raw: String, route: String, expected: String, page: List<Cand>, at: Int) {
            check(at >= 0 && page[at].w == expected && page[at].n == raw.length) {
                "Missing full-consumption $route match: $raw -> $expected"
            }
            val shown = page.take(maxOf(12, at + 1)).mapIndexed { i, c ->
                JSONObject().put("rank", i + 1).put("word", c.w).put("n", c.n)
                    .put("py", c.py ?: JSONObject.NULL).put("inputDisplay", c.inputDisplay ?: JSONObject.NULL)
                    .put("correction", c.correction)
            }
            rows.put(JSONObject().put("input", raw).put("route", route).put("expected", expected)
                .put("rank", at + 1).put("page", JSONArray(shown)).put("passed", true))
        }
        try {
            for ((raw, expected) in listOf("fan" to "fan", "man" to "man", "can" to "can",
                "github" to "GitHub", "chatgpt" to "ChatGPT")) {
                PinyinEngine.endInput()
                val base = PinyinEngine.candidates(raw.map(Char::toString), true)
                val page = EnglishInput.recognize(ctx, raw, base)
                val at = page.indexOfFirst { it.w == expected && it.inputDisplay == raw &&
                    it.n == raw.length && it.py.isNullOrEmpty() && !it.correction }
                if (raw == expected) {
                    check(at >= 3 && page.take(3).all {
                        it.n == raw.length && it.py == raw && !it.correction && it.w.any { ch -> ch in '一'..'鿿' }
                    }) { "Chinese priority changed for $raw" }
                } else check(at == 0) { "Brand priority changed for $raw" }
                record(raw, "recognize", expected, page, at)
            }
        } finally {
            PinyinEngine.endInput()
        }
        val mixed = EnglishInput.mixed(ctx, "nihaohello", listOf(Cand("你好", 5, null, 0f, py = "ni hao")))
        record("nihaohello", "mixed", "你好hello", mixed, 0)
        val corrected = EnglishInput.candidates(ctx, "helo", checkCorrection = true)
        check(EnglishInput.candidates(ctx, "helo", checkCorrection = false).none { it.w == "hello" })
        record("helo", "correction", "hello", corrected, corrected.indexOfFirst { it.w == "hello" })
        return rows
    }
}
