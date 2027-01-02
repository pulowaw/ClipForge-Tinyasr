package com.clipforge.ai.editor

import com.clipforge.ai.SubtitleStyle
import java.util.UUID
import kotlin.math.max

enum class AspectRatioPreset(val label: String, val ratio: Float?) {
    RATIO_9_16("9:16", 9f / 16f),
    RATIO_16_9("16:9", 16f / 9f),
    RATIO_1_1("1:1", 1f),
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_3_4("3:4", 3f / 4f),
    RATIO_21_9("21:9", 21f / 9f),
    ORIGINAL("Авто", null)
}

data class VideoClip(
    val id: String = UUID.randomUUID().toString(),
    val uriString: String,
    val displayName: String = "Клип",
    val sourceDurationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = sourceDurationMs,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val rotationDegrees: Int = 0,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val transformScale: Float = 1f,
    val transformOffsetX: Float = 0f,
    val transformOffsetY: Float = 0f
) {
    val trimmedSourceDurationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(100L)

    val timelineDurationMs: Long
        get() = (trimmedSourceDurationMs / speed.coerceIn(0.25f, 4f)).toLong().coerceAtLeast(100L)
}

data class AudioClip(
    val id: String = UUID.randomUUID().toString(),
    val uriString: String,
    val title: String = "Аудио",
    val sourceDurationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = sourceDurationMs,
    val timelineStartMs: Long = 0L,
    val volume: Float = 0.85f,
    val muted: Boolean = false,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val trackIndex: Int = 0
) {
    val durationMs: Long
        get() = (trimEndMs - trimStartMs).coerceAtLeast(200L)

    val timelineEndMs: Long
        get() = timelineStartMs + durationMs
}

data class SubtitleBlock(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val style: SubtitleStyle = SubtitleStyle(),
    val kind: String = "subtitle"
) {
    val durationMs: Long
        get() = (endMs - startMs).coerceAtLeast(200L)
}

data class ClipLocation(
    val index: Int,
    val clip: VideoClip,
    val clipTimelineStartMs: Long,
    val offsetInClipTimelineMs: Long,
    val offsetInTrimmedSourceMs: Long
)

data class EditorProject(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "Проект 01",
    val aspectRatio: AspectRatioPreset = AspectRatioPreset.RATIO_9_16,
    val videoClips: List<VideoClip> = emptyList(),
    val audioClips: List<AudioClip> = emptyList(),
    val subtitleBlocks: List<SubtitleBlock> = emptyList()
) {
    val videoTrackDurationMs: Long
        get() = videoClips.sumOf { it.timelineDurationMs }

    val totalDurationMs: Long
        get() {
            val videoMax = videoTrackDurationMs
            val audioMax = audioClips.maxOfOrNull { it.timelineEndMs } ?: 0L
            val subMax = subtitleBlocks.maxOfOrNull { it.endMs } ?: 0L
            return max(videoMax, max(audioMax, subMax))
        }

    fun videoClipStartMs(index: Int): Long {
        var acc = 0L
        for (i in 0 until index.coerceAtMost(videoClips.size)) {
            acc += videoClips[i].timelineDurationMs
        }
        return acc
    }

    fun findVideoClipAt(timelineMs: Long): ClipLocation? {
        if (videoClips.isEmpty()) return null
        val target = timelineMs.coerceAtLeast(0L)
        var acc = 0L
        for (i in videoClips.indices) {
            val clip = videoClips[i]
            val dur = clip.timelineDurationMs
            val isLast = i == videoClips.lastIndex
            if (target < acc + dur || isLast) {
                val offsetTimeline = (target - acc).coerceIn(0L, dur)
                val offsetSource = (offsetTimeline * clip.speed).toLong()
                    .coerceIn(0L, clip.trimmedSourceDurationMs)
                return ClipLocation(i, clip, acc, offsetTimeline, offsetSource)
            }
            acc += dur
        }
        return null
    }

    fun legacyCutPointsIfSingleSource(): LongArray {
        if (videoClips.size <= 1) return LongArray(0)
        val firstUri = videoClips.first().uriString
        if (videoClips.any { it.uriString != firstUri }) return LongArray(0)
        return videoClips.dropLast(1).map { it.trimEndMs }.distinct().sorted().toLongArray()
    }
}

class ProjectHistory(private val maxStates: Int = 40) {
    private val undoStack = ArrayDeque<EditorProject>()
    private val redoStack = ArrayDeque<EditorProject>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun pushSnapshot(beforeChange: EditorProject) {
        undoStack.addLast(beforeChange)
        if (undoStack.size > maxStates) undoStack.removeFirst()
        redoStack.clear()
    }

    fun undo(current: EditorProject): EditorProject? {
        if (undoStack.isEmpty()) return null
        redoStack.addLast(current)
        return undoStack.removeLast()
    }

    fun redo(current: EditorProject): EditorProject? {
        if (redoStack.isEmpty()) return null
        undoStack.addLast(current)
        return redoStack.removeLast()
    }
}