package com.clipforge.ai

import android.content.Context
import android.media.MediaMetadataRetriever
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@UnstableApi
class VideoSplitter(private val context: Context) {

    suspend fun split(
        uri: Uri,
        segmentSeconds: Int,
        subtitlesJson: String? = null,
        subtitleStyle: SubtitleStyle = SubtitleStyle(),
        partsCount: Int? = null,
        aspectRatio: Float? = null,
        blurBackground: Boolean = false,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): List<File> = withContext(Dispatchers.IO) {

        require(segmentSeconds > 0) {
            "Длительность должна быть больше нуля"
        }

        val retriever = MediaMetadataRetriever()
        val durationMs: Long

        try {
            retriever.setDataSource(context, uri)
            durationMs = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: error("Не удалось определить длительность видео")
        } finally {
            retriever.release()
        }

        require(durationMs > 0) { "Видео пустое" }

        require(partsCount == null || partsCount in 1..500) {
            "Количество частей должно быть от 1 до 500"
        }
        val count = partsCount ?: ((durationMs + segmentSeconds * 1000L - 1) /
            (segmentSeconds * 1000L)).toInt()
        val segmentMs = if (partsCount != null) {
            (durationMs + partsCount - 1) / partsCount
        } else segmentSeconds * 1000L

        val outputDir = File(
            context.getExternalFilesDir("Movies") ?: context.filesDir,
            "ClipForge"
        )
        check(outputDir.mkdirs() || outputDir.isDirectory) {
            "Не удалось создать папку для видео"
        }

        val batch = System.currentTimeMillis()
        val files = mutableListOf<File>()

        for (index in 0 until count) {
            val startMs = if (partsCount != null) durationMs * index / partsCount else index * segmentMs
            val endMs = if (partsCount != null) durationMs * (index + 1) / partsCount
                else minOf(startMs + segmentMs, durationMs)

            val output = File(
                outputDir,
                "clip_${batch}_${(index + 1).toString().padStart(3, '0')}.mp4"
            )

            exportSegment(
                uri,
                startMs,
                endMs,
                output,
                subtitlesJson,
                subtitleStyle,
                aspectRatio,
                blurBackground
            )
            check(output.isFile && output.length() > 0L) {
                "Экспорт фрагмента ${index + 1} завершился без корректного файла"
            }

            files.add(output)
            onProgress(index + 1, count)
        }

        files
    }


    suspend fun splitAtPoints(
        uri: Uri,
        cutPointsMs: List<Long>,
        subtitlesJson: String? = null,
        subtitleStyle: SubtitleStyle = SubtitleStyle(),
        aspectRatio: Float? = null,
        blurBackground: Boolean = false,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): List<File> = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        val durationMs = try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: error("Не удалось определить длительность видео")
        } finally {
            retriever.release()
        }
        require(durationMs > 0) { "Видео пустое" }
        val points = cutPointsMs.filter { it > 0 && it < durationMs }.distinct().sorted()
        val boundaries = listOf(0L) + points + listOf(durationMs)
        val outputDir = File(context.getExternalFilesDir("Movies") ?: context.filesDir, "ClipForge")
        check(outputDir.mkdirs() || outputDir.isDirectory) { "Не удалось создать папку для видео" }
        val batch = System.currentTimeMillis()
        val files = mutableListOf<File>()
        val total = boundaries.size - 1
        for (index in 0 until total) {
            val startMs = boundaries[index]
            val endMs = boundaries[index + 1]
            val output = File(outputDir, "clip_${batch}_${(index + 1).toString().padStart(3, '0')}.mp4")
            exportSegment(uri, startMs, endMs, output, subtitlesJson, subtitleStyle, aspectRatio, blurBackground)
            check(output.isFile && output.length() > 0L) {
                "Экспорт фрагмента ${index + 1} завершился без корректного файла"
            }
            files.add(output)
            onProgress(index + 1, total)
        }
        files
    }


    private fun applyBlurBackground(video: File, targetRatio: Float) {
        val retriever = MediaMetadataRetriever()
        val (sourceWidth, sourceHeight) = try {
            retriever.setDataSource(video.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                ?: error("Не удалось определить ширину видео")
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                ?: error("Не удалось определить высоту видео")
            width to height
        } finally { retriever.release() }
        val sourceRatio = sourceWidth.toFloat() / sourceHeight
        val canvasWidth: Int
        val canvasHeight: Int
        if (sourceRatio > targetRatio) {
            canvasWidth = ((sourceHeight * targetRatio).toInt().coerceAtLeast(2) / 2) * 2
            canvasHeight = (sourceHeight / 2) * 2
        } else {
            canvasWidth = (sourceWidth / 2) * 2
            canvasHeight = ((sourceWidth / targetRatio).toInt().coerceAtLeast(2) / 2) * 2
        }
        val temp = File(video.parentFile, video.nameWithoutExtension + "_blur.mp4")
        val filter = "[0:v]split=2[bg0][fg0];" +
            "[bg0]scale=${canvasWidth}:${canvasHeight}:force_original_aspect_ratio=increase," +
            "crop=${canvasWidth}:${canvasHeight},boxblur=28:12[bg];" +
            "[fg0]scale=${canvasWidth}:${canvasHeight}:force_original_aspect_ratio=decrease[fg];" +
            "[bg][fg]overlay=(W-w)/2:(H-h)/2,format=yuv420p[v]"
        fun quote(path: String) = "'" + path.replace("'", "'\\''") + "'"
        val command = "-y -i ${quote(video.absolutePath)} -filter_complex \"$filter\" " +
            "-map \"[v]\" -map '0:a?' -c:v libx264 -preset ultrafast -crf 20 " +
            "-c:a copy -movflags +faststart ${quote(temp.absolutePath)}"
        val session = FFmpegKit.execute(command)
        if (!ReturnCode.isSuccess(session.returnCode) || !temp.isFile || temp.length() == 0L) {
            temp.delete()
            error("Не удалось создать размытый фон: ${session.failStackTrace ?: session.allLogsAsString.takeLast(1200)}")
        }
        if (video.exists() && !video.delete()) {
            temp.delete()
            error("Не удалось заменить видео после обработки фона")
        }
        if (!temp.renameTo(video)) {
            temp.copyTo(video, overwrite = true)
            temp.delete()
        }
    }

    private suspend fun exportSegment(
        uri: Uri,
        startMs: Long,
        endMs: Long,
        output: File,
        subtitlesJson: String?,
        subtitleStyle: SubtitleStyle,
        aspectRatio: Float?,
        blurBackground: Boolean
    ) = withContext(Dispatchers.Main) {

        suspendCancellableCoroutine<Unit> { continuation ->

            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs)
                .setEndPositionMs(endMs)
                .build()

            val mediaItem = MediaItem.Builder()
                .setUri(uri)
                .setClippingConfiguration(clipping)
                .build()

            val effects = mutableListOf<androidx.media3.common.Effect>()

            if (aspectRatio != null && aspectRatio > 0f) {
                effects.add(
                    Presentation.createForAspectRatio(
                        aspectRatio,
                        if (blurBackground) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                        else Presentation.LAYOUT_SCALE_TO_FIT
                    )
                )
            }

            if (!subtitlesJson.isNullOrBlank()) {
                val overlay = SubtitleOverlay.fromJson(
                    subtitlesJson,
                    startMs,
                    endMs,
                    subtitleStyle
                )
                effects.add(OverlayEffect(listOf(overlay)))
            }

            val editedItem = EditedMediaItem.Builder(mediaItem)
                .setEffects(
                    Effects(
                        emptyList(),
                        effects
                    )
                )
                .build()

            val listener = object : Transformer.Listener {

                override fun onCompleted(
                    composition: Composition,
                    exportResult: ExportResult
                ) {
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            if (blurBackground && aspectRatio != null && aspectRatio > 0f) {
                                applyBlurBackground(output, aspectRatio)
                            }
                            withContext(Dispatchers.Main) {
                                if (continuation.isActive) continuation.resume(Unit)
                            }
                        } catch (e: Exception) {
                            output.delete()
                            withContext(Dispatchers.Main) {
                                if (continuation.isActive) continuation.resumeWithException(e)
                            }
                        }
                    }
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    output.delete()
                    if (continuation.isActive) {
                        continuation.resumeWithException(IllegalStateException("Media3 export failed: " + exportException.errorCodeName + " (" + exportException.errorCode + "): " + exportException.message, exportException))
                    }
                }
            }

            try {
                val transformer = Transformer.Builder(context)
                    // Some phone recordings contain long gaps between encoded frames.
                    // Keep the muxer watchdog enabled, but allow up to 2 minutes between samples.
                    .setMaxDelayBetweenMuxerSamplesMs(120_000L)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(listener)
                    .build()

                continuation.invokeOnCancellation {
                    transformer.cancel()
                    output.delete()
                }

                transformer.start(editedItem, output.absolutePath)

            } catch (e: Exception) {
                output.delete()
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }
        }
    }
}
