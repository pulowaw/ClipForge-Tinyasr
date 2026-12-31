package com.clipforge.ai

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

class AudioDecoder(
    private val context: Context
) {
    companion object {
        private const val TARGET_RATE = 16000
        private const val OUTPUT_CHUNK = 8192
    }

    fun decode(
        uri: Uri,
        onAudio: (FloatArray) -> Unit
    ) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null

        try {
            extractor.setDataSource(context, uri, null)

            var audioTrack = -1
            var inputFormat: MediaFormat? = null

            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue

                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    inputFormat = format
                    break
                }
            }

            check(audioTrack >= 0 && inputFormat != null) {
                "В видео не найдена аудиодорожка"
            }

            extractor.selectTrack(audioTrack)

            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            var inputEnded = false
            var outputEnded = false

            var sampleRate = inputFormat.getInteger(
                MediaFormat.KEY_SAMPLE_RATE
            )
            var channels = inputFormat.getInteger(
                MediaFormat.KEY_CHANNEL_COUNT
            )
            var pcmEncoding = 2

            var phase = 0
            val output = FloatArray(OUTPUT_CHUNK)
            var outputCount = 0

            fun emit(value: Float) {
                output[outputCount++] = value.coerceIn(-1f, 1f)

                if (outputCount == output.size) {
                    onAudio(output.copyOf())
                    outputCount = 0
                }
            }

            while (!outputEnded) {
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(10000)

                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)!!
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)

                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(
                                inputIndex,
                                0,
                                sampleSize,
                                extractor.sampleTime,
                                0
                            )
                            extractor.advance()
                        }
                    }
                }

                val info = MediaCodec.BufferInfo()
                val outputIndex = decoder.dequeueOutputBuffer(info, 10000)

                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val format = decoder.outputFormat
                        sampleRate = format.getInteger(
                            MediaFormat.KEY_SAMPLE_RATE
                        )
                        channels = format.getInteger(
                            MediaFormat.KEY_CHANNEL_COUNT
                        )
                        pcmEncoding = if (
                            format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            2
                        }
                    }

                    outputIndex >= 0 -> {
                        val buffer = decoder.getOutputBuffer(outputIndex)

                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            buffer.order(ByteOrder.LITTLE_ENDIAN)

                            val bytesPerSample = when (pcmEncoding) {
                                4 -> 4
                                2 -> 2
                                else -> error("Неподдерживаемый формат PCM: $pcmEncoding")
                            }

                            val frameSize = bytesPerSample * channels
                            val frames = info.size / frameSize

                            repeat(frames) {
                                var mono = 0f

                                repeat(channels) {
                                    val sample = if (pcmEncoding == 4) {
                                        buffer.float
                                    } else {
                                        buffer.short / 32768f
                                    }
                                    mono += sample
                                }

                                mono /= channels

                                phase += TARGET_RATE

                                if (phase >= sampleRate) {
                                    phase -= sampleRate
                                    emit(mono)
                                }
                            }
                        }

                        outputEnded =
                            (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                        decoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }

            if (outputCount > 0) {
                onAudio(output.copyOf(outputCount))
            }

        } finally {
            try {
                decoder?.stop()
            } catch (_: Exception) {
            }

            decoder?.release()
            extractor.release()
        }
    }
}
