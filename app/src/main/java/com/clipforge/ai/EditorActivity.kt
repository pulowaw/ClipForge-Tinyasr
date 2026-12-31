package com.clipforge.ai

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.exoplayer.ExoPlayer
import java.util.Locale
import kotlin.math.max

class EditorActivity : ComponentActivity() {
    companion object { const val EXTRA_VIDEO_URI = "clipforge.video_uri" }

    private val bg = Color.rgb(10, 11, 15)
    private val panel = Color.rgb(25, 27, 34)
    private val accent = Color.rgb(183, 255, 54)
    private val white = Color.WHITE
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var timeLabel: TextView
    private lateinit var seek: SeekBar
    private lateinit var timeline: LinearLayout
    private lateinit var playButton: TextView
    private lateinit var muteButton: TextView
    private lateinit var splitInfo: TextView
    private var durationMs = 0L
    private var dragging = false
    private var muted = false
    private var speedIndex = 1
    private val speeds = floatArrayOf(0.5f, 1f, 1.5f, 2f)
    private val splitPoints = mutableListOf<Long>()
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            val p = player
            if (p != null) {
                val pos = p.currentPosition.coerceAtLeast(0)
                if (!dragging && durationMs > 0) seek.progress = (pos * 1000 / durationMs).toInt().coerceIn(0, 1000)
                timeLabel.text = "${clock(pos)}  /  ${clock(durationMs)}"
            }
            handler.postDelayed(this, 150)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        val raw = intent.getStringExtra(EXTRA_VIDEO_URI) ?: run { finish(); return }
        val uri = Uri.parse(raw)
        setContentView(buildEditor())
        setupPlayer(uri)
        buildThumbnails(uri)
        handler.post(ticker)
    }

    private fun buildEditor(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        top.addView(toolText("‹", 30f) { finish() }, LinearLayout.LayoutParams(dp(42), dp(48)))
        top.addView(TextView(this).apply {
            text = "Проект 01"; setTextColor(white); textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(toolText("1080P ▾", 13f) { showResolution() })
        top.addView(toolText("Экспорт", 14f, true) { openProcessing() }, LinearLayout.LayoutParams(dp(86), dp(38)))
        root.addView(top)

        playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setBackgroundColor(Color.BLACK)
        }
        root.addView(playerView, LinearLayout.LayoutParams(-1, 0, 1.05f))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        playButton = toolText("▶", 24f) { togglePlayback() }
        controls.addView(playButton, LinearLayout.LayoutParams(dp(52), dp(42)))
        timeLabel = TextView(this).apply { text = "00:00  /  00:00"; setTextColor(Color.LTGRAY); textSize = 12f }
        controls.addView(timeLabel, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(toolText("↶", 22f) { seekTo((player?.currentPosition ?: 0L) - 3000) })
        controls.addView(toolText("↷", 22f) { seekTo((player?.currentPosition ?: 0L) + 3000) })
        root.addView(controls)

        val timelineCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(panel, 12)
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }
        val timelineHeader = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        timelineHeader.addView(TextView(this).apply {
            text = "ВИДЕО"; setTextColor(Color.LTGRAY); textSize = 10f; letterSpacing = .12f
        }, LinearLayout.LayoutParams(0, -2, 1f))
        splitInfo = TextView(this).apply { text = "Разрезы: 0"; setTextColor(accent); textSize = 11f }
        timelineHeader.addView(splitInfo)
        timelineCard.addView(timelineHeader)
        val horizontal = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        timeline = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        horizontal.addView(timeline)
        timelineCard.addView(horizontal, LinearLayout.LayoutParams(-1, dp(68)).apply { topMargin = dp(8) })

        seek = SeekBar(this).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(white)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.DKGRAY)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser && durationMs > 0) timeLabel.text = "${clock(durationMs * value / 1000)}  /  ${clock(durationMs)}"
                }
                override fun onStartTrackingTouch(s: SeekBar?) { dragging = true }
                override fun onStopTrackingTouch(s: SeekBar?) {
                    dragging = false
                    if (durationMs > 0) seekTo(durationMs * (s?.progress ?: 0) / 1000)
                }
            })
        }
        timelineCard.addView(seek, LinearLayout.LayoutParams(-1, dp(26)))
        root.addView(timelineCard, LinearLayout.LayoutParams(-1, dp(142)).apply { topMargin = dp(8) })

        val trackButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        trackButtons.addView(trackLabel("＋ Добавить аудио"), LinearLayout.LayoutParams(0, dp(38), 1f))
        trackButtons.addView(trackLabel("＋ Текст"), LinearLayout.LayoutParams(0, dp(38), 1f))
        root.addView(trackButtons)

        val toolScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(8))
        }
        tools.addView(bottomTool("✂", "Разделить") { addSplit() })
        tools.addView(bottomTool("◷", "Скорость") { changeSpeed() })
        muteButton = bottomTool("◖", "Звук") { toggleMute() }
        tools.addView(muteButton)
        tools.addView(bottomTool("T", "Субтитры") { openProcessing() })
        tools.addView(bottomTool("▣", "Формат") { showResolution() })
        tools.addView(bottomTool("⋯", "Ещё") { showMoreTools() })
        toolScroll.addView(tools)
        root.addView(toolScroll)
        return root
    }

    private fun setupPlayer(uri: Uri) {
        val exo = ExoPlayer.Builder(this).build()
        player = exo
        playerView.player = exo
        exo.setMediaItem(MediaItem.fromUri(uri))
        exo.prepare()
        exo.playWhenReady = false
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    durationMs = max(0L, exo.duration)
                    timeLabel.text = "${clock(0)}  /  ${clock(durationMs)}"
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playButton.text = if (isPlaying) "Ⅱ" else "▶"
            }
        })
    }

    private fun buildThumbnails(uri: Uri) {
        Thread {
            val retriever = MediaMetadataRetriever()
            val frames = mutableListOf<Bitmap>()
            try {
                retriever.setDataSource(this, uri)
                val d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                durationMs = d
                val count = 9
                for (i in 0 until count) {
                    val time = if (count <= 1) 0L else d * i / count
                    val frame = retriever.getFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    if (frame != null) frames.add(Bitmap.createScaledBitmap(frame, dp(72), dp(60), true))
                }
            } catch (_: Exception) {
            } finally { retriever.release() }
            runOnUiThread {
                frames.forEachIndexed { index, bitmap ->
                    val image = ImageView(this).apply {
                        setImageBitmap(bitmap)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setOnClickListener { if (durationMs > 0) seekTo(durationMs * index / max(1, frames.size - 1)) }
                    }
                    timeline.addView(image, LinearLayout.LayoutParams(dp(72), dp(60)).apply {
                        rightMargin = dp(2)
                    })
                }
                if (frames.isEmpty()) timeline.addView(TextView(this).apply {
                    text = "Не удалось создать миниатюры"; setTextColor(Color.LTGRAY); textSize = 12f
                })
            }
        }.start()
    }

    private fun togglePlayback() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
    }

    private fun seekTo(position: Long) {
        player?.seekTo(position.coerceIn(0L, max(0L, durationMs)))
    }

    private fun addSplit() {
        val pos = player?.currentPosition ?: return
        if (pos < 250 || pos > durationMs - 250) {
            Toast.makeText(this, "Поставь курсор внутри видео", Toast.LENGTH_SHORT).show()
            return
        }
        if (splitPoints.none { kotlin.math.abs(it - pos) < 250 }) splitPoints.add(pos)
        splitPoints.sort()
        splitInfo.text = "Разрезы: ${splitPoints.size}"
        Toast.makeText(this, "Точка разделения: ${clock(pos)}", Toast.LENGTH_SHORT).show()
    }

    private fun changeSpeed() {
        speedIndex = (speedIndex + 1) % speeds.size
        val speed = speeds[speedIndex]
        player?.playbackParameters = PlaybackParameters(speed)
        Toast.makeText(this, "Скорость предпросмотра: ${speed}x", Toast.LENGTH_SHORT).show()
    }

    private fun toggleMute() {
        muted = !muted
        player?.volume = if (muted) 0f else 1f
        muteButton.text = if (muted) "×\nБез звука" else "◖\nЗвук"
    }

    private fun showResolution() {
        val options = arrayOf("9:16 — вертикальное видео", "1:1 — квадрат", "16:9 — горизонтальное")
        android.app.AlertDialog.Builder(this).setTitle("Формат проекта")
            .setItems(options) { _, which ->
                val ratio = when (which) { 0 -> 9f / 16f; 1 -> 1f; else -> 16f / 9f }
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                playerView.setAspectRatioFrame(ratio)
                Toast.makeText(this, options[which], Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun showMoreTools() {
        android.app.AlertDialog.Builder(this).setTitle("Инструменты")
            .setItems(arrayOf("В начало", "В конец", "Очистить точки разделения", "Информация о видео")) { _, which ->
                when (which) {
                    0 -> seekTo(0)
                    1 -> seekTo(durationMs)
                    2 -> { splitPoints.clear(); splitInfo.text = "Разрезы: 0" }
                    3 -> Toast.makeText(this, "Длительность: ${clock(durationMs)}", Toast.LENGTH_SHORT).show()
                }
            }.show()
    }

    private fun openProcessing() {
        val uri = intent.getStringExtra(EXTRA_VIDEO_URI) ?: return
        startActivity(android.content.Intent(this, MainActivity::class.java)
            .putExtra(EXTRA_VIDEO_URI, uri))
    }

    private fun clock(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d", total / 60, total % 60)
    }

    private fun toolText(value: String, size: Float, primary: Boolean = false, action: () -> Unit) =
        TextView(this).apply {
            text = value; textSize = size; gravity = Gravity.CENTER
            setTextColor(if (primary) Color.BLACK else white)
            if (primary) background = rounded(accent, 10)
            setOnClickListener { action() }
        }

    private fun bottomTool(symbol: String, label: String, action: () -> Unit) =
        TextView(this).apply {
            text = "$symbol\n$label"; gravity = Gravity.CENTER; textSize = 11f
            setTextColor(white); setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { action() }
        }

    private fun trackLabel(value: String) = TextView(this).apply {
        text = value; gravity = Gravity.CENTER_VERTICAL; textSize = 12f
        setTextColor(Color.LTGRAY); background = rounded(panel, 8)
        setPadding(dp(10), 0, dp(10), 0)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        playerView.player = null
        player?.release()
        player = null
        super.onDestroy()
    }
}

private fun PlayerView.setAspectRatioFrame(@Suppress("UNUSED_PARAMETER") ratio: Float) {
    // The preview remains fitted inside the editor viewport; export ratio is selected in processing.
}
