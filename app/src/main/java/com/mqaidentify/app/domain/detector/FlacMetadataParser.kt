package com.mqaidentify.app.domain.detector

import com.mqaidentify.app.domain.model.FlacAudioInfo
import java.io.EOFException
import java.io.InputStream
import java.nio.charset.StandardCharsets

data class FlacMetadataResult(
    val isValidFlac: Boolean,
    val audioInfo: FlacAudioInfo?,
    val hasMqaTag: Boolean,
    val tagEvidence: String? = null,
    val originalSampleRateHz: Int? = null
)

/**
 * Stufe 1 (Schnellcheck): Parst nativ FLAC STREAMINFO und VORBIS_COMMENT Blöcke,
 * um Audio-Basisdaten sowie MQA-Vorbis-Tags (ENCODER=MQA / MQAENCODER) zu erkennen.
 */
object FlacMetadataParser {

    private const val BLOCK_TYPE_STREAMINFO = 0
    private const val BLOCK_TYPE_VORBIS_COMMENT = 4
    private const val MAX_METADATA_BLOCK_BYTES = 16 * 1024 * 1024 // 16 MB Schutzlimit
    private const val MAX_VORBIS_COMMENTS = 10_000
    private const val MAX_COMMENT_LENGTH = 1024 * 1024

    fun parse(inputStream: InputStream): FlacMetadataResult {
        val header = ByteArray(4)
        if (!readExact(inputStream, header, 4)) {
            return FlacMetadataResult(isValidFlac = false, audioInfo = null, hasMqaTag = false)
        }

        // Manche FLAC-Dateien besitzen einen vorangestellten ID3v2-Header
        if (header[0] == 'I'.code.toByte() &&
            header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()
        ) {
            val id3Rest = ByteArray(6)
            if (!readExact(inputStream, id3Rest, 6)) {
                return FlacMetadataResult(isValidFlac = false, audioInfo = null, hasMqaTag = false)
            }
            val flags = id3Rest[1].toInt() and 0xFF
            val size = ((id3Rest[2].toInt() and 0x7F) shl 21) or
                ((id3Rest[3].toInt() and 0x7F) shl 14) or
                ((id3Rest[4].toInt() and 0x7F) shl 7) or
                (id3Rest[5].toInt() and 0x7F)
            val footerBytes = if ((flags and 0x10) != 0) 10L else 0L
            if (!skipExact(inputStream, size.toLong() + footerBytes)) {
                return FlacMetadataResult(isValidFlac = false, audioInfo = null, hasMqaTag = false)
            }
            if (!readExact(inputStream, header, 4)) {
                return FlacMetadataResult(isValidFlac = false, audioInfo = null, hasMqaTag = false)
            }
        }

        if (header[0] != 'f'.code.toByte() ||
            header[1] != 'L'.code.toByte() ||
            header[2] != 'a'.code.toByte() ||
            header[3] != 'C'.code.toByte()
        ) {
            return FlacMetadataResult(isValidFlac = false, audioInfo = null, hasMqaTag = false)
        }

        var audioInfo: FlacAudioInfo? = null
        var hasMqaTag = false
        val evidenceParts = mutableListOf<String>()
        var originalSampleRateHz: Int? = null

        val blockHeader = ByteArray(4)
        while (readExact(inputStream, blockHeader, 4)) {
            val firstByte = blockHeader[0].toInt() and 0xFF
            val isLastBlock = (firstByte and 0x80) != 0
            val blockType = firstByte and 0x7F
            val blockLength = ((blockHeader[1].toInt() and 0xFF) shl 16) or
                ((blockHeader[2].toInt() and 0xFF) shl 8) or
                (blockHeader[3].toInt() and 0xFF)

            if (blockLength > MAX_METADATA_BLOCK_BYTES) {
                break
            }

            when (blockType) {
                BLOCK_TYPE_STREAMINFO -> {
                    if (blockLength >= 18) {
                        val payload = ByteArray(blockLength)
                        if (!readExact(inputStream, payload, blockLength)) break
                        audioInfo = parseStreamInfo(payload)
                    } else {
                        if (!skipExact(inputStream, blockLength.toLong())) break
                    }
                }

                BLOCK_TYPE_VORBIS_COMMENT -> {
                    val payload = ByteArray(blockLength)
                    if (!readExact(inputStream, payload, blockLength)) break
                    val vorbisResult = parseVorbisComment(payload)
                    if (vorbisResult.hasMqaTag) {
                        hasMqaTag = true
                        vorbisResult.evidence?.let { evidenceParts += it }
                    }
                    if (vorbisResult.originalSampleRateHz != null) {
                        originalSampleRateHz = vorbisResult.originalSampleRateHz
                    }
                }

                else -> {
                    if (!skipExact(inputStream, blockLength.toLong())) break
                }
            }

            if (isLastBlock) break
        }

        return FlacMetadataResult(
            isValidFlac = true,
            audioInfo = audioInfo,
            hasMqaTag = hasMqaTag,
            tagEvidence = evidenceParts.takeIf { it.isNotEmpty() }?.joinToString("; "),
            originalSampleRateHz = originalSampleRateHz
        )
    }

    private fun parseStreamInfo(data: ByteArray): FlacAudioInfo {
        // Bytes 10..17 enthalten: 20 Bit SampleRate | 3 Bit (Channels-1) | 5 Bit (BPS-1) | 36 Bit TotalSamples
        val b10 = data[10].toInt() and 0xFF
        val b11 = data[11].toInt() and 0xFF
        val b12 = data[12].toInt() and 0xFF
        val b13 = data[13].toInt() and 0xFF

        val sampleRate = (b10 shl 12) or (b11 shl 4) or ((b12 and 0xF0) ushr 4)
        val channels = ((b12 and 0x0E) ushr 1) + 1
        val bitsPerSample = (((b12 and 0x01) shl 4) or ((b13 and 0xF0) ushr 4)) + 1

        val totalSamples = ((data[13].toLong() and 0x0FL) shl 32) or
            ((data[14].toLong() and 0xFFL) shl 24) or
            ((data[15].toLong() and 0xFFL) shl 16) or
            ((data[16].toLong() and 0xFFL) shl 8) or
            (data[17].toLong() and 0xFFL)

        return FlacAudioInfo(
            sampleRateHz = sampleRate,
            bitsPerSample = bitsPerSample,
            channels = channels,
            totalSamples = totalSamples
        )
    }

    private data class VorbisParseResult(
        val hasMqaTag: Boolean,
        val evidence: String?,
        val originalSampleRateHz: Int?
    )

    private fun parseVorbisComment(data: ByteArray): VorbisParseResult {
        var offset = 0
        if (data.size < 8) return VorbisParseResult(false, null, null)

        val vendorLen = readLittleEndianInt(data, offset)
        offset += 4
        if (vendorLen < 0 || vendorLen > data.size - offset) {
            return VorbisParseResult(false, null, null)
        }
        offset += vendorLen

        if (offset + 4 > data.size) {
            return VorbisParseResult(false, null, null)
        }
        val rawCommentCount = readLittleEndianInt(data, offset)
        offset += 4
        if (rawCommentCount < 0) return VorbisParseResult(false, null, null)
        val commentCount = minOf(rawCommentCount, MAX_VORBIS_COMMENTS)

        var hasMqaTag = false
        val matches = mutableListOf<String>()
        var originalSampleRateHz: Int? = null

        for (i in 0 until commentCount) {
            if (offset + 4 > data.size) break
            val commentLen = readLittleEndianInt(data, offset)
            offset += 4
            if (commentLen < 0 || commentLen > MAX_COMMENT_LENGTH || offset + commentLen > data.size) {
                break
            }
            val comment = String(data, offset, commentLen, StandardCharsets.UTF_8)
            offset += commentLen

            val sepIdx = comment.indexOf('=')
            if (sepIdx <= 0) continue

            val key = comment.substring(0, sepIdx).trim().uppercase()
            val value = comment.substring(sepIdx + 1).trim()

            when (key) {
                "ENCODER" -> {
                    if (value.contains("MQA", ignoreCase = true)) {
                        hasMqaTag = true
                        matches += "ENCODER=$value"
                    }
                }
                "MQAENCODER" -> {
                    hasMqaTag = true
                    matches += "MQAENCODER=$value"
                }
                "ORIGINALSAMPLERATE" -> {
                    originalSampleRateHz = parseSampleRateTag(value)
                }
            }
        }

        return VorbisParseResult(
            hasMqaTag = hasMqaTag,
            evidence = matches.takeIf { it.isNotEmpty() }?.joinToString(", "),
            originalSampleRateHz = originalSampleRateHz
        )
    }

    private fun parseSampleRateTag(raw: String): Int? {
        val digits = raw.trim().takeWhile { it.isDigit() }
        return digits.toIntOrNull()?.takeIf { it in 44100..768000 }
    }

    private fun readLittleEndianInt(data: ByteArray, offset: Int): Int {
        return (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun readExact(inputStream: InputStream, buffer: ByteArray, length: Int): Boolean {
        var totalRead = 0
        while (totalRead < length) {
            val read = try {
                inputStream.read(buffer, totalRead, length - totalRead)
            } catch (_: EOFException) {
                return false
            }
            if (read <= 0) return false
            totalRead += read
        }
        return true
    }

    private fun skipExact(inputStream: InputStream, bytesToSkip: Long): Boolean {
        var remaining = bytesToSkip
        val scratch = ByteArray(4096)
        while (remaining > 0) {
            val skipped = inputStream.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                val toRead = minOf(remaining, scratch.size.toLong()).toInt()
                val read = inputStream.read(scratch, 0, toRead)
                if (read <= 0) return false
                remaining -= read
            }
        }
        return true
    }
}
