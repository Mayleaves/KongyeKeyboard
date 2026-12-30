package com.kongye.keyboard

import android.content.Context

/** All tone-marked readings from mozillazg/pinyin-data, not an inferred spelling
 * of the current first candidate. In particular polyphonic characters keep all
 * readings, while handwriting never changes how the pinyin keyboard is decoded.
 */
object HandwritingPinyin {
    @Volatile private var readings: Map<String, String> = emptyMap()
    @Volatile private var phrases: Map<String, String> = emptyMap()
    @Synchronized fun load(ctx: Context) {
        if (readings.isNotEmpty()) return
        val data = HashMap<String, String>()
        ctx.assets.open("handwriting-readings.tsv").bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val at = line.indexOf('\t')
                if (at > 0) data[line.substring(0, at)] = line.substring(at + 1)
            }
        }
        val words = HashMap<String, String>()
        ctx.assets.open("handwriting-phrases.tsv").bufferedReader().useLines { lines ->
            lines.forEach { line ->
                val at = line.indexOf('\t')
                if (at > 0) words[line.substring(0, at)] = line.substring(at + 1)
            }
        }
        phrases = words; readings = data
    }
    internal fun hasReading(character:String) = character in readings || RareHandwriting.reading(character) != null

    // Look up the intact code point first, even on Android versions whose
    // Unicode tables predate the character. The fallback index uses Char keys.
    private fun readingOf(char: String): String? {
        readings[char]?.let { return it }
        RareHandwriting.reading(char)?.let { return it }
        if (char.length != 1 || Character.UnicodeScript.of(char[0].code) != Character.UnicodeScript.HAN) return null
        return Lexicon.pinyinOf(char).takeIf { it.isNotBlank() && it != char }
    }

    fun candidateLabel(text: String): String? {
        if (text.isEmpty()) return null
        if (Character.charCount(text.codePointAt(0)) == text.length) return readingOf(text)
        phrases[text]?.let { return it }
        val out = ArrayList<String>()
        var at = 0
        while (at < text.length) {
            val point = text.codePointAt(at)
            val char = String(Character.toChars(point))
            val py = readingOf(char) ?: return null
            out.add(if (" / " in py) "($py)" else py)
            at += Character.charCount(point)
        }
        return out.joinToString(" ")
    }

    fun label(text: String): String = candidateLabel(text).orEmpty()
}
