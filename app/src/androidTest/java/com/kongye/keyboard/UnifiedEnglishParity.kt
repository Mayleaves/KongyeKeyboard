package com.kongye.keyboard

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Untimed differential checks only. All inputs below are synthetic or from bundled assets. */
internal object UnifiedEnglishParity {
    @Suppress("UNCHECKED_CAST")
    fun verify(ctx: Context, index: UnifiedEnglishIndex, adapter: UnifiedEnglishPages): JSONObject {
        check(Build.HARDWARE == "ranchu" && Build.MODEL.startsWith("sdk_"))
        check(!Lexicon.learningEnabled && V3Prefs.enabled(ctx, V3Prefs.EN_CORRECT) &&
            V3Prefs.enabled(ctx, V3Prefs.RECOGNIZE_ENGLISH) && V3Prefs.enabled(ctx, V3Prefs.MIXED))
        val report = ExactLookupParity.verify(ctx, index::contains)
        val common = EnglishInput::class.java.getDeclaredField("common")
            .apply { isAccessible = true }.get(null) as List<String>
        val names = EnglishInput::class.java.getDeclaredField("names")
            .apply { isAccessible = true }.get(null) as Map<String, String>
        val contractions = EnglishInput::class.java.getDeclaredField("contractions")
            .apply { isAccessible = true }.get(null) as List<String>
        val ordered = LinkedHashSet<String>().apply { addAll(common); addAll(names.keys) }
        ctx.assets.open("glide-english.tsv").bufferedReader().useLines { lines ->
            lines.forEach { ordered.add(it.substringBefore('\t')) }
        }
        val words = ordered.toList()
        val ordinals = words.withIndex().associate { it.value to it.index }
        val actual = index.ordered()
        val discrepancies = JSONArray()
        fun mismatch(route: String, raw: String, expected: Any?, observed: Any?) {
            discrepancies.put(JSONObject().put("route", route).put("input", raw)
                .put("expected", expected ?: JSONObject.NULL).put("observed", observed ?: JSONObject.NULL))
        }
        if (index.size != words.size) mismatch("size", "", words.size, index.size)
        for (i in 0 until maxOf(words.size, actual.size)) {
            if (words.getOrNull(i) != actual.getOrNull(i))
                mismatch("order", i.toString(), words.getOrNull(i), actual.getOrNull(i))
        }
        val digest = MessageDigest.getInstance("SHA-256")
        for (word in actual) { digest.update(word.toByteArray()); digest.update(10.toByte()) }
        report.put("orderedCount", actual.size)
            .put("orderedSha256", digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) })

        // Build expected prefix pages in insertion order, independently of binary search.
        val prefixes = HashMap<String, MutableList<String>>()
        for (word in words) for (n in 1..word.length) {
            val list = prefixes.getOrPut(word.take(n)) { ArrayList(1) }
            if (list.size < 12) list.add(word)
        }
        for ((prefix, expected) in prefixes) {
            val observed = index.prefix(prefix)
            if (expected != observed) mismatch("prefix", prefix, JSONArray(expected), JSONArray(observed))
        }
        report.put("prefixCount", prefixes.size)

        // Independent oracle: enumerate one insertion, deletion, substitution or
        // adjacent transposition. Restore length-bucket order, then original order.
        fun nearby(raw: String): List<String> {
            val matches = HashSet<String>()
            fun add(word: String) {
                if (word.length > 2 && word in ordered) matches.add(word)
            }
            add(raw)
            for (i in 0..raw.length) {
                val head = raw.take(i)
                val rest = raw.drop(i)
                for (letter in 'a'..'z') add(head + letter + rest)
                if (rest.isEmpty()) continue
                val tail = rest.drop(1)
                add(head + tail)
                for (letter in 'a'..'z') add(head + letter + tail)
                if (rest.length > 1) add(head + rest[1] + rest[0] + rest.drop(2))
            }
            // The separately shrunk APK does not retain ComparisonsKt.compareValues.
            return matches.sortedWith(Comparator { a, b ->
                if (a.length != b.length) a.length - b.length
                else ordinals.getValue(a) - ordinals.getValue(b)
            }).take(8)
        }

        fun same(a: Cand, b: Cand) = a === b ||
            (a.w == b.w && a.n == b.n && a.py == b.py && a.inputDisplay == b.inputDisplay &&
                a.correction == b.correction && a.score == b.score && a.abbr == b.abbr &&
                a.mask.contentEquals(b.mask) && a.sentence == b.sentence && a.fuzzy == b.fuzzy &&
                a.e === b.e && a.nativeChoice === b.nativeChoice &&
                a.secondaryRepair == b.secondaryRepair && a.repairBackfill == b.repairBackfill)
        fun page(items: List<Cand>) = JSONArray(items.mapIndexed { i, cand ->
            JSONObject().put("rank", i + 1).put("word", cand.w).put("n", cand.n)
                .put("py", cand.py ?: JSONObject.NULL).put("inputDisplay", cand.inputDisplay ?: JSONObject.NULL)
                .put("correction", cand.correction).put("score", cand.score.toString())
                .put("abbr", cand.abbr).put("fuzzy", cand.fuzzy).put("sentence", cand.sentence)
                .put("mask", cand.mask?.contentToString() ?: JSONObject.NULL)
                .put("hasEntry", cand.e != null).put("hasNative", cand.nativeChoice != null)
        })
        val examples = JSONArray()
        fun compare(route: String, raw: String, expected: List<Cand>, observed: List<Cand>, target: String? = null) {
            val equal = expected.size == observed.size && expected.indices.all { same(expected[it], observed[it]) }
            if (!equal) mismatch(route, raw, page(expected), page(observed))
            if (target == null) return
            val at = observed.indexOfFirst { it.w == target && it.n == raw.length && !it.correction &&
                (route != "recognize" || it.inputDisplay == raw) }
            if (at < 0) mismatch("target", raw, target, page(observed))
            examples.put(JSONObject().put("input", raw).put("route", route).put("expected", target)
                .put("rank", at + 1).put("page", page(observed.take(maxOf(12, at + 1))))
                .put("passed", equal && at >= 0))
        }

        val keys = linkedSetOf("", "i", "I", "a", "A", "iM", "itS", "wo", "git", "GIT", "Git", "GitHub",
            "ChatGPT", "helo", "ehllo", "hellp", "helloo", "gituhb", "gihtub", "githubx", "githb",
            "DON", "Don't", "d'on't", "he1o", "a".repeat(32), "z".repeat(33), "zzzzzzzzzz")
        keys.addAll(common)
        keys.addAll(names.keys)
        for (word in contractions) {
            val lower = word.lowercase().replace("'", "")
            keys.addAll(listOf(lower.take(2), lower, lower.replaceFirstChar { it.uppercase() }, lower.uppercase()))
        }
        val seeds = listOf("the", "world", "hello", "today", "thanks", "github", "codex", "android",
            "chatgpt", "keyboard", "javascript", "typescript", "tomorrow")
        for (word in seeds) for (i in listOf(0, word.length / 2, word.lastIndex)) {
            keys.add(word.removeRange(i, i + 1))
            keys.add(word.replaceRange(i, i + 1, "x"))
            keys.add(word.replaceRange(i, i, "z"))
            val j = minOf(i, word.length - 2)
            keys.add(word.replaceRange(j, j + 2, word.substring(j, j + 2).reversed()))
        }
        val nearbyKeys = keys.map { it.lowercase() }.distinct().filter { it.length >= 3 }
        for (raw in nearbyKeys) {
            val expected = nearby(raw)
            val observed = index.nearby(raw)
            if (expected != observed) mismatch("nearby", raw, JSONArray(expected), JSONArray(observed))
        }
        for (raw in keys) for (enabled in listOf(false, true)) {
            val expected = EnglishInput.candidates(ctx, raw, enabled)
            val observed = adapter.candidates(raw, enabled)
            compare(if (enabled) "correction" else "prefixPage", raw, expected, observed,
                if (raw == "helo" && enabled) "hello" else null)
            if (observed.any { it.n != raw.length }) mismatch("consume", raw, raw.length, page(observed))
        }
        report.put("nearbyCount", nearbyKeys.size).put("candidateCount", keys.size * 2)
            .put("contractionCount", contractions.size)

        val mixedBase = listOf(Cand("你", 2, null, 3f, py = "ni"),
            Cand("你好", 5, null, 9f, py = "ni hao"), Cand("拟好", 5, null, 8f, py = "ni'hao"),
            Cand("你好", 5, null, 7f, py = "nihao"), Cand("泥号", 5, null, 6f, py = "ni hao"),
            Cand("相似", 5, null, 5f, py = "ni hu"), Cand("text", 5, null, 4f, py = "ni hao"))
        val mixedInputs = listOf("nihaohello", "nihaogithub", "nihaochatgpt", "nihaozzzzzzzzz",
            "nihaohe", "nihaoHello", "nihao'git", "niworld", "niphone", "nihaoabc")
        for (raw in mixedInputs) compare("mixed", raw, EnglishInput.mixed(ctx, raw, mixedBase),
            adapter.mixed(raw, mixedBase), if (raw == "nihaohello") "你好hello" else null)
        report.put("mixedCount", mixedInputs.size)

        val actualEngine = mapOf("fan" to "fan", "man" to "man", "can" to "can",
            "github" to "GitHub", "chatgpt" to "ChatGPT")
        val recognize = linkedSetOf("", "sj", "yw", "ChatGPT", "zzzzzzzzzz", "you'", "g1t")
        recognize.addAll(actualEngine.keys)
        recognize.addAll(common)
        recognize.addAll(names.keys)
        try {
            for (raw in recognize) {
                val base = if (raw in actualEngine) {
                    PinyinEngine.endInput()
                    PinyinEngine.candidates(raw.map(Char::toString), true)
                } else {
                    val label = names[raw] ?: raw
                    listOf(Cand("中", 1, null, 3f), Cand(label, raw.length, null, 1f),
                        Cand(label, 1, null, 2f))
                }
                compare("recognize", raw, EnglishInput.recognize(ctx, raw, base),
                    adapter.recognize(raw, base), actualEngine[raw])
            }
        } finally { PinyinEngine.endInput() }
        return report.put("recognizeCount", recognize.size).put("adapterPages", examples)
            .put("mismatches", discrepancies).put("mismatchCount", discrepancies.length())
            .put("passed", discrepancies.length() == 0)
    }
}
