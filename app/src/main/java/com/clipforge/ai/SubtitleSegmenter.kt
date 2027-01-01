package com.clipforge.ai

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/** Converts word-level ASR timestamps into readable subtitle phrases. */
object SubtitleSegmenter {
    private const val MAX_CHARS = 34
    private const val MAX_PHRASE_MS = 2400L
    private const val MAX_GAP_MS = 420L
    private const val MIN_CUE_MS = 620L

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

        val phrases = mutableListOf<Word>()
        var phraseText = ""
        var phraseStart = 0L
        var phraseEnd = 0L
        fun flush() {
            if (phraseText.isNotBlank()) {
                phrases.add(Word(phraseText.trim(), phraseStart, phraseEnd))
                phraseText = ""
            }
        }

        for (word in words) {
            if (phraseText.isEmpty()) {
                phraseText = word.text
                phraseStart = word.start
                phraseEnd = word.end
                continue
            }
            val gap = (word.start - phraseEnd).coerceAtLeast(0L)
            val candidate = "$phraseText ${word.text}"
            val duration = word.end - phraseStart
            val endsSentence = phraseText.lastOrNull()?.let { it in listOf('.', '!', '?', '…') } == true
            val canJoin = (!endsSentence || phraseEnd - phraseStart < MIN_CUE_MS) && gap <= MAX_GAP_MS &&
                candidate.length <= MAX_CHARS && duration <= MAX_PHRASE_MS
            if (canJoin) {
                phraseText = candidate
                phraseEnd = max(phraseEnd, word.end)
            } else {
                flush()
                phraseText = word.text
                phraseStart = word.start
                phraseEnd = word.end
            }
        }
        flush()

        val result = JSONArray()
        for (i in phrases.indices) {
            val phrase = phrases[i]
            val nextStart = phrases.getOrNull(i + 1)?.start
            val desiredEnd = max(phrase.end, phrase.start + MIN_CUE_MS)
            val safeEnd = if (nextStart != null) minOf(desiredEnd, nextStart) else desiredEnd
            result.put(JSONObject().put("text", phrase.text)
                .put("start", phrase.start / 1000.0)
                .put("end", max(phrase.end, safeEnd) / 1000.0))
        }
        return result.toString()
    }
}
