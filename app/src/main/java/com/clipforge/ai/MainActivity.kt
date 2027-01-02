package com.clipforge.ai

import android.Manifest
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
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
import dev.ffmpegkit_maintained.ytdlp.LogCallback
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.chaquo.python.Python
import org.json.JSONArray
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class MainActivity : ComponentActivity() {
    private var selectedVideo: Uri? = null
    private var pendingCutPoints: LongArray? = null
    private var subtitleStyle = SubtitleStyle()
    private var customFontPath: String? = null
    private var cookiesFile: File? = null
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

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(this, "Уведомления отключены — прогресс будет виден только в приложении", Toast.LENGTH_LONG).show()
    }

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

    private val cookiesPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val target = File(filesDir, "yt-dlp-cookies.txt")
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Не удалось открыть файл cookies" }.use { source ->
                        target.outputStream().use { output -> source.copyTo(output) }
                    }
                }
                val header = target.bufferedReader().use { it.readLine().orEmpty() }
                require(header.contains("Netscape", ignoreCase = true) || header.startsWith("#"))
                cookiesFile = target
                Toast.makeText(this, "Cookies импортированы", Toast.LENGTH_SHORT).show()
            }.onFailure {
                cookiesFile = null
                Toast.makeText(this, "Не удалось импортировать cookies.txt: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.decorView.systemUiVisibility = 0
        setContentView(buildScreen())
        createDownloadNotificationChannel()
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
        content.addView(label("Ссылка на видео"))
        content.addView(link)
        content.addView(label("Загрузка одним готовым потоком — без FFmpeg и объединения дорожек."), marginTop(10))
        val cookieButton = actionButton(
            if (cookiesFile?.exists() == true) "✓ Cookies импортированы" else "Импортировать cookies.txt (необязательно)"
        ) { cookiesPicker.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) }
        content.addView(cookieButton, marginTop(12))
        content.addView(label("Cookies могут помочь сайтам, которые блокируют обычный загрузчик. Файл остаётся только на устройстве."), marginTop(6))
        darkDialog().setTitle("Загрузка видео").setView(content)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Продолжить") { _, _ ->
                val url = link.text.toString().trim()
                if (!url.startsWith("https://") && !url.startsWith("http://")) {
                    Toast.makeText(this, "Вставь корректную ссылку", Toast.LENGTH_SHORT).show()
                } else if (isYouTubeUrl(url)) {
                    loadYoutubeFormatsAndChoose(url)
                } else startLinkDownload(url, 0)
            }.show()
    }

    // Happ exposes its local SOCKS5 inbound on 127.0.0.1:10808.
    // Detect it at runtime: use Happ when active, otherwise keep yt-dlp direct.
    private fun isHappSocksAvailable(): Boolean = runCatching {
        Socket().use { socket -> socket.connect(InetSocketAddress("127.0.0.1", 10808), 250) }
        true
    }.getOrDefault(false)

    private fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
        return host == "youtu.be" || host == "youtube.com" ||
            host.endsWith(".youtube.com") || host == "youtube-nocookie.com" ||
            host.endsWith(".youtube-nocookie.com")
    }

    private data class YoutubeFormat(
        val id: String,
        val height: Int,
        val width: Int,
        val ext: String,
        val fps: Double,
        val bitrate: Double,
        val sizeBytes: Long,
        val sizeEstimated: Boolean,
        val hasAudio: Boolean,
        val audioFormatId: String
    )

    private data class YoutubeAudio(
        val id: String,
        val language: String,
        val note: String,
        val ext: String,
        val bitrate: Double,
        val sizeBytes: Long,
        val sizeEstimated: Boolean
    )

    private fun loadYoutubeFormatsAndChoose(url: String) {
        val loading = ProgressBar(this).apply { isIndeterminate = true }
        val message = label("Получаю список качеств, доступных именно для этого видео…")
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            addView(message)
            addView(loading)
        }
        val dialog = darkDialog().setTitle("Проверка качества").setView(content)
            .setNegativeButton("Отмена", null).create()
        dialog.show()
        lifecycleScope.launch {
            try {
                val formats = withContext(Dispatchers.IO) {
                    YtDlp.init(this@MainActivity)
                    installYoutubeClientFallback()
                    val runtime = installYoutubeJsRuntime()
                    val flags = arrayOf(
                        "--no-js-runtimes", "--js-runtimes", "quickjs:${runtime.absolutePath}",
                        "--remote-components", "ejs:github",
                        "--force-ipv4", "--socket-timeout", "30",
                        "--retries", "5", "--extractor-retries", "5",
                        "--fragment-retries", "5", "--verbose"
                    ) + if (isHappSocksAvailable()) arrayOf("--proxy", "socks5://127.0.0.1:10808") else emptyArray()
                    val runner = Python.getInstance().getModule("ytdlp_runner")
                    val raw = runner.callAttr("get_formats", url, flags).toString()
                    val json = JSONArray(raw)
                    val found = mutableListOf<YoutubeFormat>()
                    for (i in 0 until json.length()) {
                        val item = json.getJSONObject(i)
                        found += YoutubeFormat(
                            id = item.optString("format_id"),
                            height = item.optInt("height", 0),
                            width = item.optInt("width", 0),
                            ext = item.optString("ext", "video"),
                            fps = item.optDouble("fps", 0.0),
                            bitrate = item.optDouble("tbr", 0.0),
                            sizeBytes = item.optLong("estimated_size_bytes", item.optLong("filesize", item.optLong("filesize_approx", 0L))),
                            sizeEstimated = item.optBoolean("size_estimated", false),
                            hasAudio = item.optBoolean("has_audio", false),
                            audioFormatId = item.optString("audio_format_id", "")
                        )
                    }
                    val audioJson = JSONArray(runner.callAttr("get_audio_formats", url, flags).toString())
                    val audioFound = mutableListOf<YoutubeAudio>()
                    for (i in 0 until audioJson.length()) {
                        val item = audioJson.getJSONObject(i)
                        audioFound += YoutubeAudio(
                            id = item.optString("format_id"),
                            language = item.optString("language", "und"),
                            note = item.optString("note", ""),
                            ext = item.optString("ext", "audio"),
                            bitrate = item.optDouble("abr", item.optDouble("tbr", 0.0)),
                            sizeBytes = item.optLong("estimated_size_bytes", item.optLong("filesize", item.optLong("filesize_approx", 0L))),
                            sizeEstimated = item.optBoolean("size_estimated", false)
                        )
                    }
                    val videos = found.filter { it.id.isNotBlank() && it.height > 0 }
                        .groupBy { "${it.height}:${it.fps.toInt()}" }
                        .values.map { group -> group.maxBy { it.bitrate } }
                        .sortedWith(compareByDescending<YoutubeFormat> { it.height }.thenByDescending { it.fps })
                    Pair(videos, audioFound.filter { it.id.isNotBlank() }.distinctBy { it.id })
                }
                dialog.dismiss()
                val videoFormats = formats.first
                val audioFormats = formats.second
                if (videoFormats.isEmpty() || audioFormats.isEmpty()) {
                    darkDialog().setTitle("Нет доступных потоков")
                        .setMessage("yt-dlp не получил доступных видеопотоков для этого ролика. Попробуй другую ссылку или импортируй cookies.")
                        .setPositiveButton("Понятно", null).show()
                    return@launch
                }
                val options = mutableListOf("Лучшее доступное качество (автоматически)")
                options += videoFormats.map { format ->
                    val resolution = if (format.width > 0) "${format.width}×${format.height}" else "${format.height}p"
                    val fps = if (format.fps > 0) " • ${format.fps.toInt()} FPS" else ""
                    val size = if (format.sizeBytes > 0L) {
                        val mb = format.sizeBytes / 1024.0 / 1024.0
                        val marker = if (format.sizeEstimated) "≈" else ""
                        " • $marker${String.format(java.util.Locale.US, "%.0f", mb)} МБ"
                    } else " • размер неизвестен"
                    val audio = if (format.hasAudio) " • со звуком" else " • звук отдельно"
                    "${resolution} • ${format.ext.uppercase()}$fps$size$audio"
                }
                val selector = RadioGroup(this@MainActivity).apply {
                    orientation = RadioGroup.VERTICAL
                    setPadding(dp(16), dp(8), dp(16), dp(8))
                }
                options.forEachIndexed { index, title ->
                    selector.addView(RadioButton(this@MainActivity).apply {
                        id = View.generateViewId()
                        text = title
                        textSize = 14f
                        setTextColor(white)
                        setPadding(dp(8), dp(10), dp(8), dp(10))
                        if (index == 0) isChecked = true
                    })
                }
                val qualityScroll = ScrollView(this@MainActivity).apply { addView(selector); isFillViewport = true }
                darkDialog().setTitle("Качество видео")
                    .setMessage("Выбери разрешение. Размер может быть приблизительным.")
                    .setView(qualityScroll)
                    .setPositiveButton("Выбрать аудиодорожку") { _, _ ->
                        val checked = selector.findViewById<RadioButton>(selector.checkedRadioButtonId)
                        val chosen = if (checked == null) 0 else selector.indexOfChild(checked)
                        showYoutubeAudioPicker(url, if (chosen <= 0) videoFormats.first() else videoFormats[chosen - 1], audioFormats)
                    }
                    .setNegativeButton("Отмена", null).show()
            } catch (e: Exception) {
                dialog.dismiss()
                cancelDownloadNotification("Ошибка загрузки")
                val reason = generateSequence<Throwable>(e) { it.cause }.take(5)
                    .joinToString("\n") { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
                showDownloadError("Не удалось получить список качеств.\n\n$reason")
            }
        }
    }

    private fun showYoutubeAudioPicker(url: String, format: YoutubeFormat, audioFormats: List<YoutubeAudio>) {
        fun languageName(code: String): String = when (code.lowercase().substringBefore("-")) {
            "ru" -> "Русский"; "en" -> "Английский"; "es" -> "Испанский"; "pt" -> "Португальский"
            "de" -> "Немецкий"; "fr" -> "Французский"; "it" -> "Итальянский"; "ja" -> "Японский"
            "ko" -> "Корейский"; "zh" -> "Китайский"; "uk" -> "Украинский"; "hi" -> "Хинди"
            "ar" -> "Арабский"; "tr" -> "Турецкий"; "pl" -> "Польский"; "und", "" -> "Язык не указан"
            else -> code
        }
        val ordered = audioFormats.sortedWith(
            compareByDescending<YoutubeAudio> { it.language.equals("ru", true) }
                .thenByDescending { it.bitrate }
        )
        if (ordered.isEmpty()) {
            darkDialog().setTitle("Нет аудиодорожек")
                .setMessage("Для этого видео yt-dlp не нашёл отдельных аудиопотоков.")
                .setPositiveButton("Понятно", null).show()
            return
        }

        var selectedIndex = -1
        val rows = mutableListOf<TextView>()
        val applyButtons = mutableListOf<TextView>()
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        fun rowBackground(selected: Boolean) = GradientDrawable().apply {
            setColor(if (selected) Color.rgb(45, 64, 39) else Color.rgb(27, 34, 47))
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), if (selected) accent else Color.rgb(58, 68, 84))
        }
        fun refreshSelection() {
            rows.forEachIndexed { index, row ->
                val selected = index == selectedIndex
                row.background = rowBackground(selected)
                row.setTextColor(if (selected) accent else white)
                applyButtons[index].text = if (selected) "✓ Выбрано" else "Применить"
                applyButtons[index].setTextColor(if (selected) accent else white)
            }
        }
        ordered.forEachIndexed { index, audio ->
            val mb = if (audio.sizeBytes > 0) " • ${if (audio.sizeEstimated) "≈" else ""}${String.format(java.util.Locale.US, "%.0f", audio.sizeBytes / 1024.0 / 1024.0)} МБ" else ""
            val rate = if (audio.bitrate > 0) " • ${audio.bitrate.toInt()} кбит/с" else ""
            val note = audio.note.takeIf { it.isNotBlank() && !it.equals(audio.language, true) }?.let { " • $it" } ?: ""
            val title = "${languageName(audio.language)}$note\n${audio.ext.uppercase()}$rate$mb"
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(8), dp(8))
                background = rowBackground(false)
            }
            val info = TextView(this).apply {
                text = title
                textSize = 13f
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(white)
                setPadding(dp(4), dp(8), dp(8), dp(8))
            }
            val apply = actionButton("Применить") {
                selectedIndex = index
                refreshSelection()
            }.apply {
                textSize = 12f
                minHeight = dp(42)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            rows.add(row)
            applyButtons.add(apply)
            row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(apply, LinearLayout.LayoutParams(-2, -2))
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(8)
            })
        }
        val scroll = ScrollView(this).apply {
            addView(list)
            isFillViewport = true
        }
        darkDialog().setTitle("Выбор аудиодорожки")
            .setMessage("Справа нажми «Применить» напротив нужного языка.")
            .setView(scroll)
            .setPositiveButton("Скачать видео") { _, _ ->
                if (selectedIndex >= 0) {
                    startYoutubeQualityDownload(url, format, ordered[selectedIndex])
                } else {
                    Toast.makeText(this, "Сначала нажми «Применить» у нужной аудиодорожки", Toast.LENGTH_LONG).show()
                    showYoutubeAudioPicker(url, format, audioFormats)
                }
            }
            .setNegativeButton("Отмена", null).show()
    }

    private fun startYoutubeQualityDownload(url: String, format: YoutubeFormat, audio: YoutubeAudio) {
        val outputDir = File(getExternalFilesDir("Movies") ?: filesDir, "ClipForgeDownloads")
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            Toast.makeText(this, "Не удалось создать папку загрузок", Toast.LENGTH_LONG).show()
            return
        }
        val prefix = "clipforge_${System.currentTimeMillis()}"
        val videoTemplate = File(outputDir, "$prefix.video.%(ext)s").absolutePath
        val audioTemplate = File(outputDir, "$prefix.audio.%(ext)s").absolutePath
        val finalFile = File(outputDir, "$prefix.mp4")
        val bar = ProgressBar(this).apply { isIndeterminate = true }
        val message = label("Подготовка загрузки…")
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
            addView(message); addView(bar)
        }
        val dialog = darkDialog().setTitle("Загрузка видео").setView(panel).create()
        dialog.setCancelable(false)
        dialog.show()
        ensureNotificationPermission()
        updateDownloadNotification(0, "Подготовка видео и звука…", true)
        lifecycleScope.launch {
            try {
                val downloaded = withContext(Dispatchers.IO) {
                    YtDlp.init(this@MainActivity)
                    installYoutubeClientFallback()
                    val runtime = installYoutubeJsRuntime()
                    fun downloadFormat(formatId: String, template: String) {
                        val request = YtDlpRequest(url).setOutputTemplate(template)
                            .addOption("-f", formatId)
                            .addOption("--no-playlist")
                            .addOption("--no-part")
                            .addOption("--force-ipv4")

                            .addOption("--socket-timeout", "30")
                            .addOption("--retries", "5")
                            .addOption("--extractor-retries", "5")
                            .addOption("--fragment-retries", "5")
                            .addOption("--no-js-runtimes")
                            .addOption("--js-runtimes", "quickjs:${runtime.absolutePath}")
                            .addOption("--remote-components", "ejs:github")
                        if (isHappSocksAvailable()) request.addOption("--proxy", "socks5://127.0.0.1:10808")
                        cookiesFile?.takeIf { it.isFile && it.length() > 0L }?.let {
                            request.addOption("--cookies", it.absolutePath)
                        }
                        val log = object : LogCallback {
                            override fun onLog(level: String, message: String) {}
                        }
                        val progressCallback = object : DownloadProgressCallback {
                            override fun onProgressUpdate(progress: Float, etaInSeconds: Long, line: String) {
                                runOnUiThread {
                                    bar.isIndeterminate = false
                                    bar.progress = progress.toInt().coerceIn(0, 100)
                                    message.text = "Загрузка потока: ${progress.toInt()}%"
                                updateDownloadNotification(progress.toInt(), "Загружаю видеопоток", true)
                                }
                            }
                        }
                        val response = YtDlp.executeDebug(request, log, progressCallback).get()
                        check(response.isSuccess) { "Не удалось скачать поток $formatId (код ${response.exitCode})" }
                    }
                    downloadFormat(format.id, videoTemplate)
                    runOnUiThread {
                        message.text = "Видео загружено. Скачиваю звук…"
                        updateDownloadNotification(0, "Скачиваю звуковую дорожку", true)
                    }
                    downloadFormat(audio.id, audioTemplate)
                    val video = outputDir.listFiles()?.firstOrNull {
                        it.name.startsWith("$prefix.video.") && it.length() > 0L
                    } ?: error("Загруженный видеопоток не найден")
                    val audio = outputDir.listFiles()?.firstOrNull {
                        it.name.startsWith("$prefix.audio.") && it.length() > 0L
                    } ?: error("Загруженный аудиопоток не найден")
                    runOnUiThread {
                        message.text = "Объединяю видео и звук…"
                        updateDownloadNotification(99, "Объединяю видео и звук", true)
                    }
                    val command = "-y -i ${quoteFfmpeg(video.absolutePath)} -i ${quoteFfmpeg(audio.absolutePath)} -map 0:v:0 -map 1:a:0 -c copy -movflags +faststart ${quoteFfmpeg(finalFile.absolutePath)}"
                    val session = FFmpegKit.execute(command)
                    check(ReturnCode.isSuccess(session.returnCode)) {
                        "Не удалось объединить дорожки: ${session.failStackTrace ?: session.allLogsAsString}"
                    }
                    video.delete()
                    audio.delete()
                    finalFile
                }
                val publicUri = withContext(Dispatchers.IO) {
                    PublicMediaExporter(this@MainActivity).publishVideo(downloaded).also { downloaded.delete() }
                }
                dialog.dismiss()
                completeDownloadNotification("Видео сохранено в Movies/ClipForge")
                Toast.makeText(this@MainActivity, "Сохранено: Movies/ClipForge", Toast.LENGTH_LONG).show()
                val editor = android.content.Intent(this@MainActivity, EditorActivity::class.java).apply {
                    putExtra(EditorActivity.EXTRA_VIDEO_URI, publicUri.toString())
                }
                startActivity(editor)
            } catch (e: Exception) {
                dialog.dismiss()
                cancelDownloadNotification("Ошибка загрузки")
                val reason = generateSequence<Throwable>(e) { it.cause }.take(8)
                    .joinToString("\n\n") { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
                showDownloadError(reason)
            }
        }
    }

    private val downloadNotificationId = 5107
    private val downloadChannelId = "clipforge_downloads"

    private fun createDownloadNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(downloadChannelId, "Загрузки ClipForge", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Прогресс скачивания видео"
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun updateDownloadNotification(percent: Int, text: String, ongoing: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, downloadChannelId) else Notification.Builder(this)
        builder.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("ClipForge • скачивание").setContentText(text).setOnlyAlertOnce(true).setOngoing(ongoing).setProgress(100, percent.coerceIn(0, 100), percent <= 0)
        getSystemService(NotificationManager::class.java).notify(downloadNotificationId, builder.build())
    }

    private fun completeDownloadNotification(text: String) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, downloadChannelId) else Notification.Builder(this)
        builder.setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("ClipForge • готово").setContentText(text).setAutoCancel(true).setOngoing(false).setProgress(0, 0, false)
        getSystemService(NotificationManager::class.java).notify(downloadNotificationId, builder.build())
    }

    private fun cancelDownloadNotification(text: String) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, downloadChannelId) else Notification.Builder(this)
        builder.setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle("ClipForge • ошибка").setContentText(text).setAutoCancel(true).setOngoing(false)
        getSystemService(NotificationManager::class.java).notify(downloadNotificationId, builder.build())
    }

    private fun quoteFfmpeg(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun startLinkDownload(url: String, languageIndex: Int, formatSelector: String = "best") {
        val outputDir = File(getExternalFilesDir("Movies") ?: filesDir, "ClipForgeDownloads")
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            Toast.makeText(this, "Не удалось создать папку загрузок", Toast.LENGTH_LONG).show()
            return
        }
        val outputPrefix = "clipforge_${System.currentTimeMillis()}"
        val output = File(outputDir, "$outputPrefix.%(ext)s").absolutePath

        // yt-dlp-android embeds Python + yt-dlp, but does NOT bundle an FFmpeg
        // executable. Never request separate video/audio streams here: that
        // inevitably triggers "You have requested merging" on Android.
        // "best" selects one already-muxed format containing both streams.
        val request = YtDlpRequest(url)
            .setOutputTemplate(output)
            // Keep a single muxed format: this app's downloader does not bundle FFmpeg.
            .addOption("-f", formatSelector)
            .addOption("--no-playlist")
            .addOption("--no-part")
            // Prefer IPv4 on mobile networks and retry transient DNS/API failures.
            .addOption("--force-ipv4")
            .addOption("--socket-timeout", "30")
            .addOption("--retries", "5")
            .addOption("--extractor-retries", "5")
            .addOption("--fragment-retries", "5")
        if (isHappSocksAvailable()) request.addOption("--proxy", "socks5://127.0.0.1:10808")
        // Do not force a YouTube player client: it can override yt-dlp's current
        // client selection and make otherwise valid URLs fail. Cookies are optional.
        cookiesFile?.takeIf { it.isFile && it.length() > 0L }?.let {
            request.addOption("--cookies", it.absolutePath)
        }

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
        val dialog = darkDialog().setTitle("Загрузка видео").setView(panel).create()
        dialog.setCancelable(false)
        dialog.show()
        ensureNotificationPermission()
        updateDownloadNotification(0, "Подключаюсь к источнику…", true)
        lifecycleScope.launch {
            val diagnosticLog = StringBuilder()
            fun appendDiagnostic(level: String, line: String) {
                synchronized(diagnosticLog) {
                    if (diagnosticLog.length < 24000) {
                        diagnosticLog.append("[").append(level).append("] ")
                            .append(line).append("\n")
                    }
                }
            }
            try {
                val response = withContext(Dispatchers.IO) {
                    YtDlp.init(this@MainActivity)
                    installYoutubeClientFallback()
                    // yt-dlp needs both EJS challenge scripts and a real JS runtime.
                    // QuickJS is bundled as an Android arm64 executable by CI.
                    val jsRuntime = installYoutubeJsRuntime()
                    request.addOption("--no-js-runtimes")
                    request.addOption("--js-runtimes", "quickjs:${jsRuntime.absolutePath}")
                    request.addOption("--remote-components", "ejs:github")
                    request.addOption("--verbose")
                    val logCallback = object : LogCallback {
                        override fun onLog(level: String, message: String) {
                            appendDiagnostic(level, message)
                        }
                    }
                    val callback = object : DownloadProgressCallback {
                        override fun onProgressUpdate(progress: Float, etaInSeconds: Long, line: String) {
                            runOnUiThread {
                                bar.isIndeterminate = false
                                bar.progress = progress.toInt().coerceIn(0, 100)
                                message.text = "Загрузка: ${progress.toInt()}% • осталось ~${etaInSeconds}с"
                                updateDownloadNotification(progress.toInt(), "Загружаю видео • осталось ~${etaInSeconds}с", true)
                            }
                        }
                    }

                    var firstFailure: Exception? = null
                    val firstResponse = try {
                        YtDlp.executeDebug(request, logCallback, callback).get()
                    } catch (e: Exception) {
                        firstFailure = e
                        null
                    }
                    firstResponse ?: throw (firstFailure
                        ?: IllegalStateException("yt-dlp не вернул ответ после попытки загрузки."))
                }
                check(response.isSuccess) {
                    "yt-dlp завершился с кодом ${response.exitCode}. Для этого видео сайт мог не предоставить готовый поток с видео и звуком."
                }
                val downloaded = outputDir.listFiles()
                    ?.filter { it.isFile && it.name.startsWith(outputPrefix) && it.length() > 0L }
                    ?.maxByOrNull { it.lastModified() }
                    ?: error("Файл загрузки не найден")
                val publicUri = withContext(Dispatchers.IO) {
                    PublicMediaExporter(this@MainActivity).publishVideo(downloaded).also { downloaded.delete() }
                }
                dialog.dismiss()
                completeDownloadNotification("Видео сохранено в Movies/ClipForge")
                Toast.makeText(this@MainActivity, "Сохранено: Movies/ClipForge", Toast.LENGTH_LONG).show()
                val editor = android.content.Intent(this@MainActivity, EditorActivity::class.java).apply {
                    putExtra(EditorActivity.EXTRA_VIDEO_URI, publicUri.toString())
                }
                startActivity(editor)
            } catch (e: Exception) {
                dialog.dismiss()
                val reason = generateSequence<Throwable>(e) { it.cause }
                    .take(8)
                    .joinToString("\n\n") { error ->
                        "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
                    }
                    .ifBlank { e.javaClass.simpleName }
                val log = synchronized(diagnosticLog) { diagnosticLog.toString() }
                showDownloadError(
                    if (log.isBlank()) reason
                    else "$reason\n\n--- Диагностика yt-dlp ---\n$log"
                )
            }
        }
    }

    /**
     * Copies the bundled QuickJS executable to app-private storage so yt-dlp's
     * subprocess runner can execute it. The EJS scripts themselves are fetched
     * from the official yt-dlp/ejs GitHub repository by yt-dlp.
     */
    private fun installYoutubeJsRuntime(): File {
        // Android extracts files packaged under jniLibs into nativeLibraryDir.
        // Execute QuickJS there instead of copying an ELF executable into filesDir.
        val runtime = File(applicationInfo.nativeLibraryDir, "libqjs.so")
        check(runtime.isFile && runtime.length() > 0L) {
            "Файл QuickJS не найден в nativeLibraryDir: ${runtime.absolutePath}"
        }
        check(runtime.canRead() && runtime.canExecute()) {
            "Android не разрешает запуск QuickJS: path=${runtime.absolutePath}, " +
                "readable=${runtime.canRead()}, executable=${runtime.canExecute()}, size=${runtime.length()}"
        }
        val probe = try {
            ProcessBuilder(runtime.absolutePath, "-e", "print('CLIPFORGE_QJS_OK')")
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            error("Не удалось запустить QuickJS (${e.javaClass.simpleName}): ${e.message ?: "нет текста ошибки"}; " +
                "path=${runtime.absolutePath}; exists=${runtime.exists()}; " +
                "readable=${runtime.canRead()}; executable=${runtime.canExecute()}")
        }
        if (!probe.waitFor(10, TimeUnit.SECONDS)) {
            probe.destroyForcibly()
            error("QuickJS не ответил за 10 секунд; path=${runtime.absolutePath}")
        }
        val probeOutput = probe.inputStream.bufferedReader().use { it.readText() }.trim()
        check(probe.exitValue() == 0 && probeOutput.contains("CLIPFORGE_QJS_OK")) {
            "QuickJS не прошёл самопроверку (код ${probe.exitValue()}): $probeOutput"
        }
        return runtime
    }
    private fun installYoutubeClientFallback() {
        val python = Python.getInstance()
        val runner = python.getModule("ytdlp_runner")
        val patch = """
            if not globals().get("_clipforge_youtube_clients_patch"):
                _clipforge_original_cli_to_opts = _cli_to_opts
                def _clipforge_cli_to_opts(flags):
                    opts = _clipforge_original_cli_to_opts(flags)
                    runtimes = {}
                    remote_components = set()
                    i = 0
                    while i < len(flags):
                        flag = flags[i]
                        if flag == "--no-js-runtimes":
                            runtimes.clear()
                            i += 1
                        elif flag == "--js-runtimes" and i + 1 < len(flags):
                            name, sep, runtime_path = flags[i + 1].partition(":")
                            runtimes[name] = {"path": runtime_path} if sep else {}
                            i += 2
                        elif flag == "--remote-components" and i + 1 < len(flags):
                            remote_components.add(flags[i + 1])
                            i += 2
                        else:
                            i += 1
                    # yt-dlp-android 2.0.2 silently drops these CLI flags.
                    # Set the native YoutubeDL Python options directly instead.
                    # This also makes the active runtime visible in yt-dlp verbose diagnostics.
                    opts["js_runtimes"] = runtimes
                    opts["remote_components"] = remote_components
                    if "--verbose" in flags:
                        opts["verbose"] = True
                    # Do not pin a single YouTube player client. Let current yt-dlp
                    # choose its supported defaults (tv_samsung, visionos, etc.).
                    # Pinning visionos alone can expose only HLS formats and make
                    # the requested single-file "best" format unavailable.
                    opts.pop("http_headers", None)
                    opts.pop("extractor_args", None)
                    return opts
                _cli_to_opts = _clipforge_cli_to_opts
                _clipforge_youtube_clients_patch = True

            def _clipforge_get_formats(url, flags):
                import json
                opts = _cli_to_opts(list(flags or []))
                opts["skip_download"] = True
                opts["quiet"] = True
                opts["no_warnings"] = False
                with yt_dlp.YoutubeDL(opts) as ydl:
                    info = ydl.extract_info(url, download=False)
                all_formats = (info or {}).get("formats", [])
                duration = float((info or {}).get("duration") or 0)
                audio_formats = [item for item in all_formats if item.get("vcodec") == "none" and item.get("acodec") != "none"]
                best_audio = max(audio_formats, key=lambda item: float(item.get("abr") or item.get("tbr") or 0), default={})
                audio_tbr = float(best_audio.get("abr") or best_audio.get("tbr") or 0)
                result = []
                for item in all_formats:
                    if item.get("vcodec") == "none" or not item.get("height"):
                        continue
                    has_audio = item.get("acodec") != "none"
                    exact_size = int(item.get("filesize") or 0)
                    approx_size = int(item.get("filesize_approx") or 0)
                    size = exact_size or approx_size
                    estimated = bool(not exact_size and approx_size)
                    video_tbr = float(item.get("tbr") or 0)
                    if size <= 0 and duration > 0 and video_tbr > 0:
                        combined_tbr = video_tbr if has_audio else video_tbr + audio_tbr
                        size = int(combined_tbr * 1000 / 8 * duration)
                        estimated = size > 0
                    result.append({
                        "format_id": str(item.get("format_id", "")),
                        "height": int(item.get("height") or 0),
                        "width": int(item.get("width") or 0),
                        "ext": str(item.get("ext") or ""),
                        "fps": float(item.get("fps") or 0),
                        "tbr": video_tbr,
                        "filesize": exact_size,
                        "filesize_approx": approx_size,
                        "estimated_size_bytes": size,
                        "size_estimated": estimated,
                        "has_audio": has_audio,
                        "audio_format_id": "" if has_audio else str(best_audio.get("format_id", ""))
                    })
                return json.dumps(result)
            get_formats = _clipforge_get_formats

            def _clipforge_get_audio_formats(url, flags):
                import json
                opts = _cli_to_opts(list(flags or []))
                opts["skip_download"] = True
                opts["quiet"] = True
                with yt_dlp.YoutubeDL(opts) as ydl:
                    info = ydl.extract_info(url, download=False)
                duration = float((info or {}).get("duration") or 0)
                formats = [item for item in (info or {}).get("formats", [])
                           if item.get("vcodec") == "none" and item.get("acodec") not in (None, "none")]
                result = []
                for item in formats:
                    exact_size = int(item.get("filesize") or 0)
                    approx_size = int(item.get("filesize_approx") or 0)
                    size = exact_size or approx_size
                    estimated = bool(not exact_size and approx_size)
                    abr = float(item.get("abr") or item.get("tbr") or 0)
                    if size <= 0 and duration > 0 and abr > 0:
                        size = int(abr * 1000 / 8 * duration)
                        estimated = size > 0
                    result.append({
                        "format_id": str(item.get("format_id", "")),
                        "language": str(item.get("language") or item.get("lang") or "und"),
                        "note": str(item.get("format_note") or item.get("audio_track") or ""),
                        "ext": str(item.get("ext") or ""),
                        "abr": abr,
                        "filesize": exact_size,
                        "filesize_approx": approx_size,
                        "estimated_size_bytes": size,
                        "size_estimated": estimated
                    })
                return json.dumps(result)
            get_audio_formats = _clipforge_get_audio_formats
        """.trimIndent()
        python.getBuiltins().callAttr("exec", patch, runner.get("__dict__"))
    }

    private fun showDownloadError(reason: String) {
        val details = TextView(this).apply {
            text = reason
            textSize = 12f
            setTextColor(white)
            setTextIsSelectable(true)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val scroll = ScrollView(this).apply {
            addView(details)
            isFillViewport = true
        }
        darkDialog()
            .setTitle("Не удалось загрузить")
            .setMessage("Полная ошибка ниже. Нажми «Копировать текст», затем вставь его сюда. Не отправляй cookies.txt.")
            .setView(scroll)
            .setPositiveButton("Копировать текст") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("ClipForge download error", reason))
                Toast.makeText(this, "Текст ошибки скопирован", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Закрыть", null)
            .show()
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
        this.text = text
        gravity = Gravity.CENTER
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(accent)
        minHeight = dp(52)
        setPadding(dp(18), dp(13), dp(18), dp(13))
        val normal = GradientDrawable().apply {
            setColor(Color.rgb(27, 34, 47))
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.rgb(70, 88, 59))
        }
        val ripple = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Color.argb(45, 184, 255, 46)),
            normal,
            null
        )
        background = ripple
        isClickable = true
        isFocusable = true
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
