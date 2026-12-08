package com.mqaidentify.app.domain.model

import java.util.Locale

data class FlacAudioInfo(
    val sampleRateHz: Int,
    val bitsPerSample: Int,
    val channels: Int,
    val totalSamples: Long = 0L
) {
    fun formatSummary(): String {
        val khz = sampleRateHz / 1000.0
        val rateText = if (sampleRateHz % 1000 == 0) {
            "${sampleRateHz / 1000} kHz"
        } else {
            String.format(Locale.US, "%.1f kHz", khz)
        }
        return "${bitsPerSample}-Bit / $rateText"
    }
}
