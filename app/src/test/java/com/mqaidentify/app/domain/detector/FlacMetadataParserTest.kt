package com.mqaidentify.app.domain.detector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class FlacMetadataParserTest {

    private fun buildSyntheticFlacHeader(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        comments: List<String>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.US_ASCII))

        // STREAMINFO Block (34 Bytes, nicht letzter Block)
        val streamInfo = ByteArray(34)
        val chMinus1 = channels - 1
        val bpsMinus1 = bitsPerSample - 1
        streamInfo[10] = ((sampleRate ushr 12) and 0xFF).toByte()
        streamInfo[11] = ((sampleRate ushr 4) and 0xFF).toByte()
        streamInfo[12] = (((sampleRate and 0x0F) shl 4) or
            ((chMinus1 and 0x07) shl 1) or
            ((bpsMinus1 ushr 4) and 0x01)).toByte()
        streamInfo[13] = ((bpsMinus1 and 0x0F) shl 4).toByte()

        writeBlockHeader(out, isLast = comments.isEmpty(), blockType = 0, length = streamInfo.size)
        out.write(streamInfo)

        if (comments.isNotEmpty()) {
            val vorbisPayload = ByteArrayOutputStream()
            val vendor = "reference libFLAC".toByteArray(StandardCharsets.UTF_8)
            writeLeInt(vorbisPayload, vendor.size)
            vorbisPayload.write(vendor)
            writeLeInt(vorbisPayload, comments.size)
            for (comment in comments) {
                val cBytes = comment.toByteArray(StandardCharsets.UTF_8)
                writeLeInt(vorbisPayload, cBytes.size)
                vorbisPayload.write(cBytes)
            }
            val vorbisBytes = vorbisPayload.toByteArray()
            writeBlockHeader(out, isLast = true, blockType = 4, length = vorbisBytes.size)
            out.write(vorbisBytes)
        }

        return out.toByteArray()
    }

    private fun writeBlockHeader(out: ByteArrayOutputStream, isLast: Boolean, blockType: Int, length: Int) {
        val b0 = (if (isLast) 0x80 else 0x00) or (blockType and 0x7F)
        out.write(b0)
        out.write((length ushr 16) and 0xFF)
        out.write((length ushr 8) and 0xFF)
        out.write(length and 0xFF)
    }

    private fun writeLeInt(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    @Test
    fun detectsMqaEncoderTagAndExtractsStreamInfo() {
        val flacBytes = buildSyntheticFlacHeader(
            sampleRate = 44_100,
            channels = 2,
            bitsPerSample = 24,
            comments = listOf("ARTIST=Test", "ENCODER=MQAEncode v1.1", "ORIGINALSAMPLERATE=96000")
        )
        val result = FlacMetadataParser.parse(ByteArrayInputStream(flacBytes))
        assertTrue(result.isValidFlac)
        assertTrue(result.hasMqaTag)
        assertNotNull(result.audioInfo)
        assertEquals(44_100, result.audioInfo!!.sampleRateHz)
        assertEquals(24, result.audioInfo!!.bitsPerSample)
        assertEquals(2, result.audioInfo!!.channels)
        assertEquals(96_000, result.originalSampleRateHz)
    }

    @Test
    fun detectsMqaEncoderKey() {
        val flacBytes = buildSyntheticFlacHeader(
            sampleRate = 48_000,
            channels = 2,
            bitsPerSample = 16,
            comments = listOf("MQAENCODER=MQAEncode v2.0")
        )
        val result = FlacMetadataParser.parse(ByteArrayInputStream(flacBytes))
        assertTrue(result.isValidFlac)
        assertTrue(result.hasMqaTag)
    }

    @Test
    fun ignoresStandardLibFlacEncoderTag() {
        val flacBytes = buildSyntheticFlacHeader(
            sampleRate = 96_000,
            channels = 2,
            bitsPerSample = 24,
            comments = listOf("ENCODER=reference libFLAC 1.4.3 20230623")
        )
        val result = FlacMetadataParser.parse(ByteArrayInputStream(flacBytes))
        assertTrue(result.isValidFlac)
        assertFalse(result.hasMqaTag)
        assertEquals("24-Bit / 96 kHz", result.audioInfo!!.formatSummary())
    }

    @Test
    fun rejectsInvalidFlacHeader() {
        val result = FlacMetadataParser.parse(ByteArrayInputStream("NOTFLAC".toByteArray()))
        assertFalse(result.isValidFlac)
        assertFalse(result.hasMqaTag)
    }
}
