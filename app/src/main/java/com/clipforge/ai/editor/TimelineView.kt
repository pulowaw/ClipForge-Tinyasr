package com.clipforge.ai.editor

import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.*
import android.widget.OverScroller
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

enum class SelectionType { NONE, VIDEO, AUDIO, SUBTITLE }

data class TimelineSelection(
    val type: SelectionType = SelectionType.NONE,
    val id: String? = null
)

class TimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onScrubStart()
        fun onScrub(timelineMs: Long)
        fun onScrubEnd(timelineMs: Long)
        fun onSelectionChanged(selection: TimelineSelection)
        fun onVideoClipTrimPreview(clipId: String, trimStartMs: Long, trimEndMs: Long, previewTimelineMs: Long)
        fun onVideoClipTrimCommitted(clipId: String, trimStartMs: Long, trimEndMs: Long)
        fun onSwapVideoClips(fromIndex: Int, toIndex: Int)
        fun onAudioClipChanged(clipId: String, timelineStartMs: Long, trimStartMs: Long, trimEndMs: Long, committed: Boolean)
        fun onSubtitleChanged(blockId: String, startMs: Long, endMs: Long, committed: Boolean)
        fun onSubtitleDoubleTap(blockId: String)
        fun onAddAudioClicked()
        fun onAddSubtitleClicked()
        fun onZoomChanged(zoomScale: Float)
    }

    var listener: Listener? = null
    private var thumbnailCache: ThumbnailCache? = null
    private var project: EditorProject = EditorProject()
    var selection: TimelineSelection = TimelineSelection()
        private set

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    // Colors (CapCut-inspired dark + lime)
    private val colorBg = Color.rgb(15, 17, 23)
    private val colorRulerBg = Color.rgb(20, 22, 30)
    private val colorTrackSlot = Color.rgb(24, 27, 36)
    private val colorLime = Color.rgb(184, 255, 46)
    private val colorLimeDark = Color.rgb(26, 36, 12)
    private val colorAudioBg = Color.rgb(24, 62, 68)
    private val colorAudioWave = Color.rgb(74, 222, 185)
    private val colorSubBg = Color.rgb(52, 42, 24)
    private val colorSubBorder = Color.rgb(245, 188, 66)
    private val colorTick = Color.rgb(112, 120, 140)
    private val colorMutedText = Color.rgb(142, 150, 170)

    // Layout metrics
    private val rulerHeight = dp(26f)
    private val trackGap = dp(8f)
    private val videoTop = rulerHeight + dp(8f)
    private val videoHeight = dp(60f)
    private val audioTop = videoTop + videoHeight + trackGap
    private val audioHeight = dp(36f)
    private val subTop = audioTop + audioHeight + trackGap
    private val subtitleLaneHeight = dp(34f)
    private val subtitleLaneGap = dp(3f)
    private val subHeight = subtitleLaneHeight * 4f + subtitleLaneGap * 3f
    private val handleWidth = dp(14f)
    private val handleHitSlop = dp(22f)
    private val cornerRadius = dp(7f)

    // Timeline scale & playhead state (playhead sits strictly at width / 2f)
    private val basePxPerSec = dp(56f)
    private val minPxPerSec = dp(14f)
    private val maxPxPerSec = dp(240f)
    private var pxPerSecond = basePxPerSec
    var playheadMs: Long = 0L
        private set

    // Touch / Drag state
    private enum class DragMode {
        NONE, SCROLL, TRIM_VIDEO_LEFT, TRIM_VIDEO_RIGHT, REORDER_VIDEO,
        MOVE_AUDIO, TRIM_AUDIO_LEFT, TRIM_AUDIO_RIGHT,
        MOVE_SUB, TRIM_SUB_LEFT, TRIM_SUB_RIGHT
    }

    private var dragMode = DragMode.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var activeId: String? = null
    private var activeVideoIndex = -1
    private var initialTrimStart = 0L
    private var initialTrimEnd = 0L
    private var initialTimelineStart = 0L
    private var initialSubStart = 0L
    private var initialSubEnd = 0L
    private var dragMoved = false
    private var trimTooltip: String? = null

    private var lastTapTime = 0L
    private var lastTapSubId: String? = null

    private val scroller = OverScroller(context)
    // Keeps the scrub session alive until inertial timeline scrolling has fully stopped.
    private var flingActive = false
    private var velocityTracker: VelocityTracker? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingLongPress: Runnable? = null

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            cancelLongPress()
            dragMode = DragMode.NONE
            scroller.forceFinished(true)
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            pxPerSecond = (pxPerSecond * detector.scaleFactor).coerceIn(minPxPerSec, maxPxPerSec)
            listener?.onZoomChanged(pxPerSecond / basePxPerSec)
            invalidate()
            return true
        }
    })

    // Reusable Paints & Geometry
    private val paintFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val paintBitmap = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(10.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val paintBoldText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = dp(10.5f)
        typeface = Typeface.DEFAULT_BOLD
    }
    private val rectTmp = RectF()
    private val clipPath = Path()
    private val handleGripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(18, 22, 12)
        strokeWidth = dp(1.6f)
        strokeCap = Paint.Cap.ROUND
    }

    fun attachThumbnailCache(cache: ThumbnailCache) {
        this.thumbnailCache = cache
    }

    fun setProject(newProject: EditorProject, keepSelection: Boolean = true) {
        project = newProject
        if (keepSelection && selection.id != null) {
            val exists = when (selection.type) {
                SelectionType.VIDEO -> project.videoClips.any { it.id == selection.id }
                SelectionType.AUDIO -> project.audioClips.any { it.id == selection.id }
                SelectionType.SUBTITLE -> project.subtitleBlocks.any { it.id == selection.id }
                SelectionType.NONE -> false
            }
            if (!exists) selection = TimelineSelection()
        } else if (!keepSelection) {
            selection = TimelineSelection()
        }
        playheadMs = playheadMs.coerceIn(0L, project.totalDurationMs)
        invalidate()
    }

    fun setSelection(newSelection: TimelineSelection) {
        selection = newSelection
        invalidate()
    }

    fun resetZoom() {
        pxPerSecond = basePxPerSec
        listener?.onZoomChanged(1f)
        invalidate()
    }

    fun setPlayheadMs(ms: Long, fromPlayback: Boolean = false) {
        if (fromPlayback && (dragMode != DragMode.NONE || !scroller.isFinished)) return
        val clamped = ms.coerceIn(0L, project.totalDurationMs)
        if (clamped != playheadMs) {
            playheadMs = clamped
            invalidate()
        }
    }

    private fun centerX(): Float = width / 2f
    private fun timeToX(ms: Long): Float = centerX() + ((ms - playheadMs) / 1000f) * pxPerSecond
    private fun xToTime(x: Float): Long = playheadMs + (((x - centerX()) / pxPerSecond) * 1000f).roundToLong()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = (subTop + subHeight + dp(12f)).toInt()
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val newMs = ((scroller.currX / pxPerSecond) * 1000f).roundToLong()
                .coerceIn(0L, project.totalDurationMs)
            playheadMs = newMs
            listener?.onScrub(playheadMs)
            postInvalidateOnAnimation()
        } else if (flingActive) {
            // ACTION_UP starts a fling but does not end scrubbing. Resume playback only
            // after the last inertial frame, otherwise EditorActivity stays isScrubbing=true.
            flingActive = false
            listener?.onScrubEnd(playheadMs)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(colorBg)
        drawRuler(canvas)
        drawVideoTrack(canvas)
        drawAudioTrack(canvas)
        drawSubtitleTrack(canvas)
        drawPlayhead(canvas)
        drawTrimTooltip(canvas)
    }

    private fun drawRuler(canvas: Canvas) {
        paintFill.color = colorRulerBg
        canvas.drawRect(0f, 0f, width.toFloat(), rulerHeight, paintFill)

        val stepMs = when {
            pxPerSecond >= dp(150f) -> 500L
            pxPerSecond >= dp(75f) -> 1000L
            pxPerSecond >= dp(35f) -> 2000L
            pxPerSecond >= dp(20f) -> 5000L
            else -> 10000L
        }
        val visibleStartMs = max(0L, xToTime(0f) - stepMs)
        val visibleEndMs = min(project.totalDurationMs + stepMs * 2, xToTime(width.toFloat()) + stepMs)
        val firstTick = (visibleStartMs / stepMs) * stepMs

        paintStroke.color = colorTick
        paintStroke.strokeWidth = dp(1f)
        paintText.color = colorMutedText
        paintText.textSize = dp(9.5f)

        var t = firstTick
        while (t <= visibleEndMs) {
            val x = timeToX(t)
            if (x >= -dp(30f) && x <= width + dp(30f)) {
                canvas.drawLine(x, rulerHeight - dp(6f), x, rulerHeight, paintStroke)
                val label = formatRulerTime(t, stepMs < 1000L)
                canvas.drawText(label, x + dp(3f), rulerHeight - dp(9f), paintText)
                val midX = timeToX(t + stepMs / 2L)
                canvas.drawLine(midX, rulerHeight - dp(3.5f), midX, rulerHeight, paintStroke)
            }
            t += stepMs
        }

        paintStroke.color = Color.rgb(34, 38, 50)
        canvas.drawLine(0f, rulerHeight, width.toFloat(), rulerHeight, paintStroke)
    }

    private fun drawVideoTrack(canvas: Canvas) {
        paintFill.color = colorTrackSlot
        canvas.drawRect(0f, videoTop, width.toFloat(), videoTop + videoHeight, paintFill)

        var accMs = 0L
        val tileW = (videoHeight * 0.78f).toInt().coerceAtLeast(1)
        val tileH = videoHeight.toInt().coerceAtLeast(1)

        project.videoClips.forEachIndexed { index, clip ->
            val durMs = clip.timelineDurationMs
            val left = timeToX(accMs)
            val right = timeToX(accMs + durMs)
            accMs += durMs

            if (right < -dp(20f) || left > width + dp(20f)) return@forEachIndexed

            val isSelected = selection.type == SelectionType.VIDEO && selection.id == clip.id
            val isReordering = dragMode == DragMode.REORDER_VIDEO && activeVideoIndex == index
            val yOffset = if (isReordering) -dp(4f) else 0f

            rectTmp.set(left + dp(1f), videoTop + yOffset, right - dp(1f), videoTop + videoHeight + yOffset)
            if (rectTmp.width() < dp(4f)) rectTmp.right = rectTmp.left + dp(4f)

            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(rectTmp, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.clipPath(clipPath)

            paintFill.color = Color.rgb(34, 38, 52)
            canvas.drawRect(rectTmp, paintFill)

            val drawStart = max(rectTmp.left, -tileW.toFloat())
            val drawEnd = min(rectTmp.right, width + tileW.toFloat())
            val clipPixelWidth = (right - left).coerceAtLeast(1f)
            var tx = rectTmp.left + (((drawStart - rectTmp.left) / tileW).toInt() * tileW)
            while (tx < drawEnd) {
                val frac = ((tx - left) / clipPixelWidth).coerceIn(0f, 1f)
                val sourceTime = clip.trimStartMs + (frac * clip.trimmedSourceDurationMs).toLong()
                val bmp = thumbnailCache?.getOrLoad(clip.uriString, sourceTime, tileW, tileH) {
                    postInvalidateOnAnimation()
                }
                if (bmp != null && !bmp.isRecycled) {
                    val dst = RectF(tx, rectTmp.top, tx + tileW + 1f, rectTmp.bottom)
                    canvas.drawBitmap(bmp, null, dst, paintBitmap)
                }
                tx += tileW
            }

            paintFill.color = Color.argb(120, 0, 0, 0)
            canvas.drawRect(rectTmp.left, rectTmp.bottom - dp(18f), rectTmp.right, rectTmp.bottom, paintFill)

            if (rectTmp.width() > dp(34f)) {
                val badge = buildString {
                    append(String.format(Locale.US, "%.1fс", durMs / 1000f))
                    if (abs(clip.speed - 1f) > 0.01f) append(String.format(Locale.US, " • %.2gx", clip.speed))
                    if (clip.muted || clip.volume <= 0.01f) append(" • 🔇")
                }
                paintText.color = Color.WHITE
                paintText.textSize = dp(9.5f)
                val textX = max(rectTmp.left + dp(6f), dp(6f))
                if (textX < rectTmp.right - dp(12f)) {
                    canvas.drawText(badge, textX, rectTmp.bottom - dp(5f), paintText)
                }
            }
            canvas.restore()

            if (isSelected || isReordering) {
                paintStroke.color = colorLime
                paintStroke.strokeWidth = dp(2.4f)
                canvas.drawRoundRect(rectTmp, cornerRadius, cornerRadius, paintStroke)
                if (!isReordering) {
                    drawTrimHandles(canvas, rectTmp, colorLime)
                }
            } else {
                paintStroke.color = Color.rgb(66, 72, 92)
                paintStroke.strokeWidth = dp(1f)
                canvas.drawRoundRect(rectTmp, cornerRadius, cornerRadius, paintStroke)
            }

            if (index < project.videoClips.lastIndex) {
                paintFill.color = Color.rgb(220, 226, 240)
                canvas.drawCircle(right, videoTop + videoHeight / 2f, dp(5.5f), paintFill)
                paintFill.color = Color.rgb(20, 22, 30)
                canvas.drawRect(right - dp(0.9f), videoTop + videoHeight / 2f - dp(3f), right + dp(0.9f), videoTop + videoHeight / 2f + dp(3f), paintFill)
            }
        }
    }

    private fun drawAudioTrack(canvas: Canvas) {
        paintFill.color = colorTrackSlot
        canvas.drawRect(0f, audioTop, width.toFloat(), audioTop + audioHeight, paintFill)

        if (project.audioClips.isEmpty()) {
            val left = max(dp(12f), timeToX(0L))
            val right = max(left + dp(145f), min(width - dp(12f), timeToX(project.videoTrackDurationMs)))
            rectTmp.set(left, audioTop + dp(3f), right, audioTop + audioHeight - dp(3f))
            paintFill.color = Color.rgb(28, 33, 44)
            canvas.drawRoundRect(rectTmp, dp(6f), dp(6f), paintFill)
            paintStroke.color = Color.rgb(50, 58, 76)
            paintStroke.strokeWidth = dp(1f)
            canvas.drawRoundRect(rectTmp, dp(6f), dp(6f), paintStroke)
            paintText.color = colorMutedText
            paintText.textSize = dp(11f)
            canvas.drawText("＋ Добавить аудио", rectTmp.left + dp(10f), rectTmp.centerY() + dp(4f), paintText)
            return
        }

        project.audioClips.forEach { audio ->
            val left = timeToX(audio.timelineStartMs)
            val right = timeToX(audio.timelineEndMs)
            if (right < -dp(20f) || left > width + dp(20f)) return@forEach

            val isSelected = selection.type == SelectionType.AUDIO && selection.id == audio.id
            rectTmp.set(left, audioTop + dp(2f), max(left + dp(16f), right), audioTop + audioHeight - dp(2f))

            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(rectTmp, dp(6f), dp(6f), Path.Direction.CW)
            canvas.clipPath(clipPath)

            paintFill.color = colorAudioBg
            canvas.drawRect(rectTmp, paintFill)

            paintFill.color = colorAudioWave
            val barStep = dp(4f)
            val baseY = rectTmp.bottom - dp(4f)
            var bx = max(rectTmp.left + dp(4f), 0f)
            val endBx = min(rectTmp.right - dp(4f), width.toFloat())
            while (bx < endBx) {
                val seed = ((bx - left).toInt() * 31 + audio.id.hashCode()) and 0x7FFFFFFF
                val norm = 0.25f + (seed % 100) / 140f
                val h = (rectTmp.height() * 0.48f) * norm
                canvas.drawRect(bx, baseY - h, bx + dp(2f), baseY, paintFill)
                bx += barStep
            }

            paintText.color = Color.WHITE
            paintText.textSize = dp(10f)
            val labelX = max(rectTmp.left + dp(8f), dp(8f))
            if (labelX < rectTmp.right - dp(10f)) {
                val label = if (audio.muted) "🔇 ${audio.title}" else "♫ ${audio.title}"
                canvas.drawText(label, labelX, rectTmp.top + dp(12f), paintText)
            }
            canvas.restore()

            if (isSelected) {
                paintStroke.color = colorLime
                paintStroke.strokeWidth = dp(2f)
                canvas.drawRoundRect(rectTmp, dp(6f), dp(6f), paintStroke)
                drawTrimHandles(canvas, rectTmp, colorLime)
            }
        }
    }

    private fun subtitleLane(block: SubtitleBlock): Int {
        val laneEnds = LongArray(4) { -1L }
        val ordered = project.subtitleBlocks.sortedBy { it.startMs }
        for (item in ordered) {
            var lane = laneEnds.indexOfFirst { it <= item.startMs }
            if (lane < 0) lane = 3
            laneEnds[lane] = item.endMs
            if (item.id == block.id) return lane
        }
        return 0
    }

    private fun drawSubtitleTrack(canvas: Canvas) {
        paintFill.color = colorTrackSlot
        canvas.drawRect(0f, subTop, width.toFloat(), subTop + subHeight, paintFill)
        if (project.subtitleBlocks.isEmpty()) {
            val left = max(dp(12f), timeToX(0L))
            val right = max(left + dp(165f), min(width - dp(12f), timeToX(project.videoTrackDurationMs)))
            rectTmp.set(left, subTop + dp(3f), right, subTop + subtitleLaneHeight - dp(3f))
            paintFill.color = Color.rgb(28, 33, 44)
            canvas.drawRoundRect(rectTmp, dp(6f), dp(6f), paintFill)
            paintStroke.color = Color.rgb(50, 58, 76)
            paintStroke.strokeWidth = dp(1f)
            canvas.drawRoundRect(rectTmp, dp(6f), dp(6f), paintStroke)
            paintText.color = colorMutedText
            paintText.textSize = dp(11f)
            canvas.drawText("＋ Добавить текст / субтитры", rectTmp.left + dp(10f), rectTmp.centerY() + dp(4f), paintText)
            return
        }
        project.subtitleBlocks.forEach { block ->
            val left = timeToX(block.startMs)
            val right = timeToX(block.endMs)
            if (right < -dp(20f) || left > width + dp(20f)) return@forEach
            val lane = subtitleLane(block)
            val laneTop = subTop + lane * (subtitleLaneHeight + subtitleLaneGap)
            val selected = selection.type == SelectionType.SUBTITLE && selection.id == block.id
            rectTmp.set(left, laneTop + dp(2f), max(left + dp(18f), right), laneTop + subtitleLaneHeight - dp(2f))
            canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(rectTmp, dp(6f), dp(6f), Path.Direction.CW)
            canvas.clipPath(clipPath)
            paintFill.color = if (selected) colorLimeDark else if (block.kind == "text") Color.rgb(35, 48, 65) else colorSubBg
            canvas.drawRect(rectTmp, paintFill)
            paintText.color = if (selected) colorLime else if (block.kind == "text") Color.rgb(190, 220, 255) else Color.rgb(255, 240, 200)
            paintText.textSize = dp(10.5f)
            val textX = max(rectTmp.left + dp(8f), dp(8f))
            if (textX < rectTmp.right - dp(10f)) {
                val prefix = if (block.kind == "text") "T" else "CC"
                canvas.drawText(prefix + "  " + block.text.replace("\n", " "), textX, rectTmp.centerY() + dp(3.5f), paintText)
            }
            canvas.restore()
            paintStroke.color = if (selected) colorLime else if (block.kind == "text") Color.rgb(94, 160, 230) else colorSubBorder
            paintStroke.strokeWidth = if (selected) dp(2f) else dp(1f)
            canvas.drawRoundRect(rectTmp, dp(6f), dp(6f), paintStroke)
            if (selected) drawTrimHandles(canvas, rectTmp, colorLime)
        }
    }

    private fun drawTrimHandles(canvas: Canvas, bounds: RectF, color: Int) {
        val hw = min(handleWidth, bounds.width() / 3f)
        paintFill.color = color
        val leftRect = RectF(bounds.left, bounds.top, bounds.left + hw, bounds.bottom)
        val rightRect = RectF(bounds.right - hw, bounds.top, bounds.right, bounds.bottom)
        canvas.drawRoundRect(leftRect, dp(4f), dp(4f), paintFill)
        canvas.drawRoundRect(rightRect, dp(4f), dp(4f), paintFill)

        val cy = bounds.centerY()
        val gripHalf = min(dp(8f), bounds.height() * 0.22f)
        canvas.drawLine(leftRect.centerX(), cy - gripHalf, leftRect.centerX(), cy + gripHalf, handleGripPaint)
        canvas.drawLine(rightRect.centerX(), cy - gripHalf, rightRect.centerX(), cy + gripHalf, handleGripPaint)
    }

    private fun drawPlayhead(canvas: Canvas) {
        val cx = centerX()
        paintStroke.color = Color.WHITE
        paintStroke.strokeWidth = dp(2f)
        canvas.drawLine(cx, dp(10f), cx, height.toFloat(), paintStroke)

        val cap = Path().apply {
            moveTo(cx - dp(6f), dp(2f))
            lineTo(cx + dp(6f), dp(2f))
            lineTo(cx + dp(6f), dp(10f))
            lineTo(cx, dp(16f))
            lineTo(cx - dp(6f), dp(10f))
            close()
        }
        paintFill.color = colorLime
        canvas.drawPath(cap, paintFill)
    }

    private fun drawTrimTooltip(canvas: Canvas) {
        val text = trimTooltip ?: return
        val textW = paintBoldText.measureText(text)
        val padH = dp(10f)
        val pillH = dp(22f)
        val cx = centerX()
        rectTmp.set(cx - textW / 2f - padH, dp(3f), cx + textW / 2f + padH, dp(3f) + pillH)
        paintFill.color = colorLime
        canvas.drawRoundRect(rectTmp, dp(11f), dp(11f), paintFill)
        canvas.drawText(text, rectTmp.left + padH, rectTmp.centerY() + dp(3.5f), paintBoldText)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                if (flingActive) {
                    scroller.forceFinished(true)
                    flingActive = false
                    listener?.onScrubEnd(playheadMs)
                }
                scroller.forceFinished(true)
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }

                downX = event.x
                downY = event.y
                lastX = event.x
                dragMoved = false
                trimTooltip = null
                dragMode = detectInitialDragMode(event.x, event.y)

                if (dragMode == DragMode.SCROLL) {
                    val hitIdx = hitVideoClipIndex(event.x, event.y)
                    if (hitIdx >= 0 && project.videoClips.size > 1) {
                        scheduleLongPressReorder(hitIdx)
                    }
                    listener?.onScrubStart()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.x - lastX
                val totalDx = event.x - downX
                if (!dragMoved && (abs(totalDx) > touchSlop || abs(event.y - downY) > touchSlop)) {
                    dragMoved = true
                    cancelLongPress()
                }

                when (dragMode) {
                    DragMode.SCROLL -> {
                        if (dragMoved) {
                            val deltaMs = (-dx / pxPerSecond * 1000f).roundToLong()
                            playheadMs = (playheadMs + deltaMs).coerceIn(0L, project.totalDurationMs)
                            listener?.onScrub(playheadMs)
                            invalidate()
                        }
                    }

                    DragMode.TRIM_VIDEO_LEFT, DragMode.TRIM_VIDEO_RIGHT -> {
                        if (dragMoved) handleVideoTrimMove(totalDx)
                    }

                    DragMode.REORDER_VIDEO -> {
                        handleVideoReorderMove(event.x)
                    }

                    DragMode.MOVE_AUDIO, DragMode.TRIM_AUDIO_LEFT, DragMode.TRIM_AUDIO_RIGHT -> {
                        if (dragMoved) handleAudioDragMove(totalDx, committed = false)
                    }

                    DragMode.MOVE_SUB, DragMode.TRIM_SUB_LEFT, DragMode.TRIM_SUB_RIGHT -> {
                        if (dragMoved) handleSubtitleDragMove(totalDx, committed = false)
                    }

                    DragMode.NONE -> Unit
                }

                lastX = event.x
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelLongPress()
                val totalDx = event.x - downX
                val wasDragMoved = dragMoved

                when (dragMode) {
                    DragMode.SCROLL -> {
                        if (!wasDragMoved && event.actionMasked == MotionEvent.ACTION_UP) {
                            handleSingleTap(event.x, event.y)
                        } else if (wasDragMoved && event.actionMasked == MotionEvent.ACTION_UP) {
                            velocityTracker?.computeCurrentVelocity(1000)
                            val vx = velocityTracker?.xVelocity ?: 0f
                            val currentPx = (playheadMs / 1000f * pxPerSecond).toInt()
                            val maxPx = (project.totalDurationMs / 1000f * pxPerSecond).toInt()
                            if (abs(vx) > dp(80f)) {
                                flingActive = true
                                scroller.fling(currentPx, 0, (-vx).toInt(), 0, 0, maxPx, 0, 0)
                                postInvalidateOnAnimation()
                            } else {
                                listener?.onScrubEnd(playheadMs)
                            }
                        } else {
                            listener?.onScrubEnd(playheadMs)
                        }
                    }

                    DragMode.TRIM_VIDEO_LEFT, DragMode.TRIM_VIDEO_RIGHT -> {
                        if (wasDragMoved) commitVideoTrim(totalDx)
                    }

                    DragMode.MOVE_AUDIO, DragMode.TRIM_AUDIO_LEFT, DragMode.TRIM_AUDIO_RIGHT -> {
                        if (wasDragMoved) handleAudioDragMove(totalDx, committed = true)
                    }

                    DragMode.MOVE_SUB, DragMode.TRIM_SUB_LEFT, DragMode.TRIM_SUB_RIGHT -> {
                        if (wasDragMoved) {
                            handleSubtitleDragMove(totalDx, committed = true)
                        } else if (event.actionMasked == MotionEvent.ACTION_UP && dragMode == DragMode.MOVE_SUB) {
                            handleSingleTap(event.x, event.y)
                        }
                    }

                    DragMode.REORDER_VIDEO, DragMode.NONE -> Unit
                }

                dragMode = DragMode.NONE
                activeVideoIndex = -1
                trimTooltip = null
                velocityTracker?.recycle()
                velocityTracker = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun detectInitialDragMode(x: Float, y: Float): DragMode {
        if (selection.type == SelectionType.VIDEO && y in (videoTop - dp(6f))..(videoTop + videoHeight + dp(6f))) {
            val idx = project.videoClips.indexOfFirst { it.id == selection.id }
            if (idx >= 0) {
                val clip = project.videoClips[idx]
                val startMs = project.videoClipStartMs(idx)
                val left = timeToX(startMs)
                val right = timeToX(startMs + clip.timelineDurationMs)
                if (abs(x - left) <= handleHitSlop) {
                    activeId = clip.id; activeVideoIndex = idx
                    initialTrimStart = clip.trimStartMs; initialTrimEnd = clip.trimEndMs
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    return DragMode.TRIM_VIDEO_LEFT
                }
                if (abs(x - right) <= handleHitSlop) {
                    activeId = clip.id; activeVideoIndex = idx
                    initialTrimStart = clip.trimStartMs; initialTrimEnd = clip.trimEndMs
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    return DragMode.TRIM_VIDEO_RIGHT
                }
            }
        }

        if (selection.type == SelectionType.AUDIO && y in audioTop..(audioTop + audioHeight)) {
            val audio = project.audioClips.firstOrNull { it.id == selection.id }
            if (audio != null) {
                val left = timeToX(audio.timelineStartMs)
                val right = timeToX(audio.timelineEndMs)
                activeId = audio.id
                initialTimelineStart = audio.timelineStartMs
                initialTrimStart = audio.trimStartMs
                initialTrimEnd = audio.trimEndMs
                if (abs(x - left) <= handleHitSlop) return DragMode.TRIM_AUDIO_LEFT
                if (abs(x - right) <= handleHitSlop) return DragMode.TRIM_AUDIO_RIGHT
                if (x in left..right) return DragMode.MOVE_AUDIO
            }
        }

        if (selection.type == SelectionType.SUBTITLE && y in subTop..(subTop + subHeight)) {
            val sub = project.subtitleBlocks.firstOrNull { it.id == selection.id }
            if (sub != null) {
                val lane = subtitleLane(sub)
                val laneTop = subTop + lane * (subtitleLaneHeight + subtitleLaneGap)
                if (y !in laneTop..(laneTop + subtitleLaneHeight)) return DragMode.SCROLL
                val left = timeToX(sub.startMs)
                val right = timeToX(sub.endMs)
                activeId = sub.id
                initialSubStart = sub.startMs
                initialSubEnd = sub.endMs
                if (abs(x - left) <= handleHitSlop) return DragMode.TRIM_SUB_LEFT
                if (abs(x - right) <= handleHitSlop) return DragMode.TRIM_SUB_RIGHT
                if (x in left..right) return DragMode.MOVE_SUB
            }
        }

        return DragMode.SCROLL
    }

    private fun handleVideoTrimMove(totalDx: Float) {
        val clip = project.videoClips.firstOrNull { it.id == activeId } ?: return
        val deltaTimelineMs = (totalDx / pxPerSecond * 1000f).roundToLong()
        val deltaSourceMs = (deltaTimelineMs * clip.speed).roundToLong()
        val minSourceMs = max(300L, (300L * clip.speed).roundToLong())

        var newStart = initialTrimStart
        var newEnd = initialTrimEnd
        if (dragMode == DragMode.TRIM_VIDEO_LEFT) {
            newStart = (initialTrimStart + deltaSourceMs).coerceIn(0L, initialTrimEnd - minSourceMs)
        } else {
            newEnd = (initialTrimEnd + deltaSourceMs).coerceIn(initialTrimStart + minSourceMs, clip.sourceDurationMs)
        }

        val durSec = ((newEnd - newStart) / clip.speed) / 1000f
        trimTooltip = if (dragMode == DragMode.TRIM_VIDEO_LEFT) {
            String.format(Locale.US, "Начало %s  •  %.1fс", formatShortTime(newStart), durSec)
        } else {
            String.format(Locale.US, "Конец %s  •  %.1fс", formatShortTime(newEnd), durSec)
        }

        val clipIdx = project.videoClips.indexOfFirst { it.id == clip.id }.coerceAtLeast(0)
        val previewMs = if (dragMode == DragMode.TRIM_VIDEO_LEFT) {
            project.videoClipStartMs(clipIdx)
        } else {
            project.videoClipStartMs(clipIdx) + ((newEnd - newStart) / clip.speed).toLong()
        }
        listener?.onVideoClipTrimPreview(clip.id, newStart, newEnd, previewMs)
        invalidate()
    }

    private fun commitVideoTrim(totalDx: Float) {
        val clip = project.videoClips.firstOrNull { it.id == activeId } ?: return
        val deltaTimelineMs = (totalDx / pxPerSecond * 1000f).roundToLong()
        val deltaSourceMs = (deltaTimelineMs * clip.speed).roundToLong()
        val minSourceMs = max(300L, (300L * clip.speed).roundToLong())

        val newStart = if (dragMode == DragMode.TRIM_VIDEO_LEFT) {
            (initialTrimStart + deltaSourceMs).coerceIn(0L, initialTrimEnd - minSourceMs)
        } else initialTrimStart
        val newEnd = if (dragMode == DragMode.TRIM_VIDEO_RIGHT) {
            (initialTrimEnd + deltaSourceMs).coerceIn(initialTrimStart + minSourceMs, clip.sourceDurationMs)
        } else initialTrimEnd

        if (newStart != initialTrimStart || newEnd != initialTrimEnd) {
            listener?.onVideoClipTrimCommitted(clip.id, newStart, newEnd)
        }
    }

    private fun handleVideoReorderMove(x: Float) {
        if (activeVideoIndex !in project.videoClips.indices) return
        val targetIndex = hitVideoClipIndex(x, videoTop + videoHeight / 2f)
        if (targetIndex >= 0 && targetIndex != activeVideoIndex) {
            listener?.onSwapVideoClips(activeVideoIndex, targetIndex)
            activeVideoIndex = targetIndex
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            invalidate()
        }
    }

    private fun handleAudioDragMove(totalDx: Float, committed: Boolean) {
        val id = activeId ?: return
        val audio = project.audioClips.firstOrNull { it.id == id } ?: return
        val deltaMs = (totalDx / pxPerSecond * 1000f).roundToLong()
        var newTimelineStart = initialTimelineStart
        var newTrimStart = initialTrimStart
        var newTrimEnd = initialTrimEnd

        when (dragMode) {
            DragMode.MOVE_AUDIO -> {
                newTimelineStart = (initialTimelineStart + deltaMs).coerceAtLeast(0L)
                trimTooltip = "Аудио: ${formatShortTime(newTimelineStart)}"
            }
            DragMode.TRIM_AUDIO_LEFT -> {
                val maxDelta = (initialTrimEnd - initialTrimStart - 300L).coerceAtLeast(0L)
                val minDelta = -min(initialTrimStart, initialTimelineStart)
                val clamped = deltaMs.coerceIn(minDelta, maxDelta)
                newTrimStart = initialTrimStart + clamped
                newTimelineStart = initialTimelineStart + clamped
                trimTooltip = String.format(Locale.US, "Аудио • %.1fс", (newTrimEnd - newTrimStart) / 1000f)
            }
            DragMode.TRIM_AUDIO_RIGHT -> {
                newTrimEnd = (initialTrimEnd + deltaMs).coerceIn(initialTrimStart + 300L, audio.sourceDurationMs)
                trimTooltip = String.format(Locale.US, "Аудио • %.1fс", (newTrimEnd - newTrimStart) / 1000f)
            }
            else -> return
        }
        listener?.onAudioClipChanged(id, newTimelineStart, newTrimStart, newTrimEnd, committed)
    }

    private fun handleSubtitleDragMove(totalDx: Float, committed: Boolean) {
        val id = activeId ?: return
        val deltaMs = (totalDx / pxPerSecond * 1000f).roundToLong()
        val duration = initialSubEnd - initialSubStart
        var newStart = initialSubStart
        var newEnd = initialSubEnd

        when (dragMode) {
            DragMode.MOVE_SUB -> {
                newStart = (initialSubStart + deltaMs).coerceAtLeast(0L)
                newEnd = newStart + duration
                trimTooltip = "${formatShortTime(newStart)} – ${formatShortTime(newEnd)}"
            }
            DragMode.TRIM_SUB_LEFT -> {
                newStart = (initialSubStart + deltaMs).coerceIn(0L, initialSubEnd - 300L)
                trimTooltip = String.format(Locale.US, "Титр • %.1fс", (newEnd - newStart) / 1000f)
            }
            DragMode.TRIM_SUB_RIGHT -> {
                newEnd = (initialSubEnd + deltaMs).coerceAtLeast(initialSubStart + 300L)
                trimTooltip = String.format(Locale.US, "Титр • %.1fс", (newEnd - newStart) / 1000f)
            }
            else -> return
        }
        listener?.onSubtitleChanged(id, newStart, newEnd, committed)
    }

    private fun handleSingleTap(x: Float, y: Float) {
        if (y in videoTop..(videoTop + videoHeight)) {
            val idx = hitVideoClipIndex(x, y)
            if (idx >= 0) {
                val clip = project.videoClips[idx]
                updateSelection(TimelineSelection(SelectionType.VIDEO, clip.id))
                return
            }
        }

        if (y in audioTop..(audioTop + audioHeight)) {
            if (project.audioClips.isEmpty()) {
                listener?.onAddAudioClicked()
                return
            }
            val hit = project.audioClips.firstOrNull { x in timeToX(it.timelineStartMs)..timeToX(it.timelineEndMs) }
            if (hit != null) {
                updateSelection(TimelineSelection(SelectionType.AUDIO, hit.id))
                return
            }
        }

        if (y in subTop..(subTop + subHeight)) {
            if (project.subtitleBlocks.isEmpty()) {
                listener?.onAddSubtitleClicked()
                return
            }
            val hit = project.subtitleBlocks.firstOrNull {
                val lane = subtitleLane(it)
                val laneTop = subTop + lane * (subtitleLaneHeight + subtitleLaneGap)
                y in laneTop..(laneTop + subtitleLaneHeight) && x in timeToX(it.startMs)..timeToX(it.endMs)
            }
            if (hit != null) {
                val now = System.currentTimeMillis()
                if (hit.id == lastTapSubId && now - lastTapTime < 350L) {
                    listener?.onSubtitleDoubleTap(hit.id)
                    lastTapSubId = null
                } else {
                    lastTapSubId = hit.id
                    lastTapTime = now
                    updateSelection(TimelineSelection(SelectionType.SUBTITLE, hit.id))
                }
                return
            }
        }

        updateSelection(TimelineSelection())
    }

    private fun updateSelection(newSelection: TimelineSelection) {
        if (selection != newSelection) {
            selection = newSelection
            listener?.onSelectionChanged(selection)
            invalidate()
        }
    }

    private fun hitVideoClipIndex(x: Float, y: Float): Int {
        if (y !in videoTop..(videoTop + videoHeight)) return -1
        var acc = 0L
        project.videoClips.forEachIndexed { idx, clip ->
            val left = timeToX(acc)
            val right = timeToX(acc + clip.timelineDurationMs)
            acc += clip.timelineDurationMs
            if (x in left..right) return idx
        }
        return -1
    }

    private fun scheduleLongPressReorder(clipIndex: Int) {
        cancelLongPress()
        val runnable = Runnable {
            if (dragMode == DragMode.SCROLL && !dragMoved && clipIndex in project.videoClips.indices) {
                dragMode = DragMode.REORDER_VIDEO
                activeVideoIndex = clipIndex
                val clip = project.videoClips[clipIndex]
                updateSelection(TimelineSelection(SelectionType.VIDEO, clip.id))
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                trimTooltip = "Перетащи для перестановки"
                invalidate()
            }
        }
        pendingLongPress = runnable
        mainHandler.postDelayed(runnable, 360L)
    }

    override fun cancelLongPress() {
        pendingLongPress?.let { mainHandler.removeCallbacks(it) }
        pendingLongPress = null
    }

    private fun formatRulerTime(ms: Long, showTenths: Boolean): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60
        val sec = totalSec % 60
        return if (showTenths) {
            val tenth = (ms % 1000L) / 100L
            String.format(Locale.US, "%02d:%02d.%d", min, sec, tenth)
        } else {
            String.format(Locale.US, "%02d:%02d", min, sec)
        }
    }

    private fun formatShortTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val tenth = (ms % 1000L) / 100L
        return String.format(Locale.US, "%02d:%02d.%d", totalSec / 60, totalSec % 60, tenth)
    }

    override fun onDetachedFromWindow() {
        cancelLongPress()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }
}