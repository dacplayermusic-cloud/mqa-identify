package com.mqaidentify.desktop

import com.mqaidentify.app.data.decoder.JFlacPcmDecoder
import com.mqaidentify.app.domain.detector.FlacMetadataParser
import com.mqaidentify.app.domain.model.DetectionMethod
import com.mqaidentify.app.domain.model.FlacAudioInfo
import com.mqaidentify.app.domain.model.MqaScanResult
import com.mqaidentify.app.domain.model.MqaType
import java.io.File

/** Desktop-Variante von FlacMqaAnalyzer: gleiche zwei Stufen, aber mit java.io.File und ohne MediaCodec-Fallback. */
class DesktopMqaAnalyzer(
    private val decoder: JFlacPcmDecoder = JFlacPcmDecoder(maxSeconds = 4)
) {
    fun analyze(file: File, rootFolder: File): MqaScanResult? {
        val metadata = file.inputStream().use { FlacMetadataParser.parse(it) }
        if (!metadata.isValidFlac) return null

        val baseInfo = metadata.audioInfo ?: FlacAudioInfo(44_100, 16, 2)
        val folderPath = file.parentFile?.relativeToOrSelf(rootFolder)?.path
            ?.takeIf { it.isNotEmpty() }?.let { rootFolder.name + File.separator + it } ?: rootFolder.name

        fun result(
            info: FlacAudioInfo,
            type: MqaType,
            method: DetectionMethod,
            bitPos: Int? = null,
            origRate: Int? = metadata.originalSampleRateHz
        ) = MqaScanResult(
            uriString = file.absolutePath,
            fileName = file.name,
            folderPath = folderPath,
            sizeBytes = file.length(),
            audioInfo = info,
            mqaType = type,
            detectionMethod = method,
            tagEvidence = if (metadata.hasMqaTag) metadata.tagEvidence else null,
            detectedBitPosition = bitPos,
            originalSampleRateHz = origRate
        )

        if (baseInfo.channels < 2) {
            return if (metadata.hasMqaTag) result(baseInfo, MqaType.MQA, DetectionMethod.TAG) else null
        }

        var info = baseInfo
        val match = try {
            file.inputStream().use { stream ->
                val r = decoder.analyzeFirstSeconds(stream, baseInfo)
                r.audioInfo?.let { info = it }
                r.syncMatch
            }
        } catch (_: Throwable) {
            null
        }

        return when {
            match != null && metadata.hasMqaTag -> result(
                info, match.mqaType, DetectionMethod.TAG_AND_SYNC_WORD,
                match.bitPosition, match.originalSampleRateHz ?: metadata.originalSampleRateHz
            )
            match != null -> result(
                info, match.mqaType, DetectionMethod.SYNC_WORD,
                match.bitPosition, match.originalSampleRateHz ?: metadata.originalSampleRateHz
            )
            metadata.hasMqaTag -> result(info, MqaType.MQA, DetectionMethod.TAG)
            else -> null
        }
    }
}

fun listFlacFiles(root: File): List<File> =
    root.walkTopDown()
        .onEnter { !it.name.startsWith(".") || it == root }
        .filter { it.isFile && !it.name.startsWith(".") && it.extension.equals("flac", ignoreCase = true) }
        .toList()
