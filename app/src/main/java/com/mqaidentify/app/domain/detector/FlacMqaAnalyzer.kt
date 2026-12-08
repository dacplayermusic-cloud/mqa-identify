package com.mqaidentify.app.domain.detector

import android.content.Context
import android.net.Uri
import com.mqaidentify.app.data.decoder.JFlacPcmDecoder
import com.mqaidentify.app.data.decoder.MediaCodecFlacDecoder
import com.mqaidentify.app.domain.model.DetectionMethod
import com.mqaidentify.app.domain.model.FlacAudioInfo
import com.mqaidentify.app.domain.model.MqaScanResult
import com.mqaidentify.app.domain.model.MqaType

/**
 * Zweistufige MQA-Analyse für eine einzelne FLAC-Datei:
 * Stufe 1: Vorbis-Kommentar-Schnellcheck (ENCODER=MQA / MQAENCODER)
 * Stufe 2: Deep Audio Sample Analysis der ersten ~4 Sekunden PCM (Stereo-XOR + Sync-Word 0xbe0498c88)
 */
class FlacMqaAnalyzer(
    private val jFlacDecoder: JFlacPcmDecoder = JFlacPcmDecoder(maxSeconds = 4),
    private val mediaCodecDecoder: MediaCodecFlacDecoder = MediaCodecFlacDecoder(maxSeconds = 4)
) {
    fun analyze(
        context: Context,
        uri: Uri,
        fileName: String,
        folderPath: String,
        sizeBytes: Long,
        verifyTaggedWithDeepScan: Boolean = false
    ): MqaScanResult? {
        val resolver = context.contentResolver

        // Stufe 1: Schnellcheck auf STREAMINFO + VORBIS_COMMENT
        val metadata = resolver.openInputStream(uri)?.use { stream ->
            FlacMetadataParser.parse(stream)
        } ?: return null

        if (!metadata.isValidFlac) return null

        val baseAudioInfo = metadata.audioInfo ?: FlacAudioInfo(
            sampleRateHz = 44_100,
            bitsPerSample = 16,
            channels = 2
        )

        if (metadata.hasMqaTag && !verifyTaggedWithDeepScan) {
            return MqaScanResult(
                uriString = uri.toString(),
                fileName = fileName,
                folderPath = folderPath,
                sizeBytes = sizeBytes,
                audioInfo = baseAudioInfo,
                mqaType = MqaType.MQA,
                detectionMethod = DetectionMethod.TAG,
                tagEvidence = metadata.tagEvidence,
                originalSampleRateHz = metadata.originalSampleRateHz
            )
        }

        // Stufe 2: Deep Audio Sample Analysis (max. ~4 Sekunden decodieren)
        if (baseAudioInfo.channels < 2) {
            return if (metadata.hasMqaTag) {
                MqaScanResult(
                    uriString = uri.toString(),
                    fileName = fileName,
                    folderPath = folderPath,
                    sizeBytes = sizeBytes,
                    audioInfo = baseAudioInfo,
                    mqaType = MqaType.MQA,
                    detectionMethod = DetectionMethod.TAG,
                    tagEvidence = metadata.tagEvidence,
                    originalSampleRateHz = metadata.originalSampleRateHz
                )
            } else {
                null
            }
        }

        var resolvedInfo = baseAudioInfo
        var syncMatch: SyncWordMatch? = null

        try {
            resolver.openInputStream(uri)?.use { stream ->
                val jflacResult = jFlacDecoder.analyzeFirstSeconds(stream, baseAudioInfo)
                if (jflacResult.audioInfo != null) {
                    resolvedInfo = jflacResult.audioInfo
                }
                syncMatch = jflacResult.syncMatch
            }
        } catch (_: Throwable) {
            // Fallback auf MediaCodec weiter unten
        }

        if (syncMatch == null) {
            syncMatch = mediaCodecDecoder.analyzeFirstSeconds(context, uri, resolvedInfo)
        }

        val match = syncMatch
        return when {
            match != null && metadata.hasMqaTag -> MqaScanResult(
                uriString = uri.toString(),
                fileName = fileName,
                folderPath = folderPath,
                sizeBytes = sizeBytes,
                audioInfo = resolvedInfo,
                mqaType = match.mqaType,
                detectionMethod = DetectionMethod.TAG_AND_SYNC_WORD,
                tagEvidence = metadata.tagEvidence,
                detectedBitPosition = match.bitPosition,
                originalSampleRateHz = match.originalSampleRateHz ?: metadata.originalSampleRateHz
            )

            match != null -> MqaScanResult(
                uriString = uri.toString(),
                fileName = fileName,
                folderPath = folderPath,
                sizeBytes = sizeBytes,
                audioInfo = resolvedInfo,
                mqaType = match.mqaType,
                detectionMethod = DetectionMethod.SYNC_WORD,
                detectedBitPosition = match.bitPosition,
                originalSampleRateHz = match.originalSampleRateHz ?: metadata.originalSampleRateHz
            )

            metadata.hasMqaTag -> MqaScanResult(
                uriString = uri.toString(),
                fileName = fileName,
                folderPath = folderPath,
                sizeBytes = sizeBytes,
                audioInfo = resolvedInfo,
                mqaType = MqaType.MQA,
                detectionMethod = DetectionMethod.TAG,
                tagEvidence = metadata.tagEvidence,
                originalSampleRateHz = metadata.originalSampleRateHz
            )

            else -> null
        }
    }
}
