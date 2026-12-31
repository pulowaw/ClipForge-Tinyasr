package com.clipforge.ai

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import kotlin.coroutines.resume

class MainActivity : ComponentActivity() {
    private var selectedVideo: Uri? = null
    private var pendingCutPoints: LongArray? = null
    private var subtitleStyle = SubtitleStyle()
    private var customFontPath: String? = null
    private lateinit var status: TextView
    private lateinit var duration: EditText
    private lateinit var language: Spinner
    private lateinit var splitMode: Spinner
    private lateinit var subtitles: CheckBox
    private lateinit var processButton: TextView
    private lateinit var progress: ProgressBar

    private val bg = Color.rgb(12, 15, 23)
    private val panel = Color.rgb(23, 28, 40)
    private val accent = Color.rgb(125, 92, 255)
    private val muted = Color.rgb(155, 164, 183)
    private val white = Color.rgb(245, 247, 255)

    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        selectedVideo = uri
        if (uri != null) {
            startActivity(android.content.Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_VIDEO_URI, uri.toString()))
        } else {
            status.text = "Файл не выбран"
        }
    }

    private val fontPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val ext = contentResolver.getType(uri)?.let {
                    if (it.contains("opentype")) ".otf" else ".ttf"
                } ?: ".ttf"
                val target = File(cacheDir, "clipforge-font-${System.currentTimeMillis()}$ext")
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Не удалось открыть шрифт" }.use { source ->
                        target.outputStream().use { output -> source.copyTo(output) }
                    }
                }
                Typeface.createFromFile(target)
                customFontPath = target.absolutePath
                subtitleStyle = subtitleStyle.copy(fontPath = target.absolutePath)
                Toast.makeText(this, "Свой шрифт добавлен", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "Не удалось загрузить шрифт: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0
        setContentView(buildScreen())
        pendingCutPoints = intent.getLongArrayExtra(EditorActivity.EXTRA_CUT_POINTS)
        intent.getStringExtra(EditorActivity.EXTRA_VIDEO_URI)?.let { incoming ->
            selectedVideo = Uri.parse(incoming)
            status.text = "Видео выбрано — настрой нарезку и субтитры"
            status.setTextColor(Color.rgb(125, 220, 170))
        }
    }

    private fun buildScreen(): View {
        val scroll = ScrollView(this).apply { setBackgroundColor(bg); isFillViewport = true }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(28))
        }
        scroll.addView(root)
        root.addView(TextView(this).apply {
            text = "CLIPFORGE  /  AI"; textSize = 12f; letterSpacing = 0.16f
            setTextColor(Color.rgb(164, 145, 255))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "Твой контент.\nТвоя нарезка."; textSize = 31f; setTextColor(white)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(7))
        })
        root.addView(label("Офлайн-нарезка и настраиваемые субтитры."))

        val videoCard = card().apply { setPadding(dp(18), dp(18), dp(18), dp(18)) }
        videoCard.addView(TextView(this).apply {
            text = "＋   Выбрать исходное видео"; textSize = 17f; setTextColor(white)
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(14)); setOnClickListener { picker.launch("video/*") }
        })
        status = label("MP4, MOV и другие поддерживаемые форматы").apply { textSize = 13f }
        videoCard.addView(status)
        videoCard.setOnClickListener { picker.launch("video/*") }
        root.addView(videoCard, marginTop(24))

        root.addView(sectionTitle("НАРЕЗКА"), marginTop(24))
        val settings = card().apply { setPadding(dp(18), dp(16), dp(18), dp(16)) }
        settings.addView(label("Способ разделения").apply { setTextColor(white); textSize = 15f })
        splitMode = Spinner(this).apply {
            adapter = spinnerAdapter(listOf("По длительности фрагмента", "На точное количество частей"))
        }
        settings.addView(splitMode, marginTop(6))
        settings.addView(label("Значение (секунды или количество частей)").apply {
            setTextColor(white); textSize = 14f
        }, marginTop(14))
        duration = EditText(this).apply {
            setText("60"); hint = "Например, 45 или 8"; inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true); textSize = 17f; setTextColor(white); setHintTextColor(muted)
            background = rounded(Color.rgb(34, 40, 55), 12)
            setPadding(dp(14), dp(11), dp(14), dp(11))
        }
        settings.addView(duration, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        settings.addView(label("Язык распознавания").apply { setTextColor(white); textSize = 15f }, marginTop(18))
        language = Spinner(this).apply {
            adapter = spinnerAdapter(listOf("Русский", "English", "Українська"))
        }
        settings.addView(language, marginTop(6))
        subtitles = CheckBox(this).apply {
            text = "Автоматические субтитры"; textSize = 15f; setTextColor(white)
            isChecked = true
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        settings.addView(subtitles, marginTop(12))
        root.addView(settings, marginTop(10))

        root.addView(sectionTitle("РЕДАКТОР СУБТИТРОВ"), marginTop(24))
        val subtitleCard = card().apply { setPadding(dp(18), dp(16), dp(18), dp(16)) }
        subtitleCard.addView(label("Настрой внешний вид до экспорта: шаблоны, шрифт, размер, цвет, обводка и положение.").apply {
            setTextColor(white); textSize = 14f
        })
        subtitleCard.addView(actionButton("Настроить субтитры  →") { showSubtitleStyleEditor() }, marginTop(14))
        subtitleCard.addView(label("Можно загрузить собственный TTF/OTF. Текст реплик откроется на редактирование после распознавания.").apply {
            textSize = 12f; setPadding(0, dp(10), 0, 0)
        })
        root.addView(subtitleCard, marginTop(10))

        root.addView(sectionTitle("ЭКСПОРТ"), marginTop(24))
        val format = card().apply { setPadding(dp(18), dp(16), dp(18), dp(16)) }
        format.addView(label("9:16  ·  MP4 (H.264 + AAC)").apply { setTextColor(white); textSize = 15f })
        format.addView(label("Готовые файлы: Movies/ClipForge").apply { textSize = 13f; setPadding(0, dp(7), 0, 0) })
        root.addView(format, marginTop(10))

        processButton = actionButton("  Нарезать видео  →  ") { startProcessing() }
        root.addView(processButton, marginTop(24))
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        root.addView(progress, marginTop(14))
        root.addView(label("CLIPFORGE AI  •  ЛОКАЛЬНАЯ ОБРАБОТКА").apply {
            textSize = 10f; gravity = Gravity.CENTER; letterSpacing = 0.12f
            setPadding(0, dp(25), 0, 0)
        })
        return scroll
    }

    private fun showSubtitleStyleEditor() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        fun heading(s: String) = TextView(this).apply {
            text = s; setTextColor(white); textSize = 13f
        }
        val templates = listOf("Классика", "Жирный", "Минимализм", "Кино", "Неон")
        val template = Spinner(this).apply { adapter = spinnerAdapter(templates) }
        content.addView(heading("Шаблон"))
        content.addView(template)
        val fonts = listOf("Sans", "Sans Condensed", "Serif", "Monospace", "Мой шрифт")
        val font = Spinner(this).apply { adapter = spinnerAdapter(fonts) }
        content.addView(heading("Шрифт"), marginTop(12))
        content.addView(font)
        val colors = listOf("Белый", "Жёлтый", "Голубой", "Зелёный", "Розовый")
        val colorValues = listOf(Color.WHITE, Color.YELLOW, Color.CYAN, Color.GREEN, Color.MAGENTA)
        val color = Spinner(this).apply { adapter = spinnerAdapter(colors) }
        content.addView(heading("Цвет текста"), marginTop(12))
        content.addView(color)
        content.addView(heading("Размер текста"), marginTop(12))
        val size = SeekBar(this).apply { max = 30; progress = ((subtitleStyle.textSize - 0.03f) * 1000).toInt().coerceIn(0, 30) }
        content.addView(size)
        content.addView(heading("Положение по вертикали"), marginTop(12))
        val position = SeekBar(this).apply { max = 70; progress = ((subtitleStyle.verticalPosition - 0.12f) * 100).toInt().coerceIn(0, 70) }
        content.addView(position)
        val background = CheckBox(this).apply { text = "Тёмная подложка"; setTextColor(white); isChecked = subtitleStyle.backgroundEnabled }
        val stroke = CheckBox(this).apply { text = "Обводка текста"; setTextColor(white); isChecked = subtitleStyle.strokeEnabled }
        content.addView(background, marginTop(8))
        content.addView(stroke)

        template.setSelection(templates.indexOfFirst { it == "Классика" }.coerceAtLeast(0))
        AlertDialog.Builder(this).setTitle("Стиль субтитров")
            .setView(content)
            .setNeutralButton("Загрузить свой шрифт") { _, _ -> fontPicker.launch(arrayOf("font/ttf", "font/otf", "application/octet-stream")) }
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Применить") { _, _ ->
                val base = SubtitleStyle.template(templates[template.selectedItemPosition])
                val fontName = when (font.selectedItemPosition) {
                    1 -> "sans-serif-condensed"; 2 -> "serif"; 3 -> "monospace"; else -> "sans-serif"
                }
                subtitleStyle = base.copy(
                    fontName = fontName,
                    fontPath = if (font.selectedItemPosition == 4) customFontPath else null,
                    textSize = 0.03f + size.progress / 1000f,
                    verticalPosition = 0.12f + position.progress / 100f,
                    textColor = colorValues[color.selectedItemPosition],
                    backgroundEnabled = background.isChecked,
                    strokeEnabled = stroke.isChecked
                )
                Toast.makeText(this, "Стиль субтитров применён", Toast.LENGTH_SHORT).show()
            }.show()
    }

    private suspend fun editSubtitleText(json: String): String =
        suspendCancellableCoroutine { continuation ->
            val array = runCatching { JSONArray(json) }.getOrElse {
                continuation.resume(json); return@suspendCancellableCoroutine
            }
            val scroll = ScrollView(this)
            val list = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(8), dp(18), dp(8))
            }
            val fields = mutableListOf<EditText>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                list.addView(TextView(this).apply {
                    text = "${i + 1}.  ${formatTime(item.optDouble("start"))}"
                    setTextColor(Color.rgb(164, 145, 255)); textSize = 12f
                    setPadding(0, dp(10), 0, dp(4))
                })
                val edit = EditText(this).apply {
                    setText(item.optString("text")); setTextColor(white); setHintTextColor(muted)
                    textSize = 14f; minLines = 1; maxLines = 3
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                    background = rounded(Color.rgb(34, 40, 55), 10)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                }
                fields.add(edit); list.addView(edit)
            }
            scroll.addView(list)
            val dialog = AlertDialog.Builder(this).setTitle("Проверь и исправь реплики")
                .setMessage("Изменения попадут в видео и SRT. Время каждой реплики сохранится.")
                .setView(scroll)
                .setNegativeButton("Оставить как есть") { _, _ -> if (continuation.isActive) continuation.resume(json) }
                .setPositiveButton("Сохранить текст") { _, _ ->
                    var fieldIndex = 0
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        if (fieldIndex < fields.size) item.put("text", fields[fieldIndex++].text.toString().trim())
                    }
                    if (continuation.isActive) continuation.resume(array.toString())
                }.create()
            dialog.setOnCancelListener { if (continuation.isActive) continuation.resume(json) }
            continuation.invokeOnCancellation { dialog.dismiss() }
            dialog.show()
        }

    private fun formatTime(seconds: Double): String {
        val total = seconds.toInt().coerceAtLeast(0)
        return "%02d:%02d".format(total / 60, total % 60)
    }

    private fun startProcessing() {
        val uri = selectedVideo ?: run { status.text = "Сначала выбери видео"; return }
        val value = duration.text.toString().toIntOrNull()
        val byCount = splitMode.selectedItemPosition == 1
        if (value == null || value !in (1..(if (byCount) 500 else 3600))) {
            status.text = if (byCount) "Количество частей: от 1 до 500" else "Длительность: от 1 до 3600 секунд"
            return
        }
        val code = listOf("ru", "en", "uk")[language.selectedItemPosition]
        val makeSubtitles = subtitles.isChecked
        val style = subtitleStyle
        val partsCount = if (byCount) value else null
        val seconds = if (byCount) 60 else value
        processButton.isEnabled = false; processButton.alpha = 0.55f
        progress.visibility = View.VISIBLE; progress.isIndeterminate = true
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
                    if (makeSubtitles) transcript = withContext(Dispatchers.Main) { editSubtitleText(transcript) }

                    val retriever = MediaMetadataRetriever()
                    val durationMs = try {
                        retriever.setDataSource(this@MainActivity, uri)
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                            ?: error("Не удалось определить длительность")
                    } finally { retriever.release() }
                    val actualSegmentMs = if (partsCount != null) (durationMs + partsCount - 1) / partsCount else seconds * 1000L

                    val splitter = VideoSplitter(this@MainActivity)
                    val cuts = pendingCutPoints?.toList()?.filter { it > 0 && it < durationMs }?.distinct()?.sorted()?.takeIf { it.isNotEmpty() }
                    val videos = if (cuts != null) {
                        splitter.splitAtPoints(
                            uri, cuts, if (makeSubtitles) transcript else null, style
                        ) { current, total ->
                            runOnUiThread {
                                progress.isIndeterminate = false
                                progress.progress = current * 100 / total
                                status.text = "Создание фрагментов: $current / $total"
                            }
                        }
                    } else {
                        splitter.split(
                            uri, seconds, if (makeSubtitles) transcript else null, style, partsCount
                        ) { current, total ->
                            runOnUiThread {
                                progress.isIndeterminate = false
                                progress.progress = current * 100 / total
                                status.text = "Создание фрагментов: $current / $total"
                            }
                        }
                    }
                    val srt = if (makeSubtitles && cuts != null) {
                        val bounds = (listOf(0L) + cuts + listOf(durationMs)).distinct().sorted()
                        SubtitleWriter().writeForRanges(transcript, videos, bounds.zipWithNext())
                    } else if (makeSubtitles) {
                        SubtitleWriter().writeForSegments(
                            transcript, videos, seconds, actualSegmentMs,
                            if (partsCount != null) durationMs else null, partsCount
                        )
                    } else emptyList()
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
                processButton.isEnabled = true; processButton.alpha = 1f
                progress.visibility = View.GONE
            }
        }
    }

    private fun spinnerAdapter(items: List<String>) = ArrayAdapter(
        this, android.R.layout.simple_spinner_dropdown_item, items
    )

    private fun actionButton(text: String, action: () -> Unit) = TextView(this).apply {
        this.text = text; gravity = Gravity.CENTER; textSize = 16f
        typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        background = rounded(accent, 14); setPadding(dp(14), dp(15), dp(14), dp(15))
        setOnClickListener { action() }
    }
    private fun label(value: String) = TextView(this).apply { text = value; textSize = 14f; setTextColor(muted) }
    private fun sectionTitle(value: String) = TextView(this).apply {
        text = value; textSize = 11f; letterSpacing = 0.13f
        setTextColor(Color.rgb(164, 145, 255)); typeface = Typeface.DEFAULT_BOLD
    }
    private fun card() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(panel, 18) }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun marginTop(value: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(value) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
