package com.clipforge.ai

import android.content.Context
import java.io.File

class NativeAsr(private val context: Context) {

    companion object {
        init {
            System.loadLibrary("clipforge_native")
        }
    }

    private external fun nativeLoad(asrPath: String, vadPath: String): String
    private external fun nativeCreateSession(language: String): Long
    private external fun nativePush(handle: Long, audio: FloatArray): String
    private external fun nativeFinishSession(handle: Long): String
    private external fun nativeDestroySession(handle: Long)
    private external fun nativeClose()

    private val modelDirectory = File(context.filesDir, "models")

    fun load() {
        modelDirectory.mkdirs()

        val asr = copyAsset(
            context, "models/en-ru-uk.tzf",
            File(modelDirectory, "en-ru-uk.tzf")
        )
        val vad = copyAsset(
            context, "models/silero_vad.onnx",
            File(modelDirectory, "silero_vad.onnx")
        )

        val result = nativeLoad(asr.absolutePath, vad.absolutePath)
        check(result == "OK") { "TinyASR loading failed: $result" }
    }

    fun createSession(language: String): Long {
        require(language in listOf("ru", "en", "uk"))
        return nativeCreateSession(language)
    }

    fun push(session: Long, audio16kMono: FloatArray): String {
        require(session != 0L)
        return nativePush(session, audio16kMono)
    }

    fun finishSession(session: Long): String {
        require(session != 0L)
        return nativeFinishSession(session)
    }

    fun destroySession(session: Long) {
        if (session != 0L) nativeDestroySession(session)
    }

    fun close() {
        nativeClose()
    }

    private fun copyAsset(
        context: Context,
        assetPath: String,
        destination: File
    ): File {
        if (!destination.exists() || destination.length() == 0L) {
            context.assets.open(assetPath).use { input ->
                destination.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
        return destination
    }
}
