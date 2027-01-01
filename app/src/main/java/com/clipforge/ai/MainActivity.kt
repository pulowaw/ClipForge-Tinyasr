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
import dev.ffmpegkit_maintained.ytdlp.YtDlp
import dev.ffmpegkit_maintained.ytdlp.YtDlpRequest
import dev.ffmpegkit_maintained.ytdlp.DownloadProgressCallback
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
    private val accent = Color.rgb(184, 255, 46)
    private val muted = Color.rgb(155, 164, 183)
    private val white = Color.rgb(245, 247, 255)

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedVideo = uri
            // Keep access to the selected document after this picker activity returns,
            // and explicitly grant the editor access to the same content URI.
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val editorIntent = android.content.Intent(this, EditorActivity::class.java).apply {
                putExtra(EditorActivity.EXTRA_VIDEO_URI, uri.toString())
                data = uri
                clipData = android.content.ClipData.newRawUri("ClipForge video", uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(editorIntent)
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
        installCrashLogger()
        pendingCutPoints = intent.getLongArrayExtra(EditorActivity.EXTRA_CUT_POINTS)
        intent.getStringExtra(EditorActivity.EXTRA_VIDEO_URI)?.let { incoming ->
            selectedVideo = Uri.parse(incoming)
            status.text = "Видео выбрано — настрой нарезку и субтитры"
            status.setTextColor(Color.rgb(184, 255, 46))
        }
    }


    /**
     * Captures fatal crashes from any activity/thread so the next app launch can
     * show the actual stack trace instead of guessing why the editor disappeared.
     */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val writer = java.io.StringWriter()
                error.printStackTrace(java.io.PrintWriter(writer))
                File(filesDir, "clipforge-crash.txt").writeText(
                    "Thread: ${thread.name}\n" +
                    "Time: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())}\n\n" +
                    writer.toString()
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun showPreviousCrashIfAny() {
        val crashFile = File(filesDir, "clipforge-crash.txt")
        if (!crashFile.exists()) return
        val log = runCatching { crashFile.readText() }.getOrNull() ?: return
        val body = ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply {
                text = log
                textSize = 11f
                setTextIsSelectable(true)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            })
        }
        darkDialog()
            .setTitle("Предыдущее падение ClipForge")
            .setMessage("Нашёл запись аварии. Нажми «Поделиться логом» и отправь полученный текст сюда. Это покажет точную причину вылета.")
            .setView(body)
            .setPositiveButton("Поделиться логом") { _, _ ->
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_SUBJECT, "ClipForge crash log")
                    putExtra(android.content.Intent.EXTRA_TEXT, log)
                }
                startActivity(android.content.Intent.createChooser(send, "Отправить лог"))
            }
            .setNeutralButton("Скопировать") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("ClipForge crash log", log))
                Toast.makeText(this, "Лог скопирован", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun buildScreen(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(28), dp(24), dp(28))
            setBackgroundColor(bg)
        }
        root.addView(TextView(this).apply {
            text = "CLIPFORGE"
            textSize = 13f
            letterSpacing = 0.22f
            setTextColor(Color.rgb(184, 255, 46))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "Твоя монтажная"
            textSize = 30f
            setTextColor(white)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(8))
        })
        root.addView(TextView(this).apply {
            text = "Выбери видео или фото — все инструменты, субтитры и нарезка находятся внутри редактора."
            textSize = 14f
            setTextColor(muted)
            gravity = Gravity.CENTER
        })
        val choose = actionButton("＋  Выбрать видео") { picker.launch(arrayOf("video/*")) }
        root.addView(choose, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(28) })
        val download = actionButton("↧  Загрузить по ссылке") { openLinkDownloadDialog() }
        root.addView(download, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(12) })
        status = label("ClipForge AI • офлайн-редактор").apply {
            gravity = Gravity.CENTER
            textSize = 12f
            setPadding(0, dp(22), 0, 0)
        }
        root.addView(status)
        showPreviousCrashIfAny()
        return root
    }

    private fun openLinkDownloadDialog() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        val link = EditText(this).apply {
            hint = "Ссылка YouTube / Rutube / VK Видео"
            setTextColor(white); setHintTextColor(muted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val languageChoice = Spinner(this).apply {
            adapter = spinnerAdapter(listOf("Автоматически", "Русская аудиодорожка", "Английская аудиодорожка"))
        }
        content.addView(label("Ссылка на видео"))
        content.addView(link)
        content.addView(label("Предпочитаемая аудиодорожка"), marginTop(12))
        content.addView(languageChoice)
        darkDialog().setTitle("Загрузка видео").setView(content)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Продолжить") { _, _ ->
                val url = link.text.toString().trim()
                if (!url.startsWith("https://") && !url.startsWith("http://")) {
                    Toast.makeText(this, "Вставь корректную ссылку", Toast.LENGTH_SHORT).show()
                } else startLinkDownload(url, languageChoice.selectedItemPosition)
            }.show()
    }

    private fun startLinkDownload(url: String, languageIndex: Int) {
        val outputDir = File(getExternalFilesDir("Movies") ?: filesDir, "ClipForgeDownloads")
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            Toast.makeText(this, "Не удалось создать папку загрузок", Toast.LENGTH_LONG).show()
            return
        }
        val outputPrefix = "clipforge_${System.currentTimeMillis()}"
        val output = File(outputDir, "$outputPrefix.%(ext)s").absolutePath
        val format = when (languageIndex) {
            1 -> "bv*+ba[language=ru]/b"
            2 -> "bv*+ba[language=en]/bv*+ba/b"
            else -> "bv*+ba/b"
        }
        val request = YtDlpRequest(url)
            .setOutputTemplate(output)
            .addOption("-f", format)
            .addOption("--merge-output-format", "mp4")
            .addOption("--no-playlist")
        val bar = ProgressBar(this).apply { isIndeterminate = true }
        val message = TextView(this).apply {
            text = "Подготовка загрузчика…"
            setTextColor(white); setPadding(0, dp(8), 0, dp(8))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(message); addView(bar)
        }
        val dialog = darkDialog().setTitle("Загрузка").setView(panel)
            .setNegativeButton("Скрыть", null).create()
        dialog.show()
        lifecycleScope.launch {
            try {
                val response = withContext(Dispatchers.IO) {
                    YtDlp.init(this@MainActivity)
                    val callback = object : DownloadProgressCallback {
                        override fun onProgressUpdate(progress: Float, etaInSeconds: Long, line: String) {
                            runOnUiThread {
                                bar.isIndeterminate = false
                                bar.progress = progress.toInt().coerceIn(0, 100)
                                message.text = "Загрузка: ${progress.toInt()}% • осталось ~${etaInSeconds}с"
                            }
                        }
                    }
                    val merged = YtDlp.executeAsync(request, callback).get()
                    if (merged.isSuccess) {
                        merged
                    } else {
                        // This Android package bundles yt-dlp but may not expose an
                        // ffmpeg executable. Retry with a single muxed format, which
                        // does not require post-download merging.
                        outputDir.listFiles()
                            ?.filter { it.name.startsWith(outputPrefix) }
                            ?.forEach { it.delete() }
                        runOnUiThread {
                            message.text = "Повторная попытка без объединения потоков…"
                            bar.isIndeterminate = true
                        }
                        val fallback = YtDlpRequest(url)
                            .setOutputTemplate(output)
                            .addOption("-f", "b[ext=mp4]/b")
                            .addOption("--no-playlist")
                        YtDlp.executeAsync(fallback, callback).get()
                    }
                }
                check(response.isSuccess) {
                    "Не удалось скачать даже единый поток (код ${response.exitCode}). Возможно, сайт блокирует запрос или для ролика нет совместимого формата."
                }
                val downloaded = outputDir.listFiles()
                    ?.filter { it.isFile && it.name.startsWith("clipforge_") && it.length() > 0L }
                    ?.maxByOrNull { it.lastModified() }
                    ?: error("Файл загрузки не найден")
                dialog.dismiss()
                val editor = android.content.Intent(this@MainActivity, EditorActivity::class.java).apply {
                    putExtra(EditorActivity.EXTRA_VIDEO_URI, Uri.fromFile(downloaded).toString())
                }
                startActivity(editor)
            } catch (e: Exception) {
                dialog.dismiss()
                val reason = e.cause?.message ?: e.message ?: "Неизвестная ошибка"
                Toast.makeText(this@MainActivity, "Не удалось загрузить: $reason", Toast.LENGTH_LONG).show()
            }
        }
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
        darkDialog().setTitle("Стиль субтитров")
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
                    setTextColor(Color.rgb(184, 255, 46)); textSize = 12f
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
            val dialog = darkDialog().setTitle("Проверь и исправь реплики")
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

    private fun darkDialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun spinnerAdapter(items: List<String>) = object : ArrayAdapter<String>(
        this, android.R.layout.simple_spinner_item, items
    ) {
        override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
            return (super.getView(position, convertView, parent) as TextView).apply {
                setTextColor(white)
                textSize = 14f
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = rounded(Color.rgb(34, 40, 55), 10)
            }
        }
        override fun getDropDownView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
            return TextView(this@MainActivity).apply {
                text = getItem(position)
                setTextColor(white)
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(13), dp(16), dp(13))
                setBackgroundColor(if (position % 2 == 0) panel else Color.rgb(29, 35, 48))
            }
        }
    }.also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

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
