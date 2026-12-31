package com.clipforge.ai

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var selectedVideo: Uri? = null
    private lateinit var status: TextView
    private lateinit var duration: EditText
    private lateinit var language: Spinner
    private lateinit var subtitles: CheckBox
    private lateinit var processButton: TextView
    private lateinit var progress: ProgressBar
    private lateinit var videoCard: LinearLayout

    private val bg = Color.rgb(12, 15, 23)
    private val panel = Color.rgb(23, 28, 40)
    private val accent = Color.rgb(125, 92, 255)
    private val muted = Color.rgb(155, 164, 183)
    private val white = Color.rgb(245, 247, 255)

    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        selectedVideo = uri
        status.text = if (uri != null) "Видео готово к обработке" else "Файл не выбран"
        status.setTextColor(if (uri != null) Color.rgb(125, 220, 170) else muted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0
        setContentView(buildScreen())
    }

    private fun buildScreen(): View {
        val scroll = ScrollView(this).apply { setBackgroundColor(bg); isFillViewport = true }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(28))
        }
        scroll.addView(root)

        val brand = TextView(this).apply {
            text = "CLIPFORGE  /  AI"
            textSize = 12f
            letterSpacing = 0.16f
            setTextColor(Color.rgb(164, 145, 255))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        root.addView(brand)

        val title = TextView(this).apply {
            text = "Твой контент.\nТвоя нарезка."
            textSize = 31f
            setTextColor(white)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(7))
        }
        root.addView(title)
        root.addView(label("Разделение видео и субтитры — полностью офлайн."))

        videoCard = card()
        videoCard.setPadding(dp(18), dp(18), dp(18), dp(18))
        val choose = TextView(this).apply {
            text = "＋   Выбрать исходное видео"
            textSize = 17f
            setTextColor(white)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(14))
            setOnClickListener { picker.launch("video/*") }
        }
        videoCard.addView(choose)
        status = label("MP4, MOV и другие поддерживаемые форматы").apply { textSize = 13f }
        videoCard.addView(status)
        videoCard.setOnClickListener { picker.launch("video/*") }
        root.addView(videoCard, marginTop(24))

        root.addView(sectionTitle("ПАРАМЕТРЫ НАРЕЗКИ"), marginTop(24))
        val settings = card()
        settings.setPadding(dp(18), dp(16), dp(18), dp(16))

        settings.addView(label("Длительность каждого фрагмента").apply { setTextColor(white); textSize = 15f })
        duration = EditText(this).apply {
            setText("60")
            hint = "Секунды, например 45"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            textSize = 17f
            setTextColor(white)
            setHintTextColor(muted)
            background = rounded(Color.rgb(34, 40, 55), 12)
            setPadding(dp(14), dp(11), dp(14), dp(11))
        }
        settings.addView(duration, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(10) })

        settings.addView(label("Язык распознавания").apply { setTextColor(white); textSize = 15f }, marginTop(18))
        language = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Русский", "English", "Українська"))
        }
        settings.addView(language, marginTop(6))

        subtitles = CheckBox(this).apply {
            text = "Автоматические субтитры"
            textSize = 15f
            setTextColor(white)
            isChecked = true
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        settings.addView(subtitles, marginTop(12))
        root.addView(settings, marginTop(10))

        root.addView(sectionTitle("ФОРМАТ ЭКСПОРТА"), marginTop(24))
        val format = card()
        format.setPadding(dp(18), dp(16), dp(18), dp(16))
        format.addView(label("9:16  ·  MP4 (H.264 + AAC)").apply { setTextColor(white); textSize = 15f })
        format.addView(label("Готовые файлы появятся в галерее: Movies/ClipForge").apply {
            textSize = 13f
            setPadding(0, dp(7), 0, 0)
        })
        root.addView(format, marginTop(10))

        processButton = TextView(this).apply {
            text = "  Нарезать видео  →  "
            gravity = Gravity.CENTER
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(accent, 16)
            setPadding(dp(16), dp(17), dp(16), dp(17))
            setOnClickListener { startProcessing() }
        }
        root.addView(processButton, marginTop(24))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        root.addView(progress, marginTop(14))
        val footer = label("CLIPFORGE AI  •  ЛОКАЛЬНАЯ ОБРАБОТКА").apply {
            textSize = 10f
            gravity = Gravity.CENTER
            letterSpacing = 0.12f
            setPadding(0, dp(25), 0, 0)
        }
        root.addView(footer)
        return scroll
    }

    private fun startProcessing() {
        val uri = selectedVideo ?: run { status.text = "Сначала выбери видео"; return }
        val seconds = duration.text.toString().toIntOrNull()
        if (seconds == null || seconds !in 1..3600) {
            status.text = "Длительность должна быть от 1 до 3600 секунд"
            return
        }
        val code = listOf("ru", "en", "uk")[language.selectedItemPosition]
        val makeSubtitles = subtitles.isChecked
        processButton.isEnabled = false
        processButton.alpha = 0.55f
        progress.visibility = View.VISIBLE
        progress.isIndeterminate = true
        status.text = "Подготовка видео…"

        lifecycleScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    var transcript = "[]"
                    if (makeSubtitles) {
                        val asr = NativeAsr(this@MainActivity)
                        try {
                            asr.load()
                            transcript = VideoTranscriber(this@MainActivity, asr).transcribe(uri, code)
                        } finally { asr.close() }
                    }
                    val videos = VideoSplitter(this@MainActivity).split(uri, seconds,
                        if (makeSubtitles) transcript else null) { current, total ->
                        runOnUiThread {
                            progress.isIndeterminate = false
                            progress.progress = current * 100 / total
                            status.text = "Создание фрагментов: $current / $total"
                        }
                    }
                    val srt = if (makeSubtitles) SubtitleWriter().writeForSegments(transcript, videos, seconds)
                        else emptyList()
                    val published = PublicMediaExporter(this@MainActivity).publish(videos, srt)
                    "Создано видео: ${published.first}\nФайлы субтитров: ${published.second}\nСохранено в Movies/ClipForge"
                }
                progress.progress = 100
                status.text = "✓ Готово!\n$summary"
                status.setTextColor(Color.rgb(125, 220, 170))
            } catch (e: Exception) {
                status.text = "Ошибка обработки: ${e.message ?: e.javaClass.simpleName}"
                status.setTextColor(Color.rgb(255, 130, 130))
            } finally {
                processButton.isEnabled = true
                processButton.alpha = 1f
                progress.visibility = View.GONE
            }
        }
    }

    private fun label(value: String) = TextView(this).apply { text = value; textSize = 14f; setTextColor(muted) }
    private fun sectionTitle(value: String) = TextView(this).apply {
        text = value; textSize = 11f; letterSpacing = 0.13f
        setTextColor(Color.rgb(164, 145, 255)); typeface = Typeface.DEFAULT_BOLD
    }
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(panel, 18)
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun marginTop(value: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(value) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
