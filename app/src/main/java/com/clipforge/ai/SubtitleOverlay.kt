package com.clipforge.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.media3.common.util.Size
import androidx.media3.effect.BitmapOverlay
import org.json.JSONArray
import java.io.File
import kotlin.math.max

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SubtitleOverlay(
    private val cues: List<Cue>,
    private val defaultStyle: SubtitleStyle = SubtitleStyle()
) : BitmapOverlay() {

    data class Cue(
        val startUs: Long,
        val endUs: Long,
        val text: String,
        val style: SubtitleStyle = SubtitleStyle()
    )

    private var width = 720
    private var height = 1280

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        width = videoSize.width.coerceAtLeast(1)
        height = videoSize.height.coerceAtLeast(1)
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // Draw every active layer, not just the first one: regular text and subtitles
        // may overlap intentionally on separate timeline lanes.
        cues.filter { presentationTimeUs in it.startUs..it.endUs }.forEach { cue ->
            drawCue(canvas, cue, presentationTimeUs)
        }
        return bitmap
    }

    private fun drawCue(canvas: Canvas, cue: Cue, presentationTimeUs: Long) {
        val style = cue.style
        val path = style.fontPath
        val typeface = if (!path.isNullOrBlank() && File(path).isFile) {
            runCatching { Typeface.createFromFile(path) }.getOrDefault(
                Typeface.create(style.fontName, Typeface.BOLD)
            )
        } else Typeface.create(style.fontName, Typeface.BOLD)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.textColor
            textAlign = Paint.Align.CENTER
            this.typeface = typeface
            this.style = Paint.Style.FILL
            textSize = width * style.textSize
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = style.strokeColor
            textAlign = Paint.Align.CENTER
            this.typeface = typeface
            this.style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeWidth = style.strokeWidth
            textSize = textPaint.textSize
        }

        val maxTextWidth = width * 0.88f
        val lines = mutableListOf<String>()
        cue.text.lines().forEach { paragraph ->
            var current = ""
            paragraph.split(Regex("\\s+")).forEach { word ->
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (textPaint.measureText(candidate) > maxTextWidth && current.isNotEmpty()) {
                    lines.add(current)
                    current = word
                } else current = candidate
            }
            if (current.isNotEmpty()) lines.add(current)
        }
        val visibleLines = if (lines.size <= 3) lines else lines.take(2) + lines.drop(2).joinToString(" ")
        while (visibleLines.any { textPaint.measureText(it) > maxTextWidth } &&
            textPaint.textSize > width * style.textSize * 0.72f) {
            textPaint.textSize *= 0.96f
        }
        strokePaint.textSize = textPaint.textSize

        val lineHeight = textPaint.fontSpacing
        val paddingX = width * 0.035f
        val paddingY = width * 0.018f
        val boxHeight = visibleLines.size * lineHeight + paddingY * 2
        val centerX = width * style.horizontalPosition.coerceIn(0.02f, 0.98f)
        val centerY = height * style.verticalPosition.coerceIn(0.02f, 0.98f)
        val boxWidth = minOf(maxTextWidth + paddingX * 2, width * 0.96f)
        val box = RectF(
            (centerX - boxWidth / 2).coerceAtLeast(width * 0.01f),
            centerY - boxHeight / 2,
            (centerX + boxWidth / 2).coerceAtMost(width * 0.99f),
            centerY + boxHeight / 2
        )

        val duration = (cue.endUs - cue.startUs).coerceAtLeast(1L)
        val progress = ((presentationTimeUs - cue.startUs).toFloat() / duration).coerceIn(0f, 1f)
        val alpha = when (style.animation) {
            "Появление", "Плавно" -> (progress * 8f).coerceIn(0f, 1f)
            else -> 1f
        }
        textPaint.alpha = (alpha * 255).toInt()
        strokePaint.alpha = textPaint.alpha

        if (style.backgroundEnabled) {
            val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = style.backgroundColor
                this.alpha = ((style.backgroundColor ushr 24) * alpha).toInt().coerceIn(0, 255)
            }
            canvas.drawRoundRect(box, width * 0.025f, width * 0.025f, background)
        }

        var y = centerY - (visibleLines.size - 1) * lineHeight / 2 -
            (textPaint.ascent() + textPaint.descent()) / 2
        visibleLines.forEach { line ->
            if (style.strokeEnabled) canvas.drawText(line, centerX, y, strokePaint)
            canvas.drawText(line, centerX, y, textPaint)
            y += lineHeight
        }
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
                val item = array.optJSONObject(i) ?: continue
                val text = item.optString("text").trim()
                if (text.isEmpty()) continue
                val start = (item.optDouble("start") * 1000).toLong()
                val end = (item.optDouble("end") * 1000).toLong()
                if (end <= clipStartMs || start >= clipEndMs) continue
                val cueStyle = if (item.has("style")) {
                    val obj = item.optJSONObject("style")
                    if (obj == null) style else style.copy(
                        fontName = obj.optString("fontName", style.fontName),
                        fontPath = obj.optString("fontPath", style.fontPath ?: "").takeIf { it.isNotBlank() },
                        textSize = obj.optDouble("textSize", style.textSize.toDouble()).toFloat(),
                        verticalPosition = obj.optDouble("verticalPosition", style.verticalPosition.toDouble()).toFloat(),
                        horizontalPosition = obj.optDouble("horizontalPosition", style.horizontalPosition.toDouble()).toFloat(),
                        textColor = obj.optInt("textColor", style.textColor),
                        backgroundColor = obj.optInt("backgroundColor", style.backgroundColor),
                        backgroundEnabled = obj.optBoolean("backgroundEnabled", style.backgroundEnabled),
                        strokeEnabled = obj.optBoolean("strokeEnabled", style.strokeEnabled),
                        strokeColor = obj.optInt("strokeColor", style.strokeColor),
                        strokeWidth = obj.optDouble("strokeWidth", style.strokeWidth.toDouble()).toFloat(),
                        animation = obj.optString("animation", style.animation)
                    )
                } else style
                cues.add(Cue(
                    (start - clipStartMs).coerceAtLeast(0) * 1000,
                    (end - clipStartMs).coerceAtMost(clipEndMs - clipStartMs) * 1000,
                    text,
                    cueStyle
                ))
            }
            return SubtitleOverlay(cues, style)
        }
    }
}
