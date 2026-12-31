package com.clipforge.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.media3.common.util.Size
import androidx.media3.effect.BitmapOverlay
import org.json.JSONArray
import java.io.File

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SubtitleOverlay(
    private val cues: List<Cue>,
    private val style: SubtitleStyle = SubtitleStyle()
) : BitmapOverlay() {

    data class Cue(val startUs: Long, val endUs: Long, val text: String)

    private var width = 720
    private var height = 1280

    private val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@SubtitleOverlay.style.backgroundColor
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@SubtitleOverlay.style.textColor
        textAlign = Paint.Align.CENTER
        typeface = loadTypeface()
        this.style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@SubtitleOverlay.style.strokeColor
        textAlign = Paint.Align.CENTER
        typeface = loadTypeface()
        this.style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeWidth = this@SubtitleOverlay.style.strokeWidth
    }

    private fun loadTypeface(): Typeface {
        val path = style.fontPath
        if (!path.isNullOrBlank() && File(path).isFile) {
            return runCatching { Typeface.createFromFile(path) }.getOrDefault(
                Typeface.create(style.fontName, Typeface.BOLD)
            )
        }
        return Typeface.create(style.fontName, Typeface.BOLD)
    }

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        width = videoSize.width
        height = videoSize.height
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cue = cues.firstOrNull { presentationTimeUs in it.startUs..it.endUs }
            ?: return bitmap

        textPaint.textSize = width * style.textSize
        strokePaint.textSize = textPaint.textSize
        val maxTextWidth = width * 0.88f
        val lines = mutableListOf<String>()
        for (paragraph in cue.text.lines()) {
            var current = ""
            for (word in paragraph.split(Regex("\\s+"))) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (textPaint.measureText(candidate) > maxTextWidth && current.isNotEmpty()) {
                    lines.add(current)
                    current = word
                } else current = candidate
            }
            if (current.isNotEmpty()) lines.add(current)
        }
        val visibleLines = if (lines.size <= 2) lines else listOf(
            lines.first(), lines.drop(1).joinToString(" ")
        )
        while (visibleLines.any { textPaint.measureText(it) > maxTextWidth } &&
            textPaint.textSize > width * style.textSize * 0.72f) {
            textPaint.textSize *= 0.96f
        }
        strokePaint.textSize = textPaint.textSize

        val lineHeight = textPaint.fontSpacing
        val paddingX = width * 0.035f
        val paddingY = width * 0.018f
        val boxHeight = visibleLines.size * lineHeight + paddingY * 2
        val centerX = width * style.horizontalPosition.coerceIn(0.08f, 0.92f)
        val centerY = height * style.verticalPosition.coerceIn(0.12f, 0.94f)
        val boxWidth = minOf(maxTextWidth + paddingX * 2, width * 0.94f)
        val box = RectF(
            (centerX - boxWidth / 2).coerceAtLeast(width * 0.02f),
            centerY - boxHeight / 2,
            (centerX + boxWidth / 2).coerceAtMost(width * 0.98f),
            centerY + boxHeight / 2
        )

        if (style.backgroundEnabled) {
            background.color = style.backgroundColor
            canvas.drawRoundRect(box, width * 0.025f, width * 0.025f, background)
        }

        var y = centerY - (visibleLines.size - 1) * lineHeight / 2 -
            (textPaint.ascent() + textPaint.descent()) / 2
        for (line in visibleLines) {
            if (style.strokeEnabled) canvas.drawText(line, centerX, y, strokePaint)
            canvas.drawText(line, centerX, y, textPaint)
            y += lineHeight
        }
        return bitmap
    }

    companion object {
        fun fromJson(
            json: String,
            clipStartMs: Long,
            clipEndMs: Long,
            style: SubtitleStyle = SubtitleStyle()
        ): SubtitleOverlay {
            val array = JSONArray(json)
            val cues = mutableListOf<Cue>()
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val text = item.optString("text").trim()
                if (text.isEmpty()) continue
                val start = (item.optDouble("start") * 1000).toLong()
                val end = (item.optDouble("end") * 1000).toLong()
                if (end <= clipStartMs || start >= clipEndMs) continue
                cues.add(Cue(
                    (start - clipStartMs).coerceAtLeast(0) * 1000,
                    (end - clipStartMs).coerceAtMost(clipEndMs - clipStartMs) * 1000,
                    text
                ))
            }
            return SubtitleOverlay(cues, style)
        }
    }
}
