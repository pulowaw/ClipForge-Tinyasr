package com.clipforge.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps ASR captions word-by-word and follows the original speech timing.
 * A word stays visible until the next word begins. During a long pause,
 * the last word is cleared shortly after its spoken end.
 */
object SubtitleSegmenter {
    private const val LONG_PAUSE_HOLD_MS = 700L

    private data class Word(val text: String, val start: Long, val end: Long)

    fun groupWords(json: String): String {
        val source = JSONArray(json)
        val words = mutableListOf<Word>()
        for (i in 0 until source.length()) {
            val item = source.optJSONObject(i) ?: continue
            // Short-form captions are cleaner without ASR punctuation. Remove punctuation
            // from each timed word while preserving the original word timing.
            val text = item.optString("text")
                .replace(Regex("[\\p{Punct}«»„“”‘’…—–]+"), "")
                .trim()
            val start = (item.optDouble("start", -1.0) * 1000.0).toLong().coerceAtLeast(0L)
            val end = (item.optDouble("end", -1.0) * 1000.0).toLong()
            if (text.isNotEmpty() && end > start) words.add(Word(text, start, end))
        }
        if (words.isEmpty()) return "[]"
        words.sortBy { it.start }

        val result = JSONArray()
        for (i in words.indices) {
            val word = words[i]
            val nextStart = words.getOrNull(i + 1)?.start
            // Do not move the word's start forward or impose an artificial
            // minimum duration: that makes captions lag behind the voice.
            // Keep it up to the next word; for a genuine pause, clear it
            // 700 ms after its spoken end instead of leaving it on screen.
            val naturalEnd = word.end + LONG_PAUSE_HOLD_MS
            val end = if (nextStart != null) minOf(nextStart, naturalEnd) else naturalEnd
            if (end <= word.start) continue

            result.put(
                JSONObject()
                    .put("text", word.text)
                    .put("start", word.start / 1000.0)
                    .put("end", end / 1000.0)
            )
        }
        return result.toString()
    }
}
