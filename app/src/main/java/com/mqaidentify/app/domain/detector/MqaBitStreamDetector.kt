package com.mqaidentify.app.domain.detector

import com.mqaidentify.app.domain.model.MqaType

data class SyncWordMatch(
    val mqaType: MqaType,
    val bitPosition: Int,
    val originalSampleRateHz: Int? = null
)

/**
 * Stufe 2 (Deep Audio Sample Analysis):
 * Berechnet für Stereo-PCM-Samples (left xor right), verschiebt auf 32-Bit-Ausrichtung
 * und sucht über Bit-Positionen 16..23 (sowie optional 8..15 bei >=24-Bit) nach dem
 * 36-Bit MQA Sync-Word 0xbe0498c88.
 */
class MqaBitStreamDetector(
    private val bitsPerSample: Int,
    includeLow24BitPlanes: Boolean = true
) {
    companion object {
        const val MQA_SYNC_WORD: Long = 0xBE0498C88L
        private const val MASK_36_BIT: Long = 0xFFFFFFFFFL
        private const val PAYLOAD_BITS_NEEDED = 34
        val PRIMARY_BIT_POSITIONS: IntRange = 16..23
        val LOW_24_BIT_POSITIONS: IntRange = 8..15

        fun decodeOriginalSampleRate(orsfCode: Int): Int? {
            val base = if ((orsfCode and 1) != 0) 48_000 else 44_100
            val exp = ((orsfCode ushr 3) and 1) or
                (((orsfCode ushr 2) and 1) shl 1) or
                (((orsfCode ushr 1) and 1) shl 2)
            var multiplier = 1 shl exp
            if (multiplier > 16) multiplier *= 2 // DSD-Raten
            return base * multiplier
        }
    }

    private val bitPositions: IntArray = if (includeLow24BitPlanes && bitsPerSample >= 24) {
        (PRIMARY_BIT_POSITIONS.toList() + LOW_24_BIT_POSITIONS.toList()).toIntArray()
    } else {
        PRIMARY_BIT_POSITIONS.toList().toIntArray()
    }

    private val normalizeShift: Int = (32 - bitsPerSample).coerceIn(0, 24)
    private val shiftRegisters = LongArray(bitPositions.size)
    private var samplesSeen: Long = 0L

    private var matchedBitPosition: Int? = null
    private val capturedPayloadBits = IntArray(PAYLOAD_BITS_NEEDED)
    private var payloadIndex: Int = 0

    val isDone: Boolean
        get() = matchedBitPosition != null && payloadIndex >= PAYLOAD_BITS_NEEDED

    /**
     * Füttert ein einzelnes Stereo-Sample-Paar in den Detektor.
     * Gibt true zurück, sobald Sync-Word + Trailing-Header vollständig erfasst wurden.
     */
    fun processStereoSample(leftSample: Int, rightSample: Int): Boolean {
        if (isDone) return true

        val xorAligned = (leftSample xor rightSample) shl normalizeShift
        samplesSeen++

        val lockedPos = matchedBitPosition
        if (lockedPos != null) {
            val bit = (xorAligned ushr lockedPos) and 1
            capturedPayloadBits[payloadIndex++] = bit
            return isDone
        }

        for (idx in bitPositions.indices) {
            val pos = bitPositions[idx]
            val bit = ((xorAligned ushr pos) and 1).toLong()
            val updated = ((shiftRegisters[idx] shl 1) or bit) and MASK_36_BIT
            shiftRegisters[idx] = updated

            // Erst ab mindestens 36 Samples kann ein vollständiges Sync-Word anliegen
            if (samplesSeen >= 36L && updated == MQA_SYNC_WORD) {
                matchedBitPosition = pos
                payloadIndex = 0
                return false
            }
        }
        return false
    }

    /**
     * Füttert gepackte, interleaved 16- oder 24-Bit Little-Endian PCM-Bytes (Stereo oder Mehrkanal;
     * Kanal 0 = Links, Kanal 1 = Rechts).
     */
    fun processLittleEndianPcmBytes(
        bytes: ByteArray,
        validLength: Int,
        channels: Int,
        sampleBits: Int = bitsPerSample
    ): Boolean {
        if (channels < 2 || isDone) return isDone
        val bytesPerSample = when (sampleBits) {
            8 -> 1
            16 -> 2
            24 -> 3
            32 -> 4
            else -> return isDone
        }
        val frameStride = bytesPerSample * channels
        var offset = 0
        while (offset + frameStride <= validLength) {
            val left = readSignedSampleLE(bytes, offset, bytesPerSample)
            val right = readSignedSampleLE(bytes, offset + bytesPerSample, bytesPerSample)
            if (processStereoSample(left, right)) {
                return true
            }
            offset += frameStride
        }
        return isDone
    }

    fun buildResult(): SyncWordMatch? {
        val pos = matchedBitPosition ?: return null
        if (payloadIndex < PAYLOAD_BITS_NEEDED) {
            return SyncWordMatch(
                mqaType = MqaType.MQA,
                bitPosition = pos,
                originalSampleRateHz = null
            )
        }

        // Provenance: Samples 29..33 nach dem letzten Sync-Bit (Index 28..32, wie MQA_identifier)
        var provenance = 0
        for (m in 28 until 33) {
            provenance = provenance or (capturedPayloadBits[m] shl (32 - m))
        }
        val mqaType = if (provenance > 8) MqaType.MQA_STUDIO else MqaType.MQA

        // Original Sample Rate Flag (ORSF): Samples 3..7 nach dem letzten Sync-Bit (Index 2..6)
        var orsf = 0
        for (m in 2 until 7) {
            orsf = orsf or (capturedPayloadBits[m] shl (6 - m))
        }
        val originalRate = decodeOriginalSampleRate(orsf)

        return SyncWordMatch(
            mqaType = mqaType,
            bitPosition = pos,
            originalSampleRateHz = originalRate
        )
    }

    private fun readSignedSampleLE(bytes: ByteArray, offset: Int, bytesPerSample: Int): Int {
        return when (bytesPerSample) {
            1 -> bytes[offset].toInt()
            2 -> (bytes[offset].toInt() and 0xFF) or
                (bytes[offset + 1].toInt() shl 8)
            3 -> (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                (bytes[offset + 2].toInt() shl 16)
            4 -> (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                (bytes[offset + 3].toInt() shl 24)
            else -> 0
        }
    }
}
