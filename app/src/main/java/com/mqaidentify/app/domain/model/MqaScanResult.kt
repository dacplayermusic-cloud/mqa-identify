package com.mqaidentify.app.domain.model

data class MqaScanResult(
    val uriString: String,
    val fileName: String,
    val folderPath: String,
    val sizeBytes: Long,
    val audioInfo: FlacAudioInfo,
    val mqaType: MqaType,
    val detectionMethod: DetectionMethod,
    val tagEvidence: String? = null,
    val detectedBitPosition: Int? = null,
    val originalSampleRateHz: Int? = null
)
