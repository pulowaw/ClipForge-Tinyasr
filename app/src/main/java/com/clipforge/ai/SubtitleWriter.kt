package com.clipforge.ai

import org.json.JSONArray
import java.io.File
import java.util.Locale

class SubtitleWriter {

    fun writeForSegments(
        json: String,
        videos: List<File>,
        segmentSeconds: Int,
        segmentDurationMs: Long? = null,
        totalDurationMs: Long? = null,
        partsCount: Int? = null
    ): List<File> {
        val subtitles = JSONArray(json)
        val result = mutableListOf<File>()
        val segmentMs = segmentDurationMs ?: segmentSeconds * 1000L

        for ((index, video) in videos.withIndex()) {
            val clipStart = if (partsCount != null && totalDurationMs != null)
                totalDurationMs * index / partsCount else index * segmentMs
            val clipEnd = if (partsCount != null && totalDurationMs != null)
                totalDurationMs * (index + 1) / partsCount else clipStart + segmentMs
            val entries = mutableListOf<String>()
            var number = 1

            for (i in 0 until subtitles.length()) {
                val item = subtitles.getJSONObject(i)
                val text = item.optString("text").trim()
                if (text.isEmpty()) continue

                val start = (item.optDouble("start") * 1000).toLong()
                val end = (item.optDouble("end") * 1000).toLong()

                if (end <= clipStart || start >= clipEnd) continue

                val localStart = (start - clipStart).coerceAtLeast(0)
                val localEnd = (end - clipStart).coerceAtMost(clipEnd - clipStart)

                if (localEnd <= localStart) continue

                entries.add(
                    "$number\n${timestamp(localStart)} --> ${timestamp(localEnd)}\n$text"
                )
                number++
            }

            val srt = File(
                video.parentFile,
                video.nameWithoutExtension + ".srt"
            )

            srt.writeText(
                if (entries.isEmpty()) "" else entries.joinToString("\n\n") + "\n",
                Charsets.UTF_8
            )

            result.add(srt)
        }

        return result
    }


    fun writeForRanges(
        json: String,
        videos: List<File>,
        ranges: List<Pair<Long, Long>>
    ): List<File> {
        val subtitles = JSONArray(json)
        val result = mutableListOf<File>()
        for ((index, video) in videos.withIndex()) {
            val (clipStart, clipEnd) = ranges[index]
            val entries = mutableListOf<String>()
            var number = 1
            for (i in 0 until subtitles.length()) {
                val item = subtitles.getJSONObject(i)
                val text = item.optString("text").trim()
                if (text.isEmpty()) continue
                val start = (item.optDouble("start") * 1000).toLong()
                val end = (item.optDouble("end") * 1000).toLong()
                if (end <= clipStart || start >= clipEnd) continue
                val localStart = (start - clipStart).coerceAtLeast(0)
                val localEnd = (end - clipStart).coerceAtMost(clipEnd - clipStart)
                if (localEnd <= localStart) continue
                entries.add("$number\\n${timestamp(localStart)} --> ${timestamp(localEnd)}\\n$text")
                number++
            }
            val srt = File(video.parentFile, video.nameWithoutExtension + ".srt")
            srt.writeText(if (entries.isEmpty()) "" else entries.joinToString("\\n\\n") + "\\n", Charsets.UTF_8)
            result.add(srt)
        }
        return result
    }

    private fun timestamp(ms: Long): String {
        val hours = ms / 3_600_000
        val minutes = (ms % 3_600_000) / 60_000
        val seconds = (ms % 60_000) / 1000
        val millis = ms % 1000

        return String.format(
            Locale.US,
            "%02d:%02d:%02d,%03d",
            hours, minutes, seconds, millis
        )
    }
}
