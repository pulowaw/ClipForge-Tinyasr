package com.clipforge.ai

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.content.Context
import android.widget.TextView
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
        paintCaption(canvas, width, height, cue.text, cue.style, presentationTimeUs - cue.startUs)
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
                        animation = obj.optString("animation", style.animation),
                        textCase = obj.optString("textCase", style.textCase)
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


/** TextView that draws a real stroke around glyphs, then fills them. */
internal class OutlinedTextView(context: Context) : TextView(context) {
    var outlineColor: Int = android.graphics.Color.BLACK
    var outlineWidthPx: Float = 0f

    override fun onDraw(canvas: Canvas) {
        if (outlineWidthPx > 0f) {
            val originalStyle = paint.style
            val originalWidth = paint.strokeWidth
            val originalJoin = paint.strokeJoin
            val originalColor = currentTextColor
            val originalHinting = paint.hinting
            try {
                // TextView resets its internal TextPaint from currentTextColor during onDraw.
                // Change the TextView color state as well as Paint.Style so the outline is real.
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = outlineWidthPx.coerceAtLeast(1f)
                paint.strokeJoin = Paint.Join.ROUND
                setTextColor(outlineColor)
                super.onDraw(canvas)

                paint.style = Paint.Style.FILL
                setTextColor(originalColor)
                super.onDraw(canvas)
            } finally {
                setTextColor(originalColor)
                paint.style = originalStyle
                paint.strokeWidth = originalWidth
                paint.strokeJoin = originalJoin
                paint.hinting = originalHinting
            }
        } else {
            super.onDraw(canvas)
        }
    }
}
