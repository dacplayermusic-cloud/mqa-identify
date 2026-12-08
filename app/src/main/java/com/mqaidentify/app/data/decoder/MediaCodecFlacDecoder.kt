package com.mqaidentify.app.data.decoder

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import com.mqaidentify.app.domain.detector.MqaBitStreamDetector
import com.mqaidentify.app.domain.detector.SyncWordMatch
import com.mqaidentify.app.domain.model.FlacAudioInfo
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Fallback-Decoder über Androids MediaExtractor + MediaCodec für audio/flac,
 * falls jFLAC bei einer ungewöhnlichen FLAC-Datei scheitert.
 * Fordert nach Möglichkeit ENCODING_PCM_FLOAT an, um 24-Bit-Präzision zu erhalten.
 */
class MediaCodecFlacDecoder(
    private val maxSeconds: Int = 4
) {
    fun analyzeFirstSeconds(
        context: Context,
        uri: Uri,
        fallbackAudioInfo: FlacAudioInfo
    ): SyncWordMatch? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null

        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                extractor.setDataSource(pfd.fileDescriptor)
            } ?: return null

            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || trackFormat == null) return null

            extractor.selectTrack(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return null

            if (fallbackAudioInfo.bitsPerSample > 16 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                trackFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            val sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                fallbackAudioInfo.sampleRateHz
            }
            val channels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                fallbackAudioInfo.channels
            }
            if (channels < 2) return null

            val bits = fallbackAudioInfo.bitsPerSample.coerceIn(16, 24)
            val detector = MqaBitStreamDetector(bitsPerSample = bits)
            val maxFrames = max(sampleRate, 44_100).toLong() * maxSeconds.toLong()
            var processedFrames = 0L

            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            val bufferInfo = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false

            while (!sawOutputEos && processedFrames < maxFrames && !detector.isDone) {
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inputBuffer = codec.getInputBuffer(inIdx)
                        if (inputBuffer != null) {
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }

                    outIdx >= 0 -> {
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)

                            processedFrames += feedDecoderBuffer(
                                outBuf = outBuf,
                                pcmEncoding = pcmEncoding,
                                channels = channels,
                                targetBits = bits,
                                maxRemainingFrames = maxFrames - processedFrames,
                                detector = detector
                            )
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                }
            }

            detector.buildResult()
        } catch (_: Throwable) {
            null
        } finally {
            try {
                codec?.stop()
            } catch (_: Throwable) {
            }
            try {
                codec?.release()
            } catch (_: Throwable) {
            }
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun feedDecoderBuffer(
        outBuf: java.nio.ByteBuffer,
        pcmEncoding: Int,
        channels: Int,
        targetBits: Int,
        maxRemainingFrames: Long,
        detector: MqaBitStreamDetector
    ): Long {
        var fedFrames = 0L
        if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val floatBuf = outBuf.asFloatBuffer()
            val scale = if (targetBits >= 24) 8_388_608f else 32_768f
            val totalFrames = floatBuf.remaining() / channels
            val limit = minOf(totalFrames.toLong(), maxRemainingFrames).toInt()
            for (i in 0 until limit) {
                val base = i * channels
                val left = (floatBuf.get(base) * scale).roundToInt()
                val right = (floatBuf.get(base + 1) * scale).roundToInt()
                fedFrames++
                if (detector.processStereoSample(left, right)) break
            }
        } else {
            val shortBuf = outBuf.asShortBuffer()
            val totalFrames = shortBuf.remaining() / channels
            val limit = minOf(totalFrames.toLong(), maxRemainingFrames).toInt()
            for (i in 0 until limit) {
                val base = i * channels
                val left = shortBuf.get(base).toInt()
                val right = shortBuf.get(base + 1).toInt()
                fedFrames++
                if (detector.processStereoSample(left, right)) break
            }
        }
        return fedFrames
    }
}
