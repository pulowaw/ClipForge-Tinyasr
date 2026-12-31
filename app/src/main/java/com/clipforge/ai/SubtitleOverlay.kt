package com.clipforge.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.media3.common.util.Size
import androidx.media3.effect.BitmapOverlay
import org.json.JSONArray

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SubtitleOverlay(
    private val cues: List<Cue>
) : BitmapOverlay() {

    data class Cue(
        val startUs: Long,
        val endUs: Long,
        val text: String
    )

    private var width = 720
    private var height = 1280

    private val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 0, 0, 0)
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(
            "sans-serif-medium",
            android.graphics.Typeface.BOLD
        )
    }

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        width = videoSize.width
        height = videoSize.height
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val cue = cues.firstOrNull {
            presentationTimeUs in it.startUs..it.endUs
        } ?: return bitmap

        textPaint.textSize = width * 0.045f
        val maxTextWidth = width * 0.86f
        val lines = mutableListOf<String>()
        var current = ""

        for (word in cue.text.split(Regex("\\s+"))) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (textPaint.measureText(candidate) > maxTextWidth && current.isNotEmpty()) {
                lines.add(current)
                current = word
            } else {
                current = candidate
            }
        }
        if (current.isNotEmpty()) lines.add(current)

        val lineHeight = textPaint.fontSpacing
        val padding = width * 0.035f
        val boxHeight = lines.size * lineHeight + padding * 2
        val centerY = height * 0.82f

        val box = RectF(
            width * 0.04f,
            centerY - boxHeight / 2,
            width * 0.96f,
            centerY + boxHeight / 2
        )

        canvas.drawRoundRect(box, width * 0.025f, width * 0.025f, background)

        var y = centerY - (lines.size - 1) * lineHeight / 2 -
            (textPaint.ascent() + textPaint.descent()) / 2

        for (line in lines) {
            canvas.drawText(line, width / 2f, y, textPaint)
            y += lineHeight
        }

        return bitmap
    }

    companion object {
        fun fromJson(json: String, clipStartMs: Long, clipEndMs: Long): SubtitleOverlay {
            val array = JSONArray(json)
            val cues = mutableListOf<Cue>()

            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val text = item.optString("text").trim()
                if (text.isEmpty()) continue

                val start = (item.optDouble("start") * 1000).toLong()
                val end = (item.optDouble("end") * 1000).toLong()
                if (end <= clipStartMs || start >= clipEndMs) continue

                cues.add(
                    Cue(
                        (start - clipStartMs).coerceAtLeast(0) * 1000,
                        (end - clipStartMs).coerceAtMost(clipEndMs - clipStartMs) * 1000,
                        text
                    )
                )
            }
            return SubtitleOverlay(cues)
        }
    }
}
