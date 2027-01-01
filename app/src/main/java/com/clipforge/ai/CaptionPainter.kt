package com.clipforge.ai

import android.content.res.AssetManager
import android.graphics.*
import java.io.File

internal val studioMotions = listOf("Нет", "Появление", "Прыжок", "Плавно", "Слева", "Снизу")

internal object StudioFonts {
    val bundled = listOf("RussoOne", "Lobster", "Caveat", "Unbounded", "Comfortaa", "RubikMonoOne", "Play", "CormorantGaramond")
    val names = bundled + listOf("sans-serif", "sans-serif-medium", "sans-serif-black", "serif", "casual", "monospace")
    private val cache = android.util.LruCache<String, Typeface>(12)
    private val builtIn = java.util.concurrent.ConcurrentHashMap<String, Typeface>()
    fun load(assets: AssetManager) {
        bundled.forEach { name ->
            if (builtIn[name] == null) runCatching { builtIn.put(name, Typeface.createFromAsset(assets, "studio/$name.ttf")) }
        }
    }
    fun face(s: SubtitleStyle): Typeface {
        val file = s.fontPath
        if (!file.isNullOrBlank() && File(file).isFile) {
            cache.get(file)?.let { return it }
            runCatching { Typeface.createFromFile(file) }.getOrNull()?.let { cache.put(file, it); return it }
        }
        return builtIn[s.fontName] ?: Typeface.create(s.fontName, Typeface.NORMAL)
    }
}

internal fun studioPresets(): List<Pair<String, SubtitleStyle>> = listOf(
    "Импульс" to SubtitleStyle(fontName = "RussoOne", textSize = 0.066f, textColor = 0xFFE4FF45.toInt(),
        backgroundEnabled = false, strokeColor = 0xFF101016.toInt(), strokeWidth = 5f, animation = "Прыжок"),
    "Маркер" to SubtitleStyle(fontName = "Unbounded", textSize = 0.052f, textColor = 0xFF101016.toInt(),
        backgroundColor = 0xFFCAFF57.toInt(), strokeEnabled = false, animation = "Снизу"),
    "Акцент" to SubtitleStyle(fontName = "RubikMonoOne", textSize = 0.054f, textColor = 0xFFFFFFFF.toInt(),
        backgroundColor = 0xFFF44355.toInt(), strokeEnabled = false, animation = "Прыжок"),
    "Ультра" to SubtitleStyle(fontName = "Play", textSize = 0.065f, textColor = 0xFF56FFEC.toInt(),
        backgroundEnabled = false, strokeColor = 0xFF11112E.toInt(), strokeWidth = 5f, animation = "Слева"),
    "Малина" to SubtitleStyle(fontName = "Lobster", textSize = 0.078f, textColor = 0xFFFFA1CB.toInt(),
        backgroundEnabled = false, strokeColor = 0xFF4A0F36.toInt(), strokeWidth = 5f, animation = "Плавно"),
    "Манго" to SubtitleStyle(fontName = "RussoOne", textSize = 0.07f, textColor = 0xFFFFBE48.toInt(),
        backgroundEnabled = false, strokeColor = 0xFF271529.toInt(), strokeWidth = 5f, animation = "Прыжок"),
    "Дневник" to SubtitleStyle(fontName = "Caveat", textSize = 0.087f, textColor = 0xFFFFF5D4.toInt(),
        backgroundEnabled = false, strokeColor = 0xFF221822.toInt(), strokeWidth = 5f, animation = "Плавно"),
    "Письмо" to SubtitleStyle(fontName = "CormorantGaramond", textSize = 0.078f, textColor = 0xFF382A22.toInt(),
        backgroundColor = 0xFFFFF0D7.toInt(), strokeEnabled = false, animation = "Появление"),
    "Облако" to SubtitleStyle(fontName = "Comfortaa", textSize = 0.054f, textColor = 0xFFFFFFFF.toInt(),
        backgroundColor = 0xFF6652CF.toInt(), strokeEnabled = false, animation = "Снизу"),
    "Афиша" to SubtitleStyle(fontName = "RubikMonoOne", textSize = 0.055f, textColor = 0xFF17131B.toInt(),
        backgroundColor = 0xFFFFFFFF.toInt(), strokeEnabled = false, animation = "Слева"),
    "Вечер" to SubtitleStyle(fontName = "Lobster", textSize = 0.072f, textColor = 0xFFFFFFFF.toInt(),
        backgroundColor = 0xFF872F58.toInt(), strokeEnabled = false, animation = "Плавно"),
    "Титры" to SubtitleStyle(fontName = "CormorantGaramond", textSize = 0.068f, textColor = 0xFFFFFFFF.toInt(),
        backgroundEnabled = false, strokeColor = 0xFF171820.toInt(), strokeWidth = 5f, animation = "Плавно"),
    "Подкаст" to SubtitleStyle(fontName = "Play", textSize = 0.059f, textColor = 0xFFFFFFFF.toInt(),
        backgroundColor = 0xFF1B2238.toInt(), strokeEnabled = false, animation = "Снизу"),
    "Лёд" to SubtitleStyle(fontName = "Unbounded", textSize = 0.055f, textColor = 0xFFBEE8FF.toInt(),
        backgroundEnabled = false, strokeColor = 0xFF153B74.toInt(), strokeWidth = 5f, animation = "Появление"),
    "Скетч" to SubtitleStyle(fontName = "Caveat", textSize = 0.088f, textColor = 0xFF211D32.toInt(),
        backgroundColor = 0xFFFFCF52.toInt(), strokeEnabled = false, animation = "Прыжок"),
    "Сирень" to SubtitleStyle(fontName = "Comfortaa", textSize = 0.064f, textColor = 0xFFE6C7FF.toInt(),
        backgroundEnabled = false, strokeColor = 0xFF281340.toInt(), strokeWidth = 5f, animation = "Слева"),
 ) + listOf("Классика", "Жирный", "Минимализм", "Кино", "Неон").map { it to SubtitleStyle.template(it) }

internal fun formatCaptionText(content: String, textCase: String): String = when (textCase) {
    "Строчные" -> content.lowercase(java.util.Locale.getDefault())
    "Первая заглавная" -> content.lowercase(java.util.Locale.getDefault()).replaceFirstChar {
        if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
    }
    "ЗАГЛАВНЫЕ" -> content.uppercase(java.util.Locale.getDefault())
    else -> content
}

internal fun paintCaption(canvas: Canvas, width: Int, height: Int, content: String, style: SubtitleStyle, elapsedUs: Long) {
        if (width <= 0 || height <= 0) return
        val typeface = StudioFonts.face(style)
        val displayContent = formatCaptionText(content, style.textCase)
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
            strokeWidth = style.strokeWidth * width / 720f
            textSize = textPaint.textSize
        }

        // Reserve room for the stroke itself; measuring only the glyph fill lets thick
        // outlines extend beyond the available line width and get clipped at the edges.
        val strokeOutset = if (style.strokeEnabled) strokePaint.strokeWidth / 2f + width * 0.006f else 0f
        val maxTextWidth = (width * 0.88f - strokeOutset * 2f).coerceAtLeast(width * 0.5f)
        val lines = mutableListOf<String>()
        displayContent.lines().forEach { paragraph ->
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
        val boxWidth = minOf((visibleLines.maxOfOrNull { textPaint.measureText(it) } ?: 0f) + 2 * paddingX, width * 0.96f)
        val half = boxWidth / 2
        val centerX = (width * style.horizontalPosition).coerceIn(0f, width.toFloat())
        val margin = minOf(boxHeight / 2, height / 2f)
        val centerY = (height * style.verticalPosition).coerceIn(margin, height - margin)
        val box = RectF(centerX - half, centerY - boxHeight / 2, centerX + half, centerY + boxHeight / 2)
        val t = (elapsedUs / 260000f).coerceIn(0f, 1f)
        val offset = (1f - t) * textPaint.textSize
        val checkpoint = canvas.save()
        when (style.animation) {
            "Слева" -> canvas.translate(-offset, 0f)
            "Снизу" -> canvas.translate(0f, offset)
            "Прыжок" -> canvas.scale(.65f + .35f*t, .65f + .35f*t, centerX, centerY)
        }
        val alpha = when (style.animation) {
            "Появление" -> (elapsedUs / 220000f).coerceIn(0f, 1f)
            "Плавно" -> (elapsedUs / 450000f).coerceIn(0f, 1f)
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
        canvas.restoreToCount(checkpoint)
}