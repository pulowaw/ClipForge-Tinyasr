package com.clipforge.ai

import android.net.Uri
import android.os.Bundle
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
    private lateinit var processButton: Button
    private lateinit var progress: ProgressBar

    private val picker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        selectedVideo = uri
        status.text = if (uri != null) {
            "Видео выбрано"
        } else {
            "Видео не выбрано"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 32, 24, 24)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val title = TextView(this).apply {
            text = "ClipForge AI"
            textSize = 28f
            gravity = Gravity.CENTER
        }

        val description = TextView(this).apply {
            text = "Офлайн-нарезка видео и распознавание речи"
            textSize = 14f
            gravity = Gravity.CENTER
        }

        val chooseButton = Button(this).apply {
            text = "Выбрать видео"
            setOnClickListener {
                picker.launch("video/*")
            }
        }

        status = TextView(this).apply {
            text = "Видео не выбрано"
            textSize = 15f
            gravity = Gravity.CENTER
        }

        val durationLabel = TextView(this).apply {
            text = "Длительность одного фрагмента (секунды)"
            textSize = 16f
        }

        duration = EditText(this).apply {
            setText("60")
            inputType = 2
            hint = "Например: 45"
        }

        val languageLabel = TextView(this).apply {
            text = "Язык распознавания"
            textSize = 16f
        }

        language = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Русский", "English", "Українська")
            )
        }

        subtitles = CheckBox(this).apply {
            text = "Автоматические субтитры"
            isChecked = true
        }

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }

        processButton = Button(this).apply {
            text = "Обработать видео"
            setOnClickListener {
                startProcessing()
            }
        }

        root.addView(title)
        root.addView(description)
        root.addView(chooseButton)
        root.addView(status)
        root.addView(durationLabel)
        root.addView(duration)
        root.addView(languageLabel)
        root.addView(language)
        root.addView(subtitles)
        root.addView(progress)
        root.addView(processButton)

        setContentView(root)
    }

    private fun startProcessing() {
        val uri = selectedVideo

        if (uri == null) {
            status.text = "Сначала выбери видео"
            return
        }

        val seconds = duration.text.toString().toIntOrNull()

        if (seconds == null || seconds !in 1..3600) {
            status.text = "Укажи длительность от 1 до 3600 секунд"
            return
        }

        val selectedLanguage = when (language.selectedItemPosition) {
            0 -> "ru"
            1 -> "en"
            else -> "uk"
        }

        val makeSubtitles = subtitles.isChecked

        processButton.isEnabled = false
        progress.visibility = View.VISIBLE
        progress.isIndeterminate = true
        status.text = "Подготовка..."

        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    var transcript = "[]"

                    if (makeSubtitles) {
                        val asr = NativeAsr(this@MainActivity)

                        try {
                            asr.load()

                            transcript = VideoTranscriber(
                                this@MainActivity,
                                asr
                            ).transcribe(uri, selectedLanguage)
                        } finally {
                            asr.close()
                        }
                    }

                    val splitter = VideoSplitter(this@MainActivity)

                    val videos = splitter.split(
                        uri,
                        seconds,
                        if (makeSubtitles) transcript else null
                    ) { current, total ->
                        runOnUiThread {
                            progress.isIndeterminate = false
                            progress.progress = current * 100 / total
                            status.text = "Нарезка видео: $current из $total"
                        }
                    }

                    val subtitleFiles = if (makeSubtitles) {
                        SubtitleWriter().writeForSegments(
                            transcript,
                            videos,
                            seconds
                        )
                    } else {
                        emptyList()
                    }

                    Pair(videos, subtitleFiles)
                }

                status.text = buildString {
                    append("Готово!\n")
                    append("Видео: ${result.first.size}\n")
                    append("Файлы субтитров: ${result.second.size}\n")
                    append("Папка: Android/data/com.clipforge.ai/files/Movies/ClipForge")
                }

                progress.progress = 100

            } catch (e: Exception) {
                status.text = "Ошибка: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                processButton.isEnabled = true
                progress.visibility = View.GONE
            }
        }
    }
}
