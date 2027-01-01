package com.clipforge.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps ASR captions word-by-word while making very short words readable.
 * A following word is never allowed to overlap the previous caption.
 */
object SubtitleSegmenter {
    private const val MIN_WORD_MS = 300L
    private const val GAP_MS = 25L

    private data class Word(val text: String, val start: Long, val end: Long)

    fun groupWords(json: String): String {
        val source = JSONArray(json)
        val words = mutableListOf<Word>()
        for (i in 0 until source.length()) {
            val item = source.optJSONObject(i) ?: continue
            val text = item.optString("text").trim()
            val start = (item.optDouble("start", -1.0) * 1000.0).toLong().coerceAtLeast(0L)
            val end = (item.optDouble("end", -1.0) * 1000.0).toLong()
            if (text.isNotEmpty() && end > start) words.add(Word(text, start, end))
        }
        if (words.isEmpty()) return "[]"
        words.sortBy { it.start }

        val result = JSONArray()
        var previousEnd = 0L
        for (word in words) {
            // Preserve the ASR start whenever possible. If the preceding word
            // needs extra reading time, queue this word after it instead of
            // rendering two captions on top of each other.
            val start = maxOf(word.start, previousEnd + if (previousEnd > 0L) GAP_MS else 0L)
            val end = maxOf(word.end, start + MIN_WORD_MS)
            result.put(
                JSONObject()
                    .put("text", word.text)
                    .put("start", start / 1000.0)
                    .put("end", end / 1000.0)
            )
            previousEnd = end
        }
        return result.toString()
    }
}
