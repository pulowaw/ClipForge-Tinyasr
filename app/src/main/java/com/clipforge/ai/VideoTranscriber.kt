package com.clipforge.ai

import android.content.Context
import android.net.Uri
import org.json.JSONArray

class VideoTranscriber(
    context: Context,
    private val asr: NativeAsr
) {
    private val decoder = AudioDecoder(context)

    fun transcribe(
        uri: Uri,
        language: String,
        onPartialResult: (String) -> Unit = {}
    ): String {
        var session = asr.createSession(language)
        val allResults = JSONArray()

        fun append(json: String) {
            val part = JSONArray(json)
            for (i in 0 until part.length()) {
                allResults.put(part.get(i))
            }
        }

        try {
            decoder.decode(uri) { audio ->
                append(asr.push(session, audio))
                onPartialResult(allResults.toString())
            }

            append(asr.finishSession(session))
            session = 0L

            return SubtitleSegmenter.groupWords(allResults.toString())
        } finally {
            if (session != 0L) {
                asr.destroySession(session)
            }
        }
    }
}
