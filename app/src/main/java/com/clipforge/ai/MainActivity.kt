package com.clipforge.ai

import androidx.activity.ComponentActivity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {

    private var selectedVideo: android.net.Uri? = null
    private lateinit var videoLabel: TextView
    private lateinit var processButton: Button
    private lateinit var durationInput: EditText
    private lateinit var languageSpinner: Spinner
    private lateinit var subtitlesSwitch: Switch

    private val videoPicker =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                selectedVideo = uri
                videoLabel.text = "Видео выбрано:\n$uri"
                processButton.isEnabled = true
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 32, 28, 28)
            gravity = Gravity.TOP
        }

        fun addView(view: android.view.View, height: Int = -2) {
            root.addView(
                view,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    height
                ).apply {
                    bottomMargin = 18
                }
            )
        }

        addView(TextView(this).apply {
            text = "ClipForge AI"
            textSize = 30f
            setTypeface(null, android.graphics.Typeface.BOLD)
        })

        addView(TextView(this).apply {
            text = "Автоматическая нарезка видео и субтитры"
            textSize = 16f
        })

        addView(Button(this).apply {
            text = "Выбрать видео"
            setOnClickListener {
                videoPicker.launch("video/*")
            }
        })

        videoLabel = TextView(this).apply {
            text = "Видео не выбрано"
            textSize = 14f
        }
        addView(videoLabel)

        addView(TextView(this).apply {
            text = "Длительность одного клипа (секунды)"
            textSize = 16f
        })

        durationInput = EditText(this).apply {
            setText("60")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "Например: 45, 60, 90"
        }
        addView(durationInput)

        addView(TextView(this).apply {
            text = "Язык распознавания"
            textSize = 16f
        })

        languageSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Русский", "English", "Українська")
            )
        }
        addView(languageSpinner)

        subtitlesSwitch = Switch(this).apply {
            text = "Автоматические субтитры"
            isChecked = true
        }
        addView(subtitlesSwitch)

        processButton = Button(this).apply {
            text = "Обработать видео"
            isEnabled = false
            setOnClickListener {
                val duration = durationInput.text.toString().toIntOrNull()

                if (duration == null || duration <= 0) {
                    Toast.makeText(
                        this@MainActivity,
                        "Укажи длительность больше нуля",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }

                val language = listOf("ru", "en", "uk")
                    .getOrNull(languageSpinner.selectedItemPosition) ?: "ru"

                Toast.makeText(
                    this@MainActivity,
                    "Настройки приняты: ${duration}с, $language",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        addView(processButton)

        setContentView(root)
    }
}
