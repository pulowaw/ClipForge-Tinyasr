package com.clipforge.ai

import android.graphics.Color

data class SubtitleStyle(
    val fontName: String = "sans-serif",
    val fontPath: String? = null,
    val textSize: Float = 0.045f,
    val verticalPosition: Float = 0.82f,
    val textColor: Int = Color.WHITE,
    val backgroundColor: Int = Color.argb(190, 0, 0, 0),
    val backgroundEnabled: Boolean = true,
    val strokeEnabled: Boolean = true,
    val strokeColor: Int = Color.BLACK,
    val strokeWidth: Float = 3.5f,
    val horizontalPosition: Float = 0.5f,
    val animation: String = "Нет",
    val textCase: String = "Как введено"
) {
    companion object {
        fun template(name: String): SubtitleStyle = when (name) {
            "Классика" -> SubtitleStyle()
            "Жирный" -> SubtitleStyle(fontName = "sans-serif-black", textSize = 0.052f,
                verticalPosition = 0.78f, strokeWidth = 5f)
            "Минимализм" -> SubtitleStyle(fontName = "sans-serif", textSize = 0.038f,
                verticalPosition = 0.86f, backgroundEnabled = false, strokeWidth = 2f)
            "Кино" -> SubtitleStyle(fontName = "serif", textSize = 0.043f,
                verticalPosition = 0.88f, backgroundColor = Color.argb(160, 0, 0, 0),
                strokeWidth = 2.5f)
            "Неон" -> SubtitleStyle(fontName = "sans-serif-condensed", textSize = 0.05f,
                verticalPosition = 0.8f, textColor = Color.rgb(170, 245, 255),
                backgroundEnabled = false, strokeColor = Color.rgb(35, 40, 100), strokeWidth = 5f)
            else -> SubtitleStyle()
        }
    }
}
