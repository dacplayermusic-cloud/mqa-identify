package com.mqaidentify.app.data.decoder

import com.mqaidentify.app.domain.authenticity.AuthenticityAnalyzer
import com.mqaidentify.app.domain.authenticity.AuthenticityResult
import org.jflac.FLACDecoder
import org.jflac.PCMProcessor
import org.jflac.metadata.StreamInfo
import org.jflac.util.ByteData
import java.io.BufferedInputStream
import java.io.InputStream

/**
 * Decodiert einen Ausschnitt (Standard: bis zu 25 s ab ca. Sekunde 10, bei kurzen Stücken ab Beginn)
 * und lässt ihn von [AuthenticityAnalyzer] bewerten.
 */
class JFlacAuthenticityDecoder(
    private val skipSeconds: Int = 10,
    private val maxSeconds: Int = 25
) {
    private class StopDecodeSignal : RuntimeException()

    fun analyze(rawStream: InputStream): AuthenticityResult? {
        val decoder = FLACDecoder(BufferedInputStream(rawStream, 64 * 1024))
        var analyzer: AuthenticityAnalyzer? = null
        var channels = 0
        var bits = 0
        var skipFrames = 0L
        var maxFrames = 0L
        var seenFrames = 0L
        var analyzedFrames = 0L

        val processor = object : PCMProcessor {
            override fun processStreamInfo(streamInfo: StreamInfo) {
                channels = streamInfo.channels
                bits = streamInfo.bitsPerSample
                if (bits != 16 && bits != 24) throw StopDecodeSignal()
                val rate = streamInfo.sampleRate
                maxFrames = rate.toLong() * maxSeconds
                val total = streamInfo.totalSamples
                skipFrames = if (total > 0) {
                    minOf(rate.toLong() * skipSeconds, maxOf(0L, total - maxFrames))
                } else {
                    0L
                }
                analyzer = AuthenticityAnalyzer(rate, bits, channels)
            }

            override fun processPCM(pcm: ByteData) {
                val active = analyzer ?: return
                val bytesPerSample = bits / 8
                val stride = bytesPerSample * channels
                val frames = pcm.len / stride
                if (frames <= 0) return

                var from = 0
                if (seenFrames < skipFrames) {
                    val toSkip = minOf(frames.toLong(), skipFrames - seenFrames).toInt()
                    seenFrames += toSkip
                    from = toSkip
                    if (from >= frames) return
                } else {
                    seenFrames += frames
                }
                val usable = minOf((frames - from).toLong(), maxFrames - analyzedFrames).toInt()
                if (usable <= 0) throw StopDecodeSignal()

                val left = IntArray(usable)
                val right = if (channels >= 2) IntArray(usable) else null
                val data = pcm.data
                for (i in 0 until usable) {
                    val base = (from + i) * stride
                    left[i] = readSample(data, base, bytesPerSample)
                    if (right != null) right[i] = readSample(data, base + bytesPerSample, bytesPerSample)
                }
                active.addFrames(left, right, usable)
                analyzedFrames += usable
                if (analyzedFrames >= maxFrames) throw StopDecodeSignal()
            }
        }

        decoder.addPCMProcessor(processor)
        try {
            decoder.decode()
        } catch (_: StopDecodeSignal) {
            // Gewollter Abbruch nach dem Analysefenster
        }
        return analyzer?.evaluate()
    }

    private fun readSample(data: ByteArray, offset: Int, bytesPerSample: Int): Int {
        return if (bytesPerSample == 2) {
            (data[offset].toInt() and 0xFF) or (data[offset + 1].toInt() shl 8)
        } else {
            (data[offset].toInt() and 0xFF) or
                ((data[offset + 1].toInt() and 0xFF) shl 8) or
                (data[offset + 2].toInt() shl 16)
        }
    }
}
