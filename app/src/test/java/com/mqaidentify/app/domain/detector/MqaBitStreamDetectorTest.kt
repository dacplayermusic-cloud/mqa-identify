package com.mqaidentify.app.domain.detector

import com.mqaidentify.app.domain.model.MqaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class MqaBitStreamDetectorTest {

    private fun buildStreamWithEmbeddedSync(
        bitsPerSample: Int,
        normalizedBitPos: Int,
        provenance: Int = 3,
        orsfCode: Int = 0b0101 // Base 48kHz + Multiplier 4 -> 192kHz
    ): List<Pair<Int, Int>> {
        val localBit = normalizedBitPos - (32 - bitsPerSample)
        require(localBit in 0 until bitsPerSample) {
            "normalizedBitPos=$normalizedBitPos nicht gültig für $bitsPerSample-Bit"
        }

        val samples = mutableListOf<Pair<Int, Int>>()

        // 120 Vorlauf-Samples mit regulärem Audio-Signal (Common-Mode)
        for (i in 0 until 120) {
            val audio = (sin(i * 0.07) * 5_000).toInt()
            // MQA-Bit auf 0 halten -> left xor right an localBit = 0
            val cleared = audio and (1 shl localBit).inv()
            samples += cleared to cleared
        }

        // 36-Bit Sync-Word 0xbe0498c88 MSB-first einbetten
        for (bitIdx in 35 downTo 0) {
            val bit = ((MqaBitStreamDetector.MQA_SYNC_WORD ushr bitIdx) and 1L).toInt()
            val baseAudio = (sin((120 + (35 - bitIdx)) * 0.07) * 5_000).toInt()
            val left = baseAudio and (1 shl localBit).inv()
            val right = left xor (bit shl localBit)
            samples += left to right
        }

        // 34 Payload-Bits nach dem Sync-Word (ORSF bei Index 2..6, Provenance bei 28..32)
        val payload = IntArray(34)
        for (m in 2 until 7) {
            payload[m] = (orsfCode ushr (6 - m)) and 1
        }
        for (m in 28 until 33) {
            payload[m] = (provenance ushr (32 - m)) and 1
        }

        for (m in payload.indices) {
            val bit = payload[m]
            val baseAudio = (sin((200 + m) * 0.07) * 5_000).toInt()
            val left = baseAudio and (1 shl localBit).inv()
            val right = left xor (bit shl localBit)
            samples += left to right
        }

        return samples
    }

    @Test
    fun detectsSyncWordIn16BitAcrossBitPositions16To23() {
        for (pos in 16..23) {
            val detector = MqaBitStreamDetector(bitsPerSample = 16)
            val stream = buildStreamWithEmbeddedSync(
                bitsPerSample = 16,
                normalizedBitPos = pos,
                provenance = 4
            )
            for ((l, r) in stream) {
                detector.processStereoSample(l, r)
            }
            val result = detector.buildResult()
            assertNotNull("Sync-Word sollte in 16-Bit bei Bit-Position $pos erkannt werden", result)
            assertEquals(pos, result!!.bitPosition)
            assertEquals(MqaType.MQA, result.mqaType)
        }
    }

    @Test
    fun detectsSyncWordIn24BitAcrossBitPositions16To23() {
        for (pos in 16..23) {
            val detector = MqaBitStreamDetector(bitsPerSample = 24)
            val stream = buildStreamWithEmbeddedSync(
                bitsPerSample = 24,
                normalizedBitPos = pos,
                provenance = 4
            )
            for ((l, r) in stream) {
                detector.processStereoSample(l, r)
            }
            val result = detector.buildResult()
            assertNotNull("Sync-Word sollte in 24-Bit bei Bit-Position $pos erkannt werden", result)
            assertEquals(pos, result!!.bitPosition)
            assertEquals(MqaType.MQA, result.mqaType)
        }
    }

    @Test
    fun distinguishesMqaStudioFromStandardMqaViaProvenance() {
        val studioDetector = MqaBitStreamDetector(bitsPerSample = 24)
        val studioStream = buildStreamWithEmbeddedSync(
            bitsPerSample = 24,
            normalizedBitPos = 16,
            provenance = 12 // > 8 => MQA Studio
        )
        for ((l, r) in studioStream) {
            studioDetector.processStereoSample(l, r)
        }
        val studioResult = studioDetector.buildResult()
        assertNotNull(studioResult)
        assertEquals(MqaType.MQA_STUDIO, studioResult!!.mqaType)
        assertEquals(192_000, studioResult.originalSampleRateHz)
        assertTrue(studioDetector.isDone)
    }

    @Test
    fun detectsFromLittleEndian24BitPackedBytes() {
        val stream = buildStreamWithEmbeddedSync(
            bitsPerSample = 24,
            normalizedBitPos = 16,
            provenance = 10
        )
        val pcmBytes = ByteArray(stream.size * 2 * 3)
        var offset = 0
        for ((l, r) in stream) {
            pcmBytes[offset++] = (l and 0xFF).toByte()
            pcmBytes[offset++] = ((l ushr 8) and 0xFF).toByte()
            pcmBytes[offset++] = ((l ushr 16) and 0xFF).toByte()
            pcmBytes[offset++] = (r and 0xFF).toByte()
            pcmBytes[offset++] = ((r ushr 8) and 0xFF).toByte()
            pcmBytes[offset++] = ((r ushr 16) and 0xFF).toByte()
        }

        val detector = MqaBitStreamDetector(bitsPerSample = 24)
        val finished = detector.processLittleEndianPcmBytes(
            bytes = pcmBytes,
            validLength = pcmBytes.size,
            channels = 2,
            sampleBits = 24
        )
        assertTrue(finished)
        val result = detector.buildResult()
        assertNotNull(result)
        assertEquals(MqaType.MQA_STUDIO, result!!.mqaType)
        assertEquals(16, result.bitPosition)
    }

    @Test
    fun returnsNullForCleanNonMqaAudio() {
        val detector = MqaBitStreamDetector(bitsPerSample = 24)
        for (i in 0 until 20_000) {
            val left = (sin(i * 0.031) * 400_000).toInt()
            val right = (sin(i * 0.047 + 0.5) * 400_000).toInt()
            detector.processStereoSample(left, right)
        }
        assertNull(detector.buildResult())
    }
}
