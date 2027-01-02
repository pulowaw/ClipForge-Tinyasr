package com.clipforge.ai

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.clipforge.ai.editor.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@UnstableApi
// Export UI reports completed segments and keeps the export dialog non-cancelable.
class EditorActivity : ComponentActivity(), TimelineView.Listener {

    companion object {
        const val EXTRA_VIDEO_URI = "clipforge.video_uri"
        const val EXTRA_CUT_POINTS = "clipforge.cut_points"
        const val EXTRA_PROJECT_ID = "clipforge.project_id"
    }

    // Palette: Dark studio + electric lime accents
    private val colorBg = Color.rgb(11, 12, 16)
    private val colorSurface = Color.rgb(20, 22, 30)
    private val colorCard = Color.rgb(29, 32, 43)
    private val colorBorder = Color.rgb(46, 51, 68)
    private val colorLime = Color.rgb(184, 255, 46)
    private val colorWhite = Color.rgb(246, 248, 255)
    private val colorMuted = Color.rgb(148, 156, 178)
    private val colorDanger = Color.rgb(255, 92, 108)

    private var project = EditorProject()
    private lateinit var projectStore: EditorProjectStore
    private val history = ProjectHistory()
    private var selection = TimelineSelection()
    private var playheadMs = 0L
    private var isScrubbing = false
    private var resumeAfterScrub = false
    private var pendingTrimSnapshot: EditorProject? = null
    private var cropMode = false
    private var cropModeStartProject: EditorProject? = null
    private var cropGestureStart: EditorProject? = null
    private var cropGestureChanged = false
    private var cropLastX = 0f
    private var cropLastY = 0f

    private var videoPlayer: ExoPlayer? = null
    private var audioPlayer: ExoPlayer? = null
    private var loadedAudioUri: String? = null
    private lateinit var thumbnailCache: ThumbnailCache

    // Views
    private lateinit var titleView: TextView
    private lateinit var ratioChip: TextView
    private lateinit var undoBtn: TextView
    private lateinit var redoBtn: TextView
    private lateinit var previewStage: FrameLayout
    private lateinit var previewFrame: FrameLayout
    private lateinit var playerTextureView: TextureView
    private lateinit var subtitlePreview: TextView
    private lateinit var subtitleLayer: FrameLayout
    private var lastOverlaySignature: String = ""
    private var draggingTextId: String? = null
    private var dragStartProject: EditorProject? = null
    private var dragChanged = false
    private lateinit var playBtn: TextView
    private lateinit var timeLabel: TextView
    private lateinit var zoomBadge: TextView
    private lateinit var timelineView: TimelineView
    private lateinit var bottomToolsContainer: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private val playbackSync = object : Runnable {
        override fun run() {
            val vp = videoPlayer
            if (vp != null && vp.isPlaying && !isScrubbing && project.videoClips.isNotEmpty()) {
                val idx = vp.currentMediaItemIndex.coerceIn(0, project.videoClips.lastIndex)
                val clip = project.videoClips[idx]
                val posInWindow = vp.currentPosition.coerceIn(0L, clip.trimmedSourceDurationMs)
                val globalMs = project.videoClipStartMs(idx) + (posInWindow / clip.speed).toLong()
                playheadMs = globalMs.coerceIn(0L, project.totalDurationMs)
                timelineView.setPlayheadMs(playheadMs, fromPlayback = true)
                updateTimeUi()
                updateSubtitlePreview()
                syncAudioPlayback(playheadMs, shouldPlay = true)
            }
            handler.postDelayed(this, 32)
        }
    }

    private val addVideosPicker = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) appendVideos(uris)
    }

    private val addAudioPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) importAudioClip(uri)
    }

    private var customFontTargetId: String? = null
    private val editorFontPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val targetId = customFontTargetId
        customFontTargetId = null
        if (uri != null && targetId != null) {
            var importedFile: java.io.File? = null
            runCatching {
                val displayName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }?.takeIf { it.isNotBlank() } ?: "CustomFont"
                val namedExtension = displayName.substringAfterLast('.', "").lowercase()
                val mime = contentResolver.getType(uri)?.lowercase().orEmpty()
                val extension = when {
                    namedExtension == "otf" || mime.contains("opentype") -> "otf"
                    namedExtension == "ttf" || mime.contains("truetype") -> "ttf"
                    else -> "ttf"
                }
                val safeName = displayName.substringBeforeLast('.', displayName)
                    .replace(Regex("[^A-Za-z0-9А-Яа-я_-]"), "_")
                    .trim('_').take(48).ifBlank { "CustomFont" }
                val fontDir = java.io.File(filesDir, "fonts").apply { mkdirs() }
                val target = java.io.File(fontDir, "${safeName}-${System.currentTimeMillis()}.$extension")
                importedFile = target
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Не удалось открыть файл шрифта" }.use { source ->
                        target.outputStream().use { output -> source.copyTo(output) }
                    }
                }
                val typeface = Typeface.createFromFile(target)
                require(typeface != Typeface.DEFAULT || target.length() > 0L) { "Файл не распознан как шрифт TTF/OTF" }
                val block = project.subtitleBlocks.firstOrNull { it.id == targetId }
                    ?: error("Текстовый слой уже удалён")
                updateSubtitleStyle(block, block.style.copy(
                    fontPath = target.absolutePath,
                    fontName = target.nameWithoutExtension
                ))
                Toast.makeText(this, "Шрифт «$safeName» добавлен и применён", Toast.LENGTH_SHORT).show()
            }.onFailure {
                importedFile?.delete()
                Toast.makeText(this, "Не удалось загрузить шрифт: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StudioFonts.load(assets)
        window.statusBarColor = colorBg
        window.navigationBarColor = colorBg

        projectStore = EditorProjectStore(this)
        val projectId = intent.getStringExtra(EXTRA_PROJECT_ID)
        val restored = projectId?.let { projectStore.load(it) }
        val rawUri = intent.getStringExtra(EXTRA_VIDEO_URI)
        if (restored == null && rawUri == null) {
            finish()
            return
        }

        thumbnailCache = ThumbnailCache(this)
        if (restored != null) project = restored
        setContentView(buildEditorUi())
        initPlayers()
        if (restored != null) {
            applyProjectToUiAndPlayer(0L, keepSelection = false)
            if (project.videoClips.isNotEmpty()) {
                Toast.makeText(this, "Проект открыт. Если исходник недоступен, выбери видео заново.", Toast.LENGTH_LONG).show()
            }
        } else {
            loadInitialVideo(Uri.parse(rawUri!!))
        }
    }

    override fun onStart() {
        super.onStart()
        if (::timelineView.isInitialized) {
            handler.removeCallbacks(playbackSync)
            handler.post(playbackSync)
        }
    }

    override fun onStop() {
        handler.removeCallbacks(playbackSync)
        videoPlayer?.pause()
        audioPlayer?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacks(playbackSync)
        if (::playerTextureView.isInitialized) videoPlayer?.clearVideoTextureView(playerTextureView)
        videoPlayer?.release()
        audioPlayer?.release()
        videoPlayer = null
        audioPlayer = null
        super.onDestroy()
    }

    private fun darkDialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun buildEditorUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colorBg)
        }

        // 1. Top Header Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
            setBackgroundColor(colorSurface)
        }
        topBar.addView(iconTextButton("‹", 28f) { finish() }, LinearLayout.LayoutParams(dp(40), dp(40)))
        topBar.addView(iconTextButton("▤", 17f) { showSavedProjects() }, LinearLayout.LayoutParams(dp(36), dp(36)))

        titleView = TextView(this).apply {
            text = project.title
            setTextColor(colorWhite)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setSingleLine(true)
            setPadding(dp(4), 0, dp(8), 0)
            setOnClickListener { showRenameDialog() }
        }
        topBar.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))

        undoBtn = iconTextButton("↶", 20f) { performUndo() }
        redoBtn = iconTextButton("↷", 20f) { performRedo() }
        topBar.addView(undoBtn, LinearLayout.LayoutParams(dp(36), dp(36)))
        topBar.addView(redoBtn, LinearLayout.LayoutParams(dp(36), dp(36)))

        ratioChip = TextView(this).apply {
            text = "${project.aspectRatio.label} ▾"
            textSize = 12f
            setTextColor(colorWhite)
            gravity = Gravity.CENTER
            background = pillDrawable(colorCard, colorBorder, 10)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { showAspectRatioDialog() }
        }
        topBar.addView(ratioChip, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(6) })

        val exportBtn = TextView(this).apply {
            text = "Экспорт"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            background = pillDrawable(colorLime, colorLime, 10)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { openExportFlow() }
        }
        topBar.addView(exportBtn, LinearLayout.LayoutParams(-2, dp(34)).apply { marginStart = dp(8) })
        root.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        // 2. Preview Stage
        previewStage = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(6, 7, 10))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        previewFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipToOutline = true
        }
        playerTextureView = TextureView(this).apply {
            // TextureView renders its own Surface; Android throws if a background drawable is set.
            isOpaque = true
            setOnClickListener { if (!cropMode) togglePlayback() }
        }
        val cropScaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!cropMode) return false
                val clip = selectedVideoClip() ?: return false
                val nextScale = (clip.transformScale * detector.scaleFactor).coerceIn(1f, 5f)
                if (kotlin.math.abs(nextScale - clip.transformScale) > 0.001f) {
                    updateSelectedClipTransform(clip.copy(transformScale = nextScale))
                    cropGestureChanged = true
                }
                return true
            }
        })
        playerTextureView.setOnTouchListener { _, event ->
            if (!cropMode) return@setOnTouchListener false
            cropScaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    cropGestureStart = project
                    cropGestureChanged = false
                    cropLastX = event.x
                    cropLastY = event.y
                    true
                }
                android.view.MotionEvent.ACTION_POINTER_DOWN -> true
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount == 1 && !cropScaleDetector.isInProgress) {
                        val clip = selectedVideoClip()
                        if (clip != null) {
                            val dx = event.x - cropLastX
                            val dy = event.y - cropLastY
                            val maxX = playerTextureView.width * (clip.transformScale - 1f) / 2f
                            val maxY = playerTextureView.height * (clip.transformScale - 1f) / 2f
                            val nextX = (clip.transformOffsetX + dx).coerceIn(-maxX, maxX)
                            val nextY = (clip.transformOffsetY + dy).coerceIn(-maxY, maxY)
                            if (nextX != clip.transformOffsetX || nextY != clip.transformOffsetY) {
                                updateSelectedClipTransform(clip.copy(transformOffsetX = nextX, transformOffsetY = nextY))
                                cropGestureChanged = true
                            }
                        }
                    }
                    cropLastX = event.x
                    cropLastY = event.y
                    true
                }
                android.view.MotionEvent.ACTION_POINTER_UP -> {
                    cropLastX = event.getX(0)
                    cropLastY = event.getY(0)
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    cropGestureStart = null
                    cropGestureChanged = false
                    true
                }
                else -> true
            }
        }
        previewFrame.addView(playerTextureView, FrameLayout.LayoutParams(-1, -1))
        subtitleLayer = FrameLayout(this).apply {
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    post { repositionOverlayLabels() }
                }
            }
        }
        previewFrame.addView(subtitleLayer, FrameLayout.LayoutParams(-1, -1))

        subtitlePreview = TextView(this).apply {
            visibility = View.GONE
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pillDrawable(Color.argb(185, 0, 0, 0), Color.TRANSPARENT, 8)
            setShadowLayer(4f, 0f, 2f, Color.BLACK)
        }
        previewFrame.addView(
            subtitlePreview,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(24)
                leftMargin = dp(12)
                rightMargin = dp(12)
            }
        )
        previewStage.addView(previewFrame, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        previewStage.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePreviewAspectRatio() }
        root.addView(previewStage, LinearLayout.LayoutParams(-1, 0, 1f))

        // 3. Transport Bar
        val transport = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(colorSurface)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        timeLabel = TextView(this).apply {
            text = "00:00.0 / 00:00.0"
            setTextColor(colorWhite)
            textSize = 12f
            typeface = Typeface.MONOSPACE
        }
        transport.addView(timeLabel, LinearLayout.LayoutParams(0, -2, 1f))

        transport.addView(iconTextButton("−1с", 12f) { seekGlobal(playheadMs - 1000L) }, LinearLayout.LayoutParams(dp(40), dp(36)))

        playBtn = TextView(this).apply {
            text = "▶"
            textSize = 18f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            background = pillDrawable(colorLime, colorLime, 18)
            setOnClickListener { togglePlayback() }
        }
        transport.addView(playBtn, LinearLayout.LayoutParams(dp(46), dp(36)).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        })

        transport.addView(iconTextButton("+1с", 12f) { seekGlobal(playheadMs + 1000L) }, LinearLayout.LayoutParams(dp(40), dp(36)))

        val rightBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        zoomBadge = TextView(this).apply {
            text = "1.0x"
            textSize = 11f
            setTextColor(colorLime)
            gravity = Gravity.CENTER
            background = pillDrawable(colorCard, colorBorder, 8)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { timelineView.resetZoom() }
        }
        rightBox.addView(zoomBadge)
        transport.addView(rightBox, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(transport, LinearLayout.LayoutParams(-1, -2))

        // 4. Multi-Track Timeline + quick "+ Клип" button
        val timelineWrap = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(15, 17, 23))
        }
        timelineView = TimelineView(this).apply {
            attachThumbnailCache(thumbnailCache)
            listener = this@EditorActivity
        }
        timelineWrap.addView(timelineView, FrameLayout.LayoutParams(-1, -2))

        val quickAddClip = TextView(this).apply {
            text = "＋"
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            background = pillDrawable(colorLime, colorBg, 10)
            setOnClickListener { addVideosPicker.launch("video/*") }
        }
        timelineWrap.addView(
            quickAddClip,
            FrameLayout.LayoutParams(dp(34), dp(34), Gravity.END or Gravity.TOP).apply {
                topMargin = dp(47)
                marginEnd = dp(10)
            }
        )
        root.addView(timelineWrap, LinearLayout.LayoutParams(-1, -2))

        // 5. Context-Aware Bottom Toolbar
        val toolBarBg = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(colorSurface)
            setPadding(dp(6), dp(6), dp(6), dp(10))
        }
        bottomToolsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        toolBarBg.addView(bottomToolsContainer)
        root.addView(toolBarBg, LinearLayout.LayoutParams(-1, dp(74)))

        updateUndoRedoUi()
        rebuildBottomTools()
        return root
    }

    private fun initPlayers() {
        val vp = ExoPlayer.Builder(this).build()
        videoPlayer = vp
        vp.setVideoTextureView(playerTextureView)
        vp.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playBtn.text = if (isPlaying) "Ⅱ" else "▶"
                syncAudioPlayback(playheadMs, shouldPlay = isPlaying)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                applyActiveClipPlaybackParams()
                project.videoClips.getOrNull(vp.currentMediaItemIndex)?.let { applyClipTransform(it) }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        if (vp.playWhenReady) {
                            playBtn.text = "Ⅱ"
                            syncAudioPlayback(playheadMs, shouldPlay = vp.isPlaying)
                        } else {
                            playBtn.text = "▶"
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        // Keep the play intent visible while the decoder buffers.
                        playBtn.text = if (vp.playWhenReady) "…" else "▶"
                    }
                    Player.STATE_ENDED -> {
                        playheadMs = project.totalDurationMs
                        timelineView.setPlayheadMs(playheadMs)
                        updateTimeUi()
                        updateSubtitlePreview()
                        audioPlayer?.pause()
                        playBtn.text = "▶"
                    }
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                audioPlayer?.pause()
                playBtn.text = "▶"
                Toast.makeText(this@EditorActivity,
                    "Ошибка видео: ${error.errorCodeName}. ${error.message ?: "Попробуй открыть файл заново"}", Toast.LENGTH_LONG).show()
            }
        })

        audioPlayer = ExoPlayer.Builder(this).build()
    }

    private fun loadInitialVideo(uri: Uri) {
        lifecycleScope.launch {
            val clip = withContext(Dispatchers.IO) { readVideoClipMetadata(uri) }
            if (clip == null) {
                Toast.makeText(this@EditorActivity, "Не удалось открыть видео", Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            project = project.copy(videoClips = listOf(clip))
            projectStore.save(project)
            applyProjectToUiAndPlayer(seekMs = 0L, keepSelection = false)
        }
    }

    private fun appendVideos(uris: List<Uri>) {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { uris.mapNotNull { readVideoClipMetadata(it) } }
            if (loaded.isEmpty()) {
                Toast.makeText(this@EditorActivity, "Не удалось прочитать выбранные видео", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val insertAtMs = project.videoTrackDurationMs
            commitProjectChange(project.copy(videoClips = project.videoClips + loaded), seekMs = insertAtMs)
            Toast.makeText(this@EditorActivity, "Добавлено клипов: ${loaded.size}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun importAudioClip(uri: Uri) {
        lifecycleScope.launch {
            val audio = withContext(Dispatchers.IO) { readAudioClipMetadata(uri, playheadMs) }
            if (audio == null) {
                Toast.makeText(this@EditorActivity, "Не удалось открыть аудиофайл", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val updated = project.copy(audioClips = project.audioClips + audio)
            commitProjectChange(updated, seekMs = playheadMs)
            selection = TimelineSelection(SelectionType.AUDIO, audio.id)
            timelineView.setSelection(selection)
            rebuildBottomTools()
            Toast.makeText(this@EditorActivity, "Аудио добавлено: ${audio.title}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun readVideoClipMetadata(uri: Uri): VideoClip? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (dur <= 0L) null else VideoClip(
                uriString = uri.toString(),
                displayName = queryDisplayName(uri) ?: "Клип",
                sourceDurationMs = dur,
                trimStartMs = 0L,
                trimEndMs = dur
            )
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun readAudioClipMetadata(uri: Uri, startAtMs: Long): AudioClip? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (dur <= 0L) null else AudioClip(
                uriString = uri.toString(),
                title = queryDisplayName(uri) ?: "Аудио",
                sourceDurationMs = dur,
                trimStartMs = 0L,
                trimEndMs = dur,
                timelineStartMs = startAtMs
            )
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
            }
        }.getOrNull()
    }

    private fun commitProjectChange(newProject: EditorProject, seekMs: Long = playheadMs, keepSelection: Boolean = true) {
        history.pushSnapshot(project)
        project = newProject
        projectStore.save(project)
        applyProjectToUiAndPlayer(seekMs, keepSelection)
    }

    private fun applyProjectToUiAndPlayer(seekMs: Long, keepSelection: Boolean = true) {
        if (::projectStore.isInitialized) projectStore.save(project)
        val wasPlaying = videoPlayer?.playWhenReady == true
        videoPlayer?.pause()
        audioPlayer?.pause()

        titleView.text = project.title
        ratioChip.text = "${project.aspectRatio.label} ▾"
        timelineView.setProject(project, keepSelection)
        selection = timelineView.selection

        rebuildVideoPlaylist()
        prepareAudioTrack()

        playheadMs = seekMs.coerceIn(0L, project.totalDurationMs)
        timelineView.setPlayheadMs(playheadMs)
        seekVideoPlayerToGlobal(playheadMs)
        updatePreviewAspectRatio()
        updateTimeUi()
        updateSubtitlePreview()
        updateUndoRedoUi()
        rebuildBottomTools()

        if (wasPlaying && playheadMs < project.totalDurationMs) {
            videoPlayer?.play()
            syncAudioPlayback(playheadMs, shouldPlay = true)
        }
    }

    private fun rebuildVideoPlaylist() {
        val vp = videoPlayer ?: return
        val items = project.videoClips.map { clip ->
            MediaItem.Builder()
                .setUri(Uri.parse(clip.uriString))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clip.trimStartMs)
                        .setEndPositionMs(clip.trimEndMs)
                        .build()
                )
                .build()
        }
        vp.setMediaItems(items, true)
        vp.prepare()
    }

    private fun prepareAudioTrack() {
        val ap = audioPlayer ?: return
        val firstAudio = project.audioClips.firstOrNull()
        if (firstAudio == null) {
            loadedAudioUri = null
            ap.stop()
            ap.clearMediaItems()
            return
        }
        if (loadedAudioUri != firstAudio.uriString) {
            loadedAudioUri = firstAudio.uriString
            ap.setMediaItem(MediaItem.fromUri(Uri.parse(firstAudio.uriString)))
            ap.prepare()
        }
        ap.volume = if (firstAudio.muted) 0f else firstAudio.volume
    }

    private fun syncAudioPlayback(globalMs: Long, shouldPlay: Boolean) {
        val ap = audioPlayer ?: return
        val audio = project.audioClips.firstOrNull() ?: return
        ap.volume = if (audio.muted) 0f else audio.volume

        val inRange = globalMs in audio.timelineStartMs until audio.timelineEndMs
        if (!inRange) {
            if (ap.isPlaying) ap.pause()
            return
        }
        val desiredPos = (audio.trimStartMs + (globalMs - audio.timelineStartMs))
            .coerceIn(0L, audio.sourceDurationMs)
        if (abs(ap.currentPosition - desiredPos) > 150L) {
            ap.seekTo(desiredPos)
        }
        if (shouldPlay && !ap.isPlaying) ap.play()
        if (!shouldPlay && ap.isPlaying) ap.pause()
    }

    private fun applyActiveClipPlaybackParams() {
        val vp = videoPlayer ?: return
        val idx = vp.currentMediaItemIndex
        val clip = project.videoClips.getOrNull(idx) ?: return
        vp.playbackParameters = PlaybackParameters(clip.speed)
        vp.volume = if (clip.muted) 0f else clip.volume
        applyClipTransform(clip)
    }

    private fun seekGlobal(targetMs: Long) {
        playheadMs = targetMs.coerceIn(0L, project.totalDurationMs)
        timelineView.setPlayheadMs(playheadMs)
        seekVideoPlayerToGlobal(playheadMs)
        syncAudioPlayback(playheadMs, shouldPlay = videoPlayer?.isPlaying == true)
        updateTimeUi()
        updateSubtitlePreview()
    }

    private fun seekVideoPlayerToGlobal(globalMs: Long) {
        val vp = videoPlayer ?: return
        val loc = project.findVideoClipAt(globalMs) ?: return
        vp.seekTo(loc.index, loc.offsetInTrimmedSourceMs)
        vp.playbackParameters = PlaybackParameters(loc.clip.speed)
        vp.volume = if (loc.clip.muted) 0f else loc.clip.volume
        applyClipTransform(loc.clip)
    }

    private fun togglePlayback() {
        val vp = videoPlayer ?: return
        if (vp.isPlaying || vp.playWhenReady) {
            vp.pause()
            audioPlayer?.pause()
        } else {
            if (playheadMs >= project.totalDurationMs - 60L) seekGlobal(0L)
            if (vp.playbackState == Player.STATE_IDLE) vp.prepare()
            applyActiveClipPlaybackParams()
            vp.play()
            syncAudioPlayback(playheadMs, shouldPlay = true)
        }
    }

    // ---- Editing Actions ----

    private fun splitAtPlayhead() {
        val loc = project.findVideoClipAt(playheadMs) ?: return
        val clip = loc.clip
        val splitSourceMs = clip.trimStartMs + loc.offsetInTrimmedSourceMs
        val minPartMs = max(250L, (250L * clip.speed).toLong())
        if (splitSourceMs - clip.trimStartMs < minPartMs || clip.trimEndMs - splitSourceMs < minPartMs) {
            Toast.makeText(this, "Сдвинь курсор ближе к центру клипа", Toast.LENGTH_SHORT).show()
            return
        }
        val leftClip = clip.copy(trimEndMs = splitSourceMs)
        val rightClip = clip.copy(
            id = UUID.randomUUID().toString(),
            trimStartMs = splitSourceMs
        )
        val updated = project.videoClips.toMutableList().apply {
            set(loc.index, leftClip)
            add(loc.index + 1, rightClip)
        }
        selection = TimelineSelection(SelectionType.VIDEO, rightClip.id)
        commitProjectChange(project.copy(videoClips = updated), seekMs = playheadMs)
        timelineView.setSelection(selection)
        rebuildBottomTools()
        Toast.makeText(this, "Клип разделён", Toast.LENGTH_SHORT).show()
    }

    private fun duplicateSelectedVideo() {
        val idx = project.videoClips.indexOfFirst { it.id == selection.id }
        if (idx < 0) return
        val copy = project.videoClips[idx].copy(id = UUID.randomUUID().toString())
        val updated = project.videoClips.toMutableList().apply { add(idx + 1, copy) }
        selection = TimelineSelection(SelectionType.VIDEO, copy.id)
        commitProjectChange(project.copy(videoClips = updated), seekMs = project.videoClipStartMs(idx) + copy.timelineDurationMs)
        timelineView.setSelection(selection)
        rebuildBottomTools()
    }

    private fun deleteSelectedVideo() {
        if (project.videoClips.size <= 1) {
            Toast.makeText(this, "В проекте должен остаться хотя бы 1 клип", Toast.LENGTH_SHORT).show()
            return
        }
        val idx = project.videoClips.indexOfFirst { it.id == selection.id }
        if (idx < 0) return
        val updated = project.videoClips.toMutableList().apply { removeAt(idx) }
        commitProjectChange(project.copy(videoClips = updated), seekMs = min(playheadMs, updated.sumOf { it.timelineDurationMs }), keepSelection = false)
    }

    private fun moveSelectedVideo(delta: Int) {
        val idx = project.videoClips.indexOfFirst { it.id == selection.id }
        val target = idx + delta
        if (idx < 0 || target !in project.videoClips.indices) return
        val updated = project.videoClips.toMutableList()
        val item = updated.removeAt(idx)
        updated.add(target, item)
        commitProjectChange(project.copy(videoClips = updated), seekMs = playheadMs)
    }

    private fun showSpeedDialog() {
        val idx = project.videoClips.indexOfFirst { it.id == selection.id }
        if (idx < 0) return
        val clip = project.videoClips[idx]
        var chosenSpeed = clip.speed

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(6))
        }
        val valueLabel = TextView(this).apply {
            text = String.format(Locale.US, "Скорость: %.2fx", chosenSpeed)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colorLime)
            gravity = Gravity.CENTER
        }
        box.addView(valueLabel)

        val seekBar = SeekBar(this).apply {
            max = 75 // 0.25x .. 4.00x (step 0.05x)
            progress = ((chosenSpeed - 0.25f) / 0.05f).roundToInt().coerceIn(0, 75)
            progressTintList = ColorStateList.valueOf(colorLime)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    chosenSpeed = 0.25f + p * 0.05f
                    valueLabel.text = String.format(Locale.US, "Скорость: %.2fx", chosenSpeed)
                }
                override fun onStartTrackingTouch(s: SeekBar?) = Unit
                override fun onStopTrackingTouch(s: SeekBar?) = Unit
            })
        }
        box.addView(seekBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        val presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        listOf(0.5f, 1.0f, 1.5f, 2.0f, 4.0f).forEach { sp ->
            val chip = TextView(this).apply {
                text = "${sp}x"
                textSize = 12f
                setTextColor(colorWhite)
                background = pillDrawable(colorCard, colorBorder, 8)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener {
                    chosenSpeed = sp
                    seekBar.progress = ((sp - 0.25f) / 0.05f).roundToInt().coerceIn(0, 75)
                }
            }
            presetsRow.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        }
        box.addView(presetsRow)

        darkDialog()
            .setTitle("Скорость клипа")
            .setView(box)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Применить") { _, _ ->
                val updated = project.videoClips.toMutableList()
                updated[idx] = clip.copy(speed = chosenSpeed)
                commitProjectChange(project.copy(videoClips = updated), seekMs = playheadMs)
            }
            .show()
    }

    private fun showVolumeDialog(forAudio: Boolean) {
        val currentVol: Float
        val currentMuted: Boolean
        val idx: Int
        if (forAudio) {
            idx = project.audioClips.indexOfFirst { it.id == selection.id }
            if (idx < 0) return
            currentVol = project.audioClips[idx].volume
            currentMuted = project.audioClips[idx].muted
        } else {
            idx = project.videoClips.indexOfFirst { it.id == selection.id }
            if (idx < 0) return
            currentVol = project.videoClips[idx].volume
            currentMuted = project.videoClips[idx].muted
        }

        var chosenVol = currentVol
        var chosenMute = currentMuted

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(6))
        }
        val label = TextView(this).apply {
            text = if (chosenMute) "Звук выключен (0%)" else "Громкость: ${(chosenVol * 100).roundToInt()}%"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colorLime)
        }
        box.addView(label)

        val seekBar = SeekBar(this).apply {
            max = 100
            progress = (chosenVol * 100).roundToInt().coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(colorLime)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    chosenVol = p / 100f
                    if (fromUser && p > 0) chosenMute = false
                    label.text = if (chosenMute) "Звук выключен (0%)" else "Громкость: $p%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) = Unit
                override fun onStopTrackingTouch(s: SeekBar?) = Unit
            })
        }
        box.addView(seekBar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        val muteCheck = CheckBox(this).apply {
            text = "Отключить звук (Mute)"
            setTextColor(colorWhite)
            buttonTintList = ColorStateList.valueOf(colorLime)
            isChecked = chosenMute
            setOnCheckedChangeListener { _, checked ->
                chosenMute = checked
                label.text = if (checked) "Звук выключен (0%)" else "Громкость: ${(chosenVol * 100).roundToInt()}%"
            }
        }
        box.addView(muteCheck, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        darkDialog()
            .setTitle(if (forAudio) "Громкость аудиодорожки" else "Громкость видеоклипа")
            .setView(box)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Применить") { _, _ ->
                if (forAudio) {
                    val list = project.audioClips.toMutableList()
                    list[idx] = list[idx].copy(volume = chosenVol, muted = chosenMute)
                    commitProjectChange(project.copy(audioClips = list), seekMs = playheadMs)
                } else {
                    val list = project.videoClips.toMutableList()
                    list[idx] = list[idx].copy(volume = chosenVol, muted = chosenMute)
                    commitProjectChange(project.copy(videoClips = list), seekMs = playheadMs)
                }
            }
            .show()
    }

    private fun deleteSelectedAudio() {
        val updated = project.audioClips.filterNot { it.id == selection.id }
        commitProjectChange(project.copy(audioClips = updated), seekMs = playheadMs, keepSelection = false)
    }

    private fun addSubtitleAtPlayhead() {
        showSubtitleEditDialog(existing = null)
    }

    private fun addTextLayer() {
        val start = playheadMs
        val block = SubtitleBlock(
            text = "Новый текст",
            startMs = start,
            endMs = start + 3000L,
            style = SubtitleStyle(
                fontName = "sans-serif-black",
                textSize = 0.06f,
                verticalPosition = 0.5f,
                backgroundEnabled = false,
                strokeEnabled = true
            ),
            kind = "text"
        )
        selection = TimelineSelection(SelectionType.SUBTITLE, block.id)
        commitProjectChange(project.copy(subtitleBlocks = project.subtitleBlocks + block), seekMs = start)
        timelineView.setSelection(selection)
        showSubtitleEditDialog(block)
    }

    private fun generateAiSubtitles() {
        val clip = project.videoClips.firstOrNull() ?: return
        val languages = arrayOf("Русский", "English", "Українська")
        showLanguagePicker(languages) { which ->
                val code = arrayOf("ru", "en", "uk")[which]
                val progressDialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Создаю субтитры")
                    .setMessage("Распознавание выполняется на устройстве. Это может занять время.")
                    .setCancelable(false).create()
                progressDialog.show()
                lifecycleScope.launch {
                    try {
                        val json = withContext(Dispatchers.IO) {
                            val asr = NativeAsr(this@EditorActivity)
                            try {
                                asr.load()
                                VideoTranscriber(this@EditorActivity, asr)
                                    .transcribe(Uri.parse(clip.uriString), code)
                            } finally { asr.close() }
                        }
                        val array = JSONArray(json)
                        val generated = mutableListOf<SubtitleBlock>()
                        for (i in 0 until array.length()) {
                            val item = array.optJSONObject(i) ?: continue
                            val text = item.optString("text").trim()
                            val start = (item.optDouble("start") * 1000).toLong().coerceAtLeast(0L)
                            val end = (item.optDouble("end") * 1000).toLong()
                            if (text.isNotEmpty() && end > start) {
                                generated.add(SubtitleBlock(text = text, startMs = start, endMs = end))
                            }
                        }
                        if (generated.isEmpty()) {
                            Toast.makeText(this@EditorActivity, "Речь не распознана", Toast.LENGTH_LONG).show()
                        } else {
                            selection = TimelineSelection(SelectionType.SUBTITLE, generated.first().id)
                            commitProjectChange(project.copy(subtitleBlocks = project.subtitleBlocks.filter { it.kind == "text" } + generated), seekMs = generated.first().startMs)
                            timelineView.setSelection(selection)
                            Toast.makeText(this@EditorActivity, "Добавлено реплик: ${generated.size}", Toast.LENGTH_LONG).show()
                        }
                    } catch (e: Exception) {
                        Toast.makeText(this@EditorActivity, "Ошибка распознавания: ${e.message}", Toast.LENGTH_LONG).show()
                    } finally { progressDialog.dismiss() }
                }
            }
    }

    private fun showLanguagePicker(languages: Array<String>, onSelected: (Int) -> Unit) {
        val dialog = android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(28, 30, 38))
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.rgb(57, 61, 72))
            }
        }
        root.addView(TextView(this).apply {
            text = "Язык распознавания"
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colorWhite)
            setPadding(dp(4), dp(4), dp(4), dp(12))
        })
        languages.forEachIndexed { index, language ->
            root.addView(TextView(this).apply {
                text = language
                textSize = 17f
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(colorWhite)
                setPadding(dp(16), 0, dp(16), 0)
                background = pillDrawable(Color.rgb(39, 42, 52), Color.rgb(58, 62, 74), 12)
                setOnClickListener { dialog.dismiss(); onSelected(index) }
            }, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(7) })
        }
        root.addView(TextView(this).apply {
            text = "Отмена"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(colorLime)
            setPadding(0, dp(12), 0, dp(2))
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, dp(44)))
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(resources.displayMetrics.widthPixels - dp(48), -2)
    }

    private fun editSelectedSubtitleStyle() {
        val block = project.subtitleBlocks.firstOrNull { it.id == selection.id } ?: return
        val group = project.subtitleBlocks.filter { it.kind == block.kind }
        CaptionStudio(this, block.text, block.style, group.size, block.kind == "text", {
            customFontTargetId = block.id
            editorFontPicker.launch(arrayOf("*/*"))
        }) { style, all ->
            val updated = project.subtitleBlocks.map { item ->
                if (item.id == block.id || (all && item.kind == block.kind)) {
                    item.copy(style = style.copy(horizontalPosition = item.style.horizontalPosition,
                        verticalPosition = item.style.verticalPosition))
                } else item
            }
            commitProjectChange(project.copy(subtitleBlocks = updated), seekMs = playheadMs)
            selection = TimelineSelection(SelectionType.SUBTITLE, block.id)
            timelineView.setSelection(selection)
            rebuildBottomTools()
        }.show()
    }

    private fun updateSubtitleStyle(block: SubtitleBlock, style: SubtitleStyle) {
        val updated = project.subtitleBlocks.map { if (it.id == block.id) it.copy(style = style) else it }
        commitProjectChange(project.copy(subtitleBlocks = updated), seekMs = playheadMs)
        selection = TimelineSelection(SelectionType.SUBTITLE, block.id)
        timelineView.setSelection(selection)
        rebuildBottomTools()
    }

    private fun editSelectedSubtitleAnimation() {
        val block = project.subtitleBlocks.firstOrNull { it.id == selection.id } ?: return
        val options = studioMotions.toTypedArray()
        darkDialog().setTitle("Анимация текста").setItems(options) { _, which ->
            val updated = project.subtitleBlocks.map { if (it.id == block.id) it.copy(style = it.style.copy(animation = options[which])) else it }
            commitProjectChange(project.copy(subtitleBlocks = updated), seekMs = playheadMs)
        }.show()
    }

    private fun editSelectedSubtitlePosition() {
        val block = project.subtitleBlocks.firstOrNull { it.id == selection.id } ?: return
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val xLabel = TextView(this).apply { text = "По горизонтали"; setTextColor(colorWhite) }
        val x = SeekBar(this).apply { max = 100; progress = (block.style.horizontalPosition * 100).toInt().coerceIn(0,100) }
        val yLabel = TextView(this).apply { text = "По вертикали"; setTextColor(colorWhite) }
        val y = SeekBar(this).apply { max = 80; progress = ((block.style.verticalPosition - 0.1f) * 100).toInt().coerceIn(0,80) }
        content.addView(xLabel); content.addView(x); content.addView(yLabel); content.addView(y)
        darkDialog().setTitle("Положение текста").setView(content)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Применить") { _, _ ->
                updateSubtitleStyle(block, block.style.copy(
                    horizontalPosition = x.progress / 100f,
                    verticalPosition = (0.1f + y.progress / 100f).coerceIn(0.1f,0.9f)
                ))
            }.show()
    }

    private fun openEditorSplitDialog() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        val mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("По длительности (секунды)", "На количество частей", "По смысловым паузам в речи"))
        }
        val value = EditText(this).apply {
            setText("60"); hint = "Целевая длительность в секундах"; inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(colorWhite); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val withSubs = CheckBox(this).apply {
            text = "Вшить текст и субтитры в видео"; setTextColor(colorWhite); isChecked = true
        }
        val fillCanvas = CheckBox(this).apply {
            text = "Заполнять пустые поля кадром (обрезать края)"; setTextColor(colorWhite); isChecked = false
        }
        content.addView(mode); content.addView(value); content.addView(withSubs); content.addView(fillCanvas)
        mode.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                value.hint = if (position == 2) "Желаемая длина части (сек.)" else "Например, 30 или 5"
            }
        }
        darkDialog().setTitle("Нарезка видео").setView(content)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Начать") { _, _ ->
                val amount = value.text.toString().toIntOrNull()
                val selected = mode.selectedItemPosition
                if (amount == null || amount !in 1..3600 || (selected == 1 && amount > 500)) {
                    Toast.makeText(this, "Проверь значение нарезки", Toast.LENGTH_SHORT).show()
                } else if (selected == 2) {
                    val cuts = buildSpeechCutPoints(amount * 1000L)
                    if (cuts.isEmpty()) Toast.makeText(this,
                        "Не хватает субтитров с таймингами. Сначала распознай речь.", Toast.LENGTH_LONG).show()
                    else exportSplitAtPoints(cuts, withSubs.isChecked, fillCanvas.isChecked)
                } else exportSplit(amount, selected == 1, withSubs.isChecked, fillCanvas.isChecked)
            }.show()
    }

    // Finds phrase boundaries near the requested duration. This is speech-aware
    // splitting by word timings and pauses, not a claim of semantic AI understanding.
    private fun buildSpeechCutPoints(targetMs: Long): List<Long> {
        val words = project.subtitleBlocks.filter { it.kind != "text" && it.text.isNotBlank() }
            .sortedBy { it.startMs }
        if (words.size < 2) return emptyList()
        val duration = project.videoClips.singleOrNull()?.sourceDurationMs ?: return emptyList()
        val cuts = mutableListOf<Long>()
        var segmentStart = 0L
        while (duration - segmentStart > targetMs * 1.45f) {
            val minAt = segmentStart + (targetMs * 0.65f).toLong()
            val maxAt = minOf(segmentStart + (targetMs * 1.4f).toLong(), duration - targetMs / 2)
            val candidates = words.zipWithNext().mapNotNull { (a, b) ->
                val boundary = (a.endMs + b.startMs) / 2L
                if (boundary in minAt..maxAt) {
                    val pause = (b.startMs - a.endMs).coerceAtLeast(0L)
                    Triple(boundary, pause, kotlin.math.abs(boundary - (segmentStart + targetMs)))
                } else null
            }
            if (candidates.isEmpty()) break
            val chosen = candidates.maxByOrNull { (_, pause, distance) ->
                (pause.coerceAtMost(1200L) * 2L) - distance / 8L
            } ?: break
            if (chosen.first <= segmentStart) break
            cuts += chosen.first
            segmentStart = chosen.first
        }
        return cuts
    }

    private fun exportSplitAtPoints(cutPointsMs: List<Long>, withSubs: Boolean, fillCanvas: Boolean) {
        if (project.videoClips.size != 1) {
            Toast.makeText(this, "Нарезка работает с одним исходным видео.", Toast.LENGTH_LONG).show()
            return
        }
        val clip = project.videoClips.first()
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false; max = 100; progress = 0
            progressTintList = ColorStateList.valueOf(colorLime)
            progressBackgroundTintList = ColorStateList.valueOf(colorBorder)
        }
        val progressText = TextView(this).apply {
            text = "Подготовка экспорта…"; setTextColor(colorWhite); textSize = 14f
            setPadding(0, dp(4), 0, dp(12))
        }
        val progressPercent = TextView(this).apply {
            text = "0%"; setTextColor(colorLime); textSize = 13f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.END
        }
        val progressBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(18))
            addView(progressText)
            addView(progress, LinearLayout.LayoutParams(-1, dp(8)))
            addView(progressPercent, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Смысловая нарезка")
            .setView(progressBox).setCancelable(false).create()
        dialog.show()
        lifecycleScope.launch {
            try {
                val json = if (withSubs) JSONArray().also { arr ->
                    project.subtitleBlocks.forEach { block ->
                        val st = block.style
                        val styleJson = org.json.JSONObject()
                            .put("fontName", st.fontName).put("fontPath", st.fontPath ?: "")
                            .put("textSize", st.textSize.toDouble())
                            .put("verticalPosition", st.verticalPosition.toDouble())
                            .put("horizontalPosition", st.horizontalPosition.toDouble())
                            .put("textColor", st.textColor).put("backgroundColor", st.backgroundColor)
                            .put("backgroundEnabled", st.backgroundEnabled).put("strokeEnabled", st.strokeEnabled)
                            .put("strokeColor", st.strokeColor).put("strokeWidth", st.strokeWidth.toDouble())
                            .put("animation", st.animation)
                        arr.put(org.json.JSONObject().put("start", block.startMs / 1000.0)
                            .put("end", block.endMs / 1000.0).put("text", block.text)
                            .put("kind", block.kind).put("style", styleJson))
                    }
                }.toString() else null
                val videos = withContext(Dispatchers.Main) {
                    VideoSplitter(this@EditorActivity).splitAtPoints(
                        Uri.parse(clip.uriString), cutPointsMs, json,
                        project.subtitleBlocks.firstOrNull()?.style ?: SubtitleStyle(),
                        project.aspectRatio.ratio,
                        fillCanvas
                    ) { done, total ->
                        runOnUiThread {
                            val percent = (done * 100 / total.coerceAtLeast(1)).coerceIn(0, 100)
                            progress.progress = percent
                            progressText.text = "Готово частей: $done из $total"
                            progressPercent.text = "$percent%"
                        }
                    }
                }
                val published = withContext(Dispatchers.IO) {
                    PublicMediaExporter(this@EditorActivity).publish(videos, emptyList())
                }
                Toast.makeText(this@EditorActivity,
                    "Готово: ${published.first} смысловых частей. Movies/ClipForge",
                    Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this@EditorActivity, "Ошибка нарезки: ${e.message}", Toast.LENGTH_LONG).show()
            } finally { dialog.dismiss() }
        }
    }

    private fun exportSplit(amount: Int, byCount: Boolean, withSubs: Boolean, fillCanvas: Boolean) {
        if (project.videoClips.size != 1) {
            Toast.makeText(this, "Нарезка пока работает с одним исходным видео. Сначала экспортируй один клип.", Toast.LENGTH_LONG).show()
            return
        }
        val clip = project.videoClips.first()
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false; max = 100; progress = 0
            progressTintList = ColorStateList.valueOf(colorLime)
            progressBackgroundTintList = ColorStateList.valueOf(colorBorder)
        }
        val progressText = TextView(this).apply {
            text = "Подготовка экспорта…"; setTextColor(colorWhite); textSize = 14f
            setPadding(0, dp(4), 0, dp(12))
        }
        val progressPercent = TextView(this).apply {
            text = "0%"; setTextColor(colorLime); textSize = 13f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.END
        }
        val progressBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(18))
            addView(progressText)
            addView(progress, LinearLayout.LayoutParams(-1, dp(8)))
            addView(progressPercent, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Экспорт видео")
            .setView(progressBox).setCancelable(false).create()
        dialog.show()
        lifecycleScope.launch {
            try {
                val json = if (withSubs) JSONArray().also { arr ->
                    project.subtitleBlocks.forEach { block ->
                        val st = block.style
                        val styleJson = org.json.JSONObject()
                            .put("fontName", st.fontName)
                            .put("fontPath", st.fontPath ?: "")
                            .put("textSize", st.textSize.toDouble())
                            .put("verticalPosition", st.verticalPosition.toDouble())
                            .put("horizontalPosition", st.horizontalPosition.toDouble())
                            .put("textColor", st.textColor)
                            .put("backgroundColor", st.backgroundColor)
                            .put("backgroundEnabled", st.backgroundEnabled)
                            .put("strokeEnabled", st.strokeEnabled)
                            .put("strokeColor", st.strokeColor)
                            .put("strokeWidth", st.strokeWidth.toDouble())
                            .put("animation", st.animation)
                        arr.put(org.json.JSONObject().put("start", block.startMs / 1000.0)
                            .put("end", block.endMs / 1000.0).put("text", block.text)
                            .put("kind", block.kind).put("style", styleJson))
                    }
                }.toString() else null
                val videos = withContext(Dispatchers.Main) {
                    VideoSplitter(this@EditorActivity).split(
                        Uri.parse(clip.uriString),
                        if (byCount) 60 else amount,
                        json,
                        project.subtitleBlocks.firstOrNull()?.style ?: SubtitleStyle(),
                        if (byCount) amount else null,
                        project.aspectRatio.ratio,
                        fillCanvas
                    ) { done, total ->
                        runOnUiThread {
                            val percent = (done * 100 / total.coerceAtLeast(1)).coerceIn(0, 100)
                            progress.progress = percent
                            progressText.text = "Готово частей: $done из $total"
                            progressPercent.text = "$percent%"
                        }
                    }
                }
                val srt = if (withSubs && json != null) withContext(Dispatchers.IO) {
                    SubtitleWriter().writeForSegments(json, videos, if (byCount) 60 else amount,
                        totalDurationMs = clip.sourceDurationMs, partsCount = if (byCount) amount else null)
                } else emptyList()
                val published = withContext(Dispatchers.IO) { PublicMediaExporter(this@EditorActivity).publish(videos, srt) }
                Toast.makeText(this@EditorActivity, "Готово: ${published.first} видео. Movies/ClipForge", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this@EditorActivity, "Ошибка экспорта: ${e.message}", Toast.LENGTH_LONG).show()
            } finally { dialog.dismiss() }
        }
    }

    private fun showSubtitleEditDialog(existing: SubtitleBlock?) {
        val input = EditText(this).apply {
            setText(existing?.text ?: "")
            hint = "Введи текст субтитра..."
            setTextColor(colorWhite)
            setHintTextColor(colorMuted)
            minLines = 2
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        darkDialog()
            .setTitle(when { existing == null -> "Новый субтитр"; existing.kind == "text" -> "Редактировать текст"; else -> "Редактировать субтитр" })
            .setView(input)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) return@setPositiveButton
                if (existing == null) {
                    val start = playheadMs
                    val end = if (project.totalDurationMs > start + 500L) {
                        min(project.totalDurationMs, start + 2500L)
                    } else {
                        start + 2500L
                    }
                    val block = SubtitleBlock(text = text, startMs = start, endMs = end)
                    selection = TimelineSelection(SelectionType.SUBTITLE, block.id)
                    commitProjectChange(project.copy(subtitleBlocks = project.subtitleBlocks + block), seekMs = playheadMs)
                    timelineView.setSelection(selection)
                    rebuildBottomTools()
                } else {
                    val updated = project.subtitleBlocks.map {
                        if (it.id == existing.id) it.copy(text = text) else it
                    }
                    commitProjectChange(project.copy(subtitleBlocks = updated), seekMs = playheadMs)
                }
            }
            .show()
    }

    private fun showSubtitleDurationDialog() {
        val block = project.subtitleBlocks.firstOrNull { it.id == selection.id } ?: return
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val startInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((block.startMs / 1000L).toString())
            hint = "Начало, секунды"
            setTextColor(colorWhite)
        }
        val endInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((block.endMs / 1000L).toString())
            hint = "Конец, секунды"
            setTextColor(colorWhite)
        }
        content.addView(TextView(this).apply { text = "Начало (сек.)"; setTextColor(colorMuted) })
        content.addView(startInput)
        content.addView(TextView(this).apply { text = "Конец (сек.)"; setTextColor(colorMuted) })
        content.addView(endInput)
        darkDialog().setTitle("Длительность слоя").setView(content)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Применить") { _, _ ->
                val start = startInput.text.toString().toLongOrNull()?.times(1000L)
                val end = endInput.text.toString().toLongOrNull()?.times(1000L)
                if (start == null || end == null || start < 0L || end <= start) {
                    Toast.makeText(this, "Проверь время начала и конца", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val updated = project.subtitleBlocks.map {
                    if (it.id == block.id) it.copy(startMs = start, endMs = end) else it
                }
                commitProjectChange(project.copy(subtitleBlocks = updated), seekMs = start)
            }.show()
    }

    private fun duplicateSelectedSubtitle() {
        val sub = project.subtitleBlocks.firstOrNull { it.id == selection.id } ?: return
        val copy = sub.copy(
            id = UUID.randomUUID().toString(),
            startMs = sub.endMs,
            endMs = sub.endMs + sub.durationMs
        )
        selection = TimelineSelection(SelectionType.SUBTITLE, copy.id)
        commitProjectChange(project.copy(subtitleBlocks = project.subtitleBlocks + copy), seekMs = copy.startMs)
        timelineView.setSelection(selection)
        rebuildBottomTools()
    }

    private fun deleteSelectedSubtitle() {
        val updated = project.subtitleBlocks.filterNot { it.id == selection.id }
        commitProjectChange(project.copy(subtitleBlocks = updated), seekMs = playheadMs, keepSelection = false)
    }

    private fun showAspectRatioDialog() {
        val presets = AspectRatioPreset.values()
        val labels = presets.map { it.label }.toTypedArray()
        darkDialog()
            .setTitle("Соотношение сторон")
            .setItems(labels) { _, which ->
                commitProjectChange(project.copy(aspectRatio = presets[which]), seekMs = playheadMs)
            }
            .show()
    }

    private fun showRenameDialog() {
        val input = EditText(this).apply {
            setText(project.title)
            setTextColor(colorWhite)
            setSingleLine(true)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        darkDialog()
            .setTitle("Название проекта")
            .setView(input)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Сохранить") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "Проект 01" }
                commitProjectChange(project.copy(title = name), seekMs = playheadMs)
            }
            .show()
    }

    private fun performUndo() {
        val prev = history.undo(project) ?: return
        project = prev
        projectStore.save(project)
        applyProjectToUiAndPlayer(playheadMs.coerceIn(0L, project.totalDurationMs))
    }

    private fun performRedo() {
        val next = history.redo(project) ?: return
        project = next
        projectStore.save(project)
        applyProjectToUiAndPlayer(playheadMs.coerceIn(0L, project.totalDurationMs))
    }

    private fun showSavedProjects() {
        val saved = projectStore.list()
        if (saved.isEmpty()) {
            Toast.makeText(this, "Сохранённых проектов пока нет", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = saved.map { item ->
            val duration = item.totalDurationMs / 1000L
            "${item.title}  ·  ${item.videoClips.size} видео  ·  ${duration / 60}:${(duration % 60).toString().padStart(2, '0')}"
        }.toTypedArray()
        darkDialog().setTitle("Мои проекты")
            .setItems(labels) { _, which ->
                val selected = saved[which]
                history.pushSnapshot(project)
                project = selected
                applyProjectToUiAndPlayer(0L, keepSelection = false)
                Toast.makeText(this, "Открыт проект: ${selected.title}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun openExportFlow() {
        if (project.videoClips.isEmpty()) return
        projectStore.save(project)
        openEditorSplitDialog()
    }

    // ---- TimelineView.Listener ----

    override fun onScrubStart() {
        isScrubbing = true
        resumeAfterScrub = videoPlayer?.playWhenReady == true
        videoPlayer?.pause()
        audioPlayer?.pause()
    }

    override fun onScrub(timelineMs: Long) {
        playheadMs = timelineMs
        seekVideoPlayerToGlobal(timelineMs)
        updateTimeUi()
        updateSubtitlePreview()
    }

    override fun onScrubEnd(timelineMs: Long) {
        isScrubbing = false
        playheadMs = timelineMs.coerceIn(0L, project.totalDurationMs)
        seekVideoPlayerToGlobal(playheadMs)
        updateTimeUi()
        updateSubtitlePreview()
        if (resumeAfterScrub && playheadMs < project.totalDurationMs) {
            videoPlayer?.play()
            syncAudioPlayback(playheadMs, shouldPlay = true)
        }
        resumeAfterScrub = false
    }

    override fun onSelectionChanged(selection: TimelineSelection) {
        this.selection = selection
        rebuildBottomTools()
    }

    override fun onVideoClipTrimPreview(clipId: String, trimStartMs: Long, trimEndMs: Long, previewTimelineMs: Long) {
        if (pendingTrimSnapshot == null) pendingTrimSnapshot = project
        val updated = project.videoClips.map {
            if (it.id == clipId) it.copy(trimStartMs = trimStartMs, trimEndMs = trimEndMs) else it
        }
        project = project.copy(videoClips = updated)
        timelineView.setProject(project, keepSelection = true)
        updateTimeUi()
    }

    override fun onVideoClipTrimCommitted(clipId: String, trimStartMs: Long, trimEndMs: Long) {
        val before = pendingTrimSnapshot ?: project
        pendingTrimSnapshot = null
        history.pushSnapshot(before)
        val updated = project.videoClips.map {
            if (it.id == clipId) it.copy(trimStartMs = trimStartMs, trimEndMs = trimEndMs) else it
        }
        project = project.copy(videoClips = updated)
        applyProjectToUiAndPlayer(playheadMs.coerceIn(0L, project.totalDurationMs))
    }

    override fun onSwapVideoClips(fromIndex: Int, toIndex: Int) {
        if (fromIndex !in project.videoClips.indices || toIndex !in project.videoClips.indices) return
        val updated = project.videoClips.toMutableList()
        val moved = updated.removeAt(fromIndex)
        updated.add(toIndex, moved)
        commitProjectChange(project.copy(videoClips = updated), seekMs = playheadMs)
    }

    override fun onAudioClipChanged(clipId: String, timelineStartMs: Long, trimStartMs: Long, trimEndMs: Long, committed: Boolean) {
        if (!committed && pendingTrimSnapshot == null) pendingTrimSnapshot = project
        val updated = project.audioClips.map {
            if (it.id == clipId) it.copy(timelineStartMs = timelineStartMs, trimStartMs = trimStartMs, trimEndMs = trimEndMs) else it
        }
        if (committed) {
            val before = pendingTrimSnapshot ?: project
            pendingTrimSnapshot = null
            history.pushSnapshot(before)
            project = project.copy(audioClips = updated)
            applyProjectToUiAndPlayer(playheadMs)
        } else {
            project = project.copy(audioClips = updated)
            timelineView.setProject(project, keepSelection = true)
            updateTimeUi()
        }
    }

    override fun onSubtitleChanged(blockId: String, startMs: Long, endMs: Long, committed: Boolean) {
        if (!committed && pendingTrimSnapshot == null) pendingTrimSnapshot = project
        val updated = project.subtitleBlocks.map {
            if (it.id == blockId) it.copy(startMs = startMs, endMs = endMs) else it
        }
        if (committed) {
            val before = pendingTrimSnapshot ?: project
            pendingTrimSnapshot = null
            history.pushSnapshot(before)
            project = project.copy(subtitleBlocks = updated)
            applyProjectToUiAndPlayer(playheadMs)
        } else {
            project = project.copy(subtitleBlocks = updated)
            timelineView.setProject(project, keepSelection = true)
            updateSubtitlePreview()
            updateTimeUi()
        }
    }

    override fun onSubtitleDoubleTap(blockId: String) {
        val block = project.subtitleBlocks.firstOrNull { it.id == blockId } ?: return
        showSubtitleEditDialog(block)
    }

    override fun onAddAudioClicked() {
        addAudioPicker.launch("audio/*")
    }

    override fun onAddSubtitleClicked() {
        addSubtitleAtPlayhead()
    }

    override fun onZoomChanged(zoomScale: Float) {
        zoomBadge.text = String.format(Locale.US, "%.1fx", zoomScale)
    }

    // ---- UI Updates ----

    private fun updatePreviewAspectRatio() {
        if (!::previewFrame.isInitialized || !::previewStage.isInitialized) return
        val availableW = (previewStage.width - previewStage.paddingLeft - previewStage.paddingRight).coerceAtLeast(1)
        val availableH = (previewStage.height - previewStage.paddingTop - previewStage.paddingBottom).coerceAtLeast(1)
        val ratio = project.aspectRatio.ratio
        val lp = previewFrame.layoutParams as FrameLayout.LayoutParams
        if (ratio == null) {
            lp.width = -1
            lp.height = -1
        } else {
            val targetW = min(availableW.toFloat(), availableH * ratio).roundToInt().coerceAtLeast(1)
            val targetH = min(availableH.toFloat(), availableW / ratio).roundToInt().coerceAtLeast(1)
            lp.width = targetW
            lp.height = targetH
        }
        previewFrame.layoutParams = lp
    }

    private fun updateTimeUi() {
        if (!::timeLabel.isInitialized) return
        fun format(ms: Long): String {
            val safe = ms.coerceAtLeast(0L)
            val totalSec = safe / 1000L
            val tenth = (safe % 1000L) / 100L
            return String.format(Locale.US, "%02d:%02d.%d", totalSec / 60L, totalSec % 60L, tenth)
        }
        timeLabel.text = "${format(playheadMs)} / ${format(project.totalDurationMs)}"
    }

    private fun updateSubtitlePreview() {
        if (!::subtitleLayer.isInitialized || draggingTextId != null) return
        val active = project.subtitleBlocks
            .filter { playheadMs >= it.startMs && playheadMs <= it.endMs && it.text.isNotBlank() }
            .sortedBy { it.id }
        val signature = active.joinToString("|") { block ->
            val st = block.style
            listOf(block.id, block.text, st.fontName, st.fontPath, st.textSize, st.textColor, st.backgroundColor,
                st.backgroundEnabled, st.strokeEnabled, st.strokeColor, st.strokeWidth,
                st.horizontalPosition, st.verticalPosition, st.animation, st.textCase).joinToString(":")
        }
        if (signature == lastOverlaySignature) return
        lastOverlaySignature = signature
        subtitleLayer.removeAllViews()
        active.forEach { block ->
            val style = block.style
            val label = OutlinedTextView(this).apply {
                // Do not let Android draw a new overlay at (0, 0) before its saved position is applied.
                visibility = View.INVISIBLE
                text = formatCaptionText(block.text, style.textCase)
                gravity = Gravity.CENTER
                setTextColor(style.textColor)
                textSize = (previewFrame.width * style.textSize).coerceIn(12f, 64f) /
                    resources.displayMetrics.scaledDensity
                typeface = StudioFonts.face(style)
                outlineColor = style.strokeColor
                outlineWidthPx = if (style.strokeEnabled) style.strokeWidth * previewFrame.width / 720f else 0f
                // Keep the entire stroke inside the TextView bounds, including thick outlines.
                val strokeInset = kotlin.math.ceil(outlineWidthPx.toDouble()).toInt()
                setPadding(dp(10) + strokeInset, dp(5) + strokeInset, dp(10) + strokeInset, dp(5) + strokeInset)
                background = if (style.backgroundEnabled) pillDrawable(style.backgroundColor, Color.TRANSPARENT, 8) else null
                maxWidth = (previewFrame.width * 0.9f).toInt().coerceAtLeast(dp(120))
                elevation = dp(4).toFloat()
            }
            label.tag = block.id
            subtitleLayer.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
            label.post {
                if (label.parent !== subtitleLayer || draggingTextId != null) return@post
                if (subtitleLayer.width <= 0 || subtitleLayer.height <= 0 || label.width <= 0 || label.height <= 0) {
                    subtitleLayer.post {
                        if (label.parent === subtitleLayer && draggingTextId == null &&
                            subtitleLayer.width > 0 && subtitleLayer.height > 0 &&
                            label.width > 0 && label.height > 0) {
                            positionOverlayLabel(label, style.horizontalPosition, style.verticalPosition)
                            label.visibility = View.VISIBLE
                        }
                    }
                    return@post
                }
                positionOverlayLabel(label, style.horizontalPosition, style.verticalPosition)
                label.visibility = View.VISIBLE
                when (style.animation) {
                    "Снизу" -> { val endY = label.y; label.y += label.textSize; label.animate().y(endY).setDuration(260).start() }
                    "Слева" -> { val endX = label.x; label.x -= label.textSize; label.animate().x(endX).setDuration(260).start() }
                    "Появление" -> { label.alpha = 0f; label.animate().alpha(1f).setDuration(220).start() }
                    "Прыжок" -> { label.scaleX = 0.65f; label.scaleY = 0.65f; label.animate().scaleX(1f).scaleY(1f).setDuration(260).start() }
                    "Плавно" -> { label.alpha = 0f; label.animate().alpha(1f).setDuration(450).start() }
                }
            }

            val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val current = project.subtitleBlocks.firstOrNull { it.id == block.id } ?: return false
                    val nextSize = (current.style.textSize * detector.scaleFactor).coerceIn(0.02f, 0.12f)
                    if (abs(nextSize - current.style.textSize) < 0.0001f) return true
                    val factor = nextSize / current.style.textSize
                    project = project.copy(subtitleBlocks = project.subtitleBlocks.map { item ->
                        if (item.kind == block.kind) item.copy(style = item.style.copy(
                            textSize = (item.style.textSize * factor).coerceIn(0.02f, 0.12f)
                        )) else item
                    })
                    dragChanged = true
                    // A pinch gesture scales every layer of the same kind, not only the touched cue.
                    for (index in 0 until subtitleLayer.childCount) {
                        val child = subtitleLayer.getChildAt(index) as? TextView ?: continue
                        val childId = child.tag as? String ?: continue
                        val childBlock = project.subtitleBlocks.firstOrNull { it.id == childId } ?: continue
                        if (childBlock.kind != block.kind) continue
                        child.textSize = (previewFrame.width * childBlock.style.textSize).coerceIn(12f, 64f) /
                            resources.displayMetrics.scaledDensity
                        child.text = formatCaptionText(childBlock.text, childBlock.style.textCase)
                        child.post {
                            if (child.parent === subtitleLayer) {
                                positionOverlayLabel(child, childBlock.style.horizontalPosition, childBlock.style.verticalPosition)
                            }
                        }
                    }
                    return true
                }
            })

            label.setOnTouchListener { view, event ->
                val v = view as TextView
                pinch.onTouchEvent(event)
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        draggingTextId = block.id
                        dragStartProject = project
                        dragChanged = false
                        dragTouchX = event.rawX
                        dragTouchY = event.rawY
                        v.animate().cancel()
                        v.alpha = 1f
                        selection = TimelineSelection(SelectionType.SUBTITLE, block.id)
                        timelineView.setSelection(selection)
                        rebuildBottomTools()
                        true
                    }
                    android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                        dragChanged = true
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        if (draggingTextId != block.id) return@setOnTouchListener true
                        if (pinch.isInProgress || event.pointerCount > 1) {
                            dragTouchX = event.rawX
                            dragTouchY = event.rawY
                            return@setOnTouchListener true
                        }
                        val dx = event.rawX - dragTouchX
                        val dy = event.rawY - dragTouchY
                        if (abs(dx) + abs(dy) > dp(1)) dragChanged = true
                        val layerWidth = subtitleLayer.width.coerceAtLeast(1)
                        val layerHeight = subtitleLayer.height.coerceAtLeast(1)
                        val deltaX = dx / layerWidth.toFloat()
                        val deltaY = dy / layerHeight.toFloat()
                        val movedPositions = mutableMapOf<String, Pair<Float, Float>>()
                        for (index in 0 until subtitleLayer.childCount) {
                            val child = subtitleLayer.getChildAt(index)
                            val childId = child.tag as? String ?: continue
                            val childBlock = project.subtitleBlocks.firstOrNull { it.id == childId } ?: continue
                            if (childBlock.kind != block.kind) continue
                            val maxX = (layerWidth - child.width).coerceAtLeast(0)
                            val maxY = (layerHeight - child.height).coerceAtLeast(0)
                            child.x = (child.x + dx).coerceIn(0f, maxX.toFloat())
                            child.y = (child.y + dy).coerceIn(0f, maxY.toFloat())
                            movedPositions[childId] = Pair(
                                (child.x + child.width / 2f) / layerWidth,
                                (child.y + child.height / 2f) / layerHeight
                            )
                        }
                        dragTouchX = event.rawX
                        dragTouchY = event.rawY
                        project = project.copy(subtitleBlocks = project.subtitleBlocks.map { item ->
                            if (item.kind == block.kind) {
                                val position = movedPositions[item.id]
                                item.copy(style = item.style.copy(
                                    horizontalPosition = (position?.first ?: (item.style.horizontalPosition + deltaX)).coerceIn(0.02f, 0.98f),
                                    verticalPosition = (position?.second ?: (item.style.verticalPosition + deltaY)).coerceIn(0.02f, 0.98f)
                                ))
                            } else item
                        })
                        true
                    }
                    android.view.MotionEvent.ACTION_POINTER_UP -> {
                        dragTouchX = event.rawX
                        dragTouchY = event.rawY
                        true
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        if (draggingTextId == block.id) {
                            if (dragChanged) {
                                dragStartProject?.let { history.pushSnapshot(it) }
                                lastOverlaySignature = activeOverlaySignature()
                                updateUndoRedoUi()
                            }
                            draggingTextId = null
                            dragStartProject = null
                            dragChanged = false
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        if (::subtitlePreview.isInitialized) subtitlePreview.visibility = View.GONE
    }

    private var dragTouchX = 0f
    private var dragTouchY = 0f

    private fun activeOverlaySignature(): String = project.subtitleBlocks
        .filter { playheadMs >= it.startMs && playheadMs <= it.endMs && it.text.isNotBlank() }
        .sortedBy { it.id }
        .joinToString("|") { block ->
            val st = block.style
            listOf(block.id, block.text, st.fontName, st.fontPath, st.textSize, st.textColor, st.backgroundColor,
                st.backgroundEnabled, st.strokeEnabled, st.strokeColor, st.strokeWidth,
                st.horizontalPosition, st.verticalPosition, st.animation, st.textCase).joinToString(":")
        }

    private fun positionOverlayLabel(label: TextView, horizontal: Float, vertical: Float) {
        if (subtitleLayer.width <= 0 || subtitleLayer.height <= 0 || label.width <= 0 || label.height <= 0) return
        val maxTop = (subtitleLayer.height - label.height).coerceAtLeast(0)
        // Keep the anchor at the same X coordinate regardless of the current word width.
        // TextView gravity centers each word around this fixed anchor.
        label.x = subtitleLayer.width * horizontal - label.width / 2f
        label.y = (subtitleLayer.height * vertical - label.height / 2f).coerceIn(0f, maxTop.toFloat())
    }

    private fun repositionOverlayLabels() {
        // Keep layout callbacks from overwriting live finger-driven positions.
        if (draggingTextId != null) return
        if (!::subtitleLayer.isInitialized || subtitleLayer.width <= 0 || subtitleLayer.height <= 0) return
        for (index in 0 until subtitleLayer.childCount) {
            val label = subtitleLayer.getChildAt(index) as? TextView ?: continue
            val id = label.tag as? String ?: continue
            val block = project.subtitleBlocks.firstOrNull { it.id == id } ?: continue
            label.animate().cancel()
            positionOverlayLabel(label, block.style.horizontalPosition, block.style.verticalPosition)
        }
    }

    private fun updateUndoRedoUi() {
        if (!::undoBtn.isInitialized || !::redoBtn.isInitialized) return
        undoBtn.isEnabled = history.canUndo
        redoBtn.isEnabled = history.canRedo
        undoBtn.alpha = if (history.canUndo) 1f else 0.35f
        redoBtn.alpha = if (history.canRedo) 1f else 0.35f
    }

    private fun rebuildBottomTools() {
        if (!::bottomToolsContainer.isInitialized) return
        bottomToolsContainer.removeAllViews()
        fun addTool(label: String, action: () -> Unit) {
            val button = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12f
                setTextColor(colorWhite)
                background = pillDrawable(colorCard, colorBorder, 9)
                if (label.startsWith("✦") || label == "AI субтитры") {
                    background = pillDrawable(Color.rgb(38, 49, 29), colorLime, 14)
                    setTextColor(colorLime)
                }
                setPadding(dp(13), dp(10), dp(13), dp(10))
                setOnClickListener { action() }
            }
            bottomToolsContainer.addView(button, LinearLayout.LayoutParams(-2, dp(46)).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })
        }
        if (cropMode) {
            addTool("↶ 90°") { rotateSelectedVideo() }
            addTool("Отразить ↔") {
                val clip = selectedVideoClip() ?: return@addTool
                updateSelectedClipTransform(clip.copy(flipHorizontal = !clip.flipHorizontal))
            }
            addTool("Отразить ↕") {
                val clip = selectedVideoClip() ?: return@addTool
                updateSelectedClipTransform(clip.copy(flipVertical = !clip.flipVertical))
            }
            addTool("Сбросить") { resetCropTransform() }
            addTool("Отмена") { exitCropMode(false) }
            addTool("Готово") { exitCropMode(true) }
            return
        }
        when (selection.type) {
            SelectionType.VIDEO -> {
                addTool("Кадрирование") { enterCropMode() }
                addTool("Обрезать") { showTrimDialog() }
                addTool("Скорость") { showSpeedDialog() }
                addTool("Громкость") { showVolumeDialog(false) }
                addTool("Повернуть") { rotateSelectedVideo() }
                addTool("Дублировать") { duplicateSelectedVideo() }
                addTool("Удалить") { deleteSelectedVideo() }
            }
            SelectionType.AUDIO -> {
                addTool("Громкость") { showVolumeDialog(true) }
                addTool("Удалить") { deleteSelectedAudio() }
            }
            SelectionType.SUBTITLE -> {
                val block = project.subtitleBlocks.firstOrNull { it.id == selection.id }
                addTool(if (block?.kind == "text") "Изменить текст" else "Текст") { if (block != null) showSubtitleEditDialog(block) }
                addTool(if (block?.kind == "text") "✦ Стиль текста" else "✦ Стиль") { editSelectedSubtitleStyle() }
                addTool("Положение") { editSelectedSubtitlePosition() }
                addTool("Анимация") { editSelectedSubtitleAnimation() }
                addTool("Свой шрифт") { customFontTargetId = block?.id; editorFontPicker.launch(arrayOf("*/*")) }
                addTool("Длительность") { showSubtitleDurationDialog() }
                addTool("Дублировать") { duplicateSelectedSubtitle() }
                addTool("Удалить") { deleteSelectedSubtitle() }
            }
            SelectionType.NONE -> {
                addTool("＋ Видео") { addVideosPicker.launch("video/*") }
                addTool("＋ Фото") { addVideosPicker.launch("image/*") }
                addTool("＋ Аудио") { addAudioPicker.launch("audio/*") }
                addTool("＋ Текст") { addTextLayer() }
                addTool("AI субтитры") { generateAiSubtitles() }
                addTool("Нарезка") { openEditorSplitDialog() }
                addTool("Формат") { showAspectRatioDialog() }
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun pillDrawable(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), stroke)
        }

    private fun iconTextButton(label: String, sizeSp: Float, action: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = sizeSp
            gravity = Gravity.CENTER
            setTextColor(colorWhite)
            background = pillDrawable(colorCard, colorBorder, 8)
            setOnClickListener { action() }
        }

    private fun showTrimDialog() {
        val clip = project.videoClips.firstOrNull { it.id == selection.id } ?: return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText((clip.trimmedSourceDurationMs / 1000L).toString())
            setTextColor(colorWhite)
            hint = "Длительность в секундах"
        }
        darkDialog().setTitle("Длительность клипа (сек.)").setView(input)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Применить") { _, _ ->
                val seconds = input.text.toString().toLongOrNull() ?: return@setPositiveButton
                val end = (clip.trimStartMs + seconds.coerceAtLeast(1L) * 1000L).coerceAtMost(clip.sourceDurationMs)
                if (end > clip.trimStartMs) {
                    val updated = project.videoClips.map { if (it.id == clip.id) it.copy(trimEndMs = end) else it }
                    commitProjectChange(project.copy(videoClips = updated), seekMs = playheadMs)
                }
            }.show()
    }


    private fun selectedVideoClip(): VideoClip? =
        project.videoClips.firstOrNull { it.id == selection.id }
            ?: project.findVideoClipAt(playheadMs)?.clip

    private fun updateSelectedClipTransform(updatedClip: VideoClip) {
        project = project.copy(videoClips = project.videoClips.map {
            if (it.id == updatedClip.id) updatedClip else it
        })
        applyClipTransform(updatedClip)
    }

    private fun applyClipTransform(clip: VideoClip) {
        if (!::playerTextureView.isInitialized) return
        val scale = clip.transformScale.coerceIn(1f, 5f)
        playerTextureView.scaleX = scale * if (clip.flipHorizontal) -1f else 1f
        playerTextureView.scaleY = scale * if (clip.flipVertical) -1f else 1f
        playerTextureView.rotation = clip.rotationDegrees.toFloat()
        playerTextureView.translationX = clip.transformOffsetX
        playerTextureView.translationY = clip.transformOffsetY
    }

    private fun enterCropMode() {
        val clip = selectedVideoClip() ?: return
        selection = TimelineSelection(SelectionType.VIDEO, clip.id)
        timelineView.setSelection(selection)
        cropModeStartProject = project
        cropMode = true
        videoPlayer?.pause()
        rebuildBottomTools()
        Toast.makeText(this, "Перетаскивай видео одним пальцем, масштабируй двумя", Toast.LENGTH_LONG).show()
    }

    private fun exitCropMode(apply: Boolean) {
        if (!cropMode) return
        cropMode = false
        if (!apply) {
            cropModeStartProject?.let { start ->
                project = start
                project.videoClips.firstOrNull { it.id == selection.id }?.let { applyClipTransform(it) }
                timelineView.setProject(project, keepSelection = true)
            }
        } else {
            cropModeStartProject?.let { before ->
                if (before != project) history.pushSnapshot(before)
            }
        }
        cropModeStartProject = null
        cropGestureStart = null
        updateUndoRedoUi()
        rebuildBottomTools()
    }

    private fun resetCropTransform() {
        val clip = selectedVideoClip() ?: return
        updateSelectedClipTransform(clip.copy(
            transformScale = 1f, transformOffsetX = 0f, transformOffsetY = 0f,
            rotationDegrees = 0, flipHorizontal = false, flipVertical = false
        ))
    }

    private fun rotateSelectedVideo() {
        val clip = selectedVideoClip() ?: return
        val updated = clip.copy(rotationDegrees = (clip.rotationDegrees + 90) % 360)
        if (cropMode) {
            updateSelectedClipTransform(updated)
        } else {
            commitProjectChange(
                project.copy(videoClips = project.videoClips.map { if (it.id == clip.id) updated else it }),
                seekMs = playheadMs
            )
        }
    }



}
