package com.mqaidentify.app.data.storage

import com.mqaidentify.app.domain.model.DetectionMethod
import com.mqaidentify.app.domain.model.FlacAudioInfo
import com.mqaidentify.app.domain.model.MqaScanResult
import com.mqaidentify.app.domain.model.MqaType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanCacheTest {

    private fun result(method: DetectionMethod) = MqaScanResult(
        uriString = "u",
        fileName = "a.flac",
        folderPath = "Musik",
        sizeBytes = 100L,
        audioInfo = FlacAudioInfo(sampleRateHz = 44_100, bitsPerSample = 24, channels = 2),
        mqaType = MqaType.MQA,
        detectionMethod = method
    )

    @Test
    fun unchangedFileIsReused() {
        val entry = CachedScan(100L, 5L, false, null)
        assertTrue(entry.isReusable(100L, 5L, false))
        assertTrue(entry.isReusable(100L, 5L, true))
    }

    @Test
    fun changedOrUnknownFileIsScannedAgain() {
        val entry = CachedScan(100L, 5L, false, null)
        assertFalse(entry.isReusable(101L, 5L, false))
        assertFalse(entry.isReusable(100L, 6L, false))
        assertFalse(CachedScan(100L, 0L, false, null).isReusable(100L, 0L, false))
    }

    @Test
    fun taggedResultDependsOnDeepVerifySetting() {
        val tagged = CachedScan(100L, 5L, false, result(DetectionMethod.TAG))
        assertTrue(tagged.isReusable(100L, 5L, false))
        assertFalse(tagged.isReusable(100L, 5L, true))
        val syncOnly = CachedScan(100L, 5L, false, result(DetectionMethod.SYNC_WORD))
        assertTrue(syncOnly.isReusable(100L, 5L, true))
    }
}
