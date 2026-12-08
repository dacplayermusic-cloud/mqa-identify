package com.mqaidentify.app.data.decoder

import com.mqaidentify.app.domain.detector.MqaBitStreamDetector
import com.mqaidentify.app.domain.detector.SyncWordMatch
import com.mqaidentify.app.domain.model.FlacAudioInfo
import org.jflac.FLACDecoder
import org.jflac.PCMProcessor
import org.jflac.metadata.StreamInfo
import org.jflac.util.ByteData
import java.io.BufferedInputStream
import java.io.InputStream
import kotlin.math.max

/**
 * Bit-exakter reiner Java-FLAC-Decoder über jFLAC.
 * Decodiert maximal [maxSeconds] Sekunden (Standard: 4s) und bricht danach
 * bzw. unmittelbar nach einem Sync-Word-Treffer sofort ab.
 */
class JFlacPcmDecoder(
    private val maxSeconds: Int = 4
) {
    private class StopDecodeSignal : RuntimeException()

    data class DecodeAnalysisResult(
        val audioInfo: FlacAudioInfo?,
        val syncMatch: SyncWordMatch?
    )

    fun analyzeFirstSeconds(
        rawStream: InputStream,
        fallbackAudioInfo: FlacAudioInfo? = null
    ): DecodeAnalysisResult {
        val buffered = BufferedInputStream(rawStream, 64 * 1024)
        skipOptionalId3v2Header(buffered)

        val decoder = FLACDecoder(buffered)
        var resolvedInfo: FlacAudioInfo? = fallbackAudioInfo
        var detector: MqaBitStreamDetector? = null
        var maxStereoFrames = Long.MAX_VALUE
        var processedStereoFrames = 0L

        val processor = object : PCMProcessor {
            override fun processStreamInfo(streamInfo: StreamInfo) {
                val info = FlacAudioInfo(
                    sampleRateHz = streamInfo.sampleRate,
                    bitsPerSample = streamInfo.bitsPerSample,
                    channels = streamInfo.channels,
                    totalSamples = streamInfo.totalSamples
                )
                resolvedInfo = info

                if (info.channels < 2) {
                    throw StopDecodeSignal()
                }

                val safeRate = max(info.sampleRateHz, 44_100)
                maxStereoFrames = safeRate.toLong() * maxSeconds.toLong()
                detector = MqaBitStreamDetector(
                    bitsPerSample = info.bitsPerSample,
                    includeLow24BitPlanes = true
                )
            }

            override fun processPCM(pcm: ByteData) {
                val info = resolvedInfo ?: return
                val activeDetector = detector ?: return
                val validLen = pcm.len
                if (validLen <= 0) return

                val bytesPerSample = when (info.bitsPerSample) {
                    8 -> 1
                    16 -> 2
                    24 -> 3
                    32 -> 4
                    else -> throw StopDecodeSignal()
                }
                val frameStride = bytesPerSample * info.channels
                if (frameStride <= 0) return

                val framesInChunk = validLen / frameStride
                val remainingAllowed = (maxStereoFrames - processedStereoFrames).coerceAtLeast(0L)
                val usableFrames = minOf(framesInChunk.toLong(), remainingAllowed).toInt()
                val usableBytes = usableFrames * frameStride

                if (usableBytes > 0) {
                    val done = activeDetector.processLittleEndianPcmBytes(
                        bytes = pcm.data,
                        validLength = usableBytes,
                        channels = info.channels,
                        sampleBits = info.bitsPerSample
                    )
                    processedStereoFrames += usableFrames
                    if (done) {
                        throw StopDecodeSignal()
                    }
                }

                if (processedStereoFrames >= maxStereoFrames) {
                    throw StopDecodeSignal()
                }
            }
        }

        decoder.addPCMProcessor(processor)
        try {
            decoder.decode()
        } catch (_: StopDecodeSignal) {
            // Gewollter Früh-Abbruch nach Sync-Word-Treffer oder Ablauf von maxSeconds
        }

        return DecodeAnalysisResult(
            audioInfo = resolvedInfo,
            syncMatch = detector?.buildResult()
        )
    }

    private fun skipOptionalId3v2Header(stream: BufferedInputStream) {
        stream.mark(16)
        val probe = ByteArray(10)
        var read = 0
        while (read < 10) {
            val n = stream.read(probe, read, 10 - read)
            if (n <= 0) break
            read += n
        }
        if (read == 10 &&
            probe[0] == 'I'.code.toByte() &&
            probe[1] == 'D'.code.toByte() &&
            probe[2] == '3'.code.toByte()
        ) {
            val flags = probe[5].toInt() and 0xFF
            val size = ((probe[6].toInt() and 0x7F) shl 21) or
                ((probe[7].toInt() and 0x7F) shl 14) or
                ((probe[8].toInt() and 0x7F) shl 7) or
                (probe[9].toInt() and 0x7F)
            val footer = if ((flags and 0x10) != 0) 10L else 0L
            var remaining = size.toLong() + footer
            val scratch = ByteArray(4096)
            while (remaining > 0) {
                val skipped = stream.skip(remaining)
                if (skipped > 0) {
                    remaining -= skipped
                } else {
                    val chunk = stream.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                    if (chunk <= 0) break
                    remaining -= chunk
                }
            }
        } else {
            stream.reset()
        }
    }
}
