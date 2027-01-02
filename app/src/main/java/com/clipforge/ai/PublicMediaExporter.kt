package com.clipforge.ai

import android.content.ContentValues
import android.content.Context
import android.webkit.MimeTypeMap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

class PublicMediaExporter(private val context: Context) {
    fun publishVideo(file: File): Uri {
        check(file.isFile && file.length() > 0L) { "Файл видео не создан: ${file.name}" }
        check(Build.VERSION.SDK_INT >= 29) {
            "Для сохранения в общую папку Movies/ClipForge требуется Android 10 или новее"
        }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "video/mp4"
        return copyToMediaStore(file, mime, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
    }

    fun publish(videos: List<File>, subtitles: List<File>): Pair<Int, Int> {
        check(Build.VERSION.SDK_INT >= 29) {
            "Для сохранения в общую папку Movies/ClipForge требуется Android 10 или новее"
        }
        var videoCount = 0
        var subtitleCount = 0
        videos.forEach { file ->
            check(file.isFile && file.length() > 0L) { "Файл видео не создан: ${file.name}" }
            copyToMediaStore(file, "video/mp4", MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            videoCount++
        }
        subtitles.forEach { file ->
            check(file.isFile) { "Файл субтитров не создан: ${file.name}" }
            copyToMediaStore(file, "application/x-subrip", MediaStore.Files.getContentUri("external"))
            subtitleCount++
        }
        return videoCount to subtitleCount
    }

    private fun copyToMediaStore(file: File, mime: String, collection: Uri): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/ClipForge")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(collection, values) ?: error("Не удалось создать файл в галерее")
        try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: error("Не удалось открыть файл для записи")
            val size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
            check(size > 0L) { "Проверка сохранённого файла не пройдена: ${file.name}" }
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, ready, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
