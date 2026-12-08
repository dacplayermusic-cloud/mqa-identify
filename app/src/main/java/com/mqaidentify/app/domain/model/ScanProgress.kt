package com.mqaidentify.app.domain.model

enum class ScanPhase {
    IDLE,
    DISCOVERING,
    SCANNING,
    COMPLETED,
    CANCELLED,
    ERROR
}

data class ScanProgress(
    val phase: ScanPhase = ScanPhase.IDLE,
    val totalFlacCount: Int = 0,
    val scannedFlacCount: Int = 0,
    val mqaFoundCount: Int = 0,
    val cachedCount: Int = 0,
    val currentFileName: String = "",
    val errorMessage: String? = null
) {
    val fraction: Float
        get() = if (totalFlacCount > 0) {
            (scannedFlacCount.toFloat() / totalFlacCount.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}
