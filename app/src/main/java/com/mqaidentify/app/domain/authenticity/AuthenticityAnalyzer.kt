package com.mqaidentify.app.domain.authenticity

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class AuthenticityVerdict(val displayName: String) {
    GENUINE("Echt wahrscheinlich"),
    SUSPICIOUS("Verdächtig"),
    FAKE("Unecht wahrscheinlich"),
    UNKNOWN("Nicht beurteilbar")
}

data class AuthenticityResult(
    val verdict: AuthenticityVerdict,
    /** Frequenz, ab der das Spektrum auf den Rauschboden fällt (Hz); null, wenn nicht bestimmbar. */
    val cutoffHz: Int?,
    /** Abfall in dB an der Kante (je größer, desto "künstlicher" der Schnitt). */
    val cliffDb: Int?,
    /** Tatsächlich genutzte Bittiefe (z. B. 16 bei einer 24-Bit-Datei mit leeren unteren Bits). */
    val effectiveBits: Int,
    val reasons: List<String>
)

/**
 * Sammelt Samples und bewertet, ob eine FLAC-Datei ein echter Lossless-Rip sein kann.
 * Reine Kotlin-Mathematik ohne Android-Abhängigkeiten (läuft auch am Mac).
 *
 * Erkannt werden: Lossy-Transcode (harter Tiefpass bei ca. 16/19/20 kHz), auf höhere
 * Abtastrate hochgerechnete Dateien, auf 24 Bit aufgeblähte 16-Bit-Dateien und Dual-Mono.
 * Das ist eine Heuristik, kein Beweis.
 */
class AuthenticityAnalyzer(
    private val sampleRateHz: Int,
    private val bitsPerSample: Int,
    private val channels: Int
) {
    private val fftSize = 4096
    private val half = fftSize / 2
    private val window = DoubleArray(fftSize) { 0.5 - 0.5 * cos(2.0 * PI * it / (fftSize - 1)) }
    private val windowGain = window.sum() / 2.0
    private val cosT = DoubleArray(half) { cos(2.0 * PI * it / fftSize) }
    private val sinT = DoubleArray(half) { -sin(2.0 * PI * it / fftSize) }

    private val frame = DoubleArray(fftSize)
    private var frameFill = 0
    private val powerSum = DoubleArray(half + 1)
    private var framesUsed = 0
    private var framesSkippedQuiet = 0

    private var orMask = 0L
    private var totalSampleFrames = 0L
    private var identicalChannelFrames = 0L
    private var peakAbs = 0L
    private val fullScale = (1L shl (bitsPerSample - 1)).toDouble()

    /** Mono-/Mitte-Samples (links, rechts) in Originalbittiefe, vorzeichenbehaftet. */
    fun addFrames(left: IntArray, right: IntArray?, count: Int) {
        for (i in 0 until count) {
            val l = left[i]
            val r = right?.get(i) ?: l
            orMask = orMask or l.toLong() or r.toLong()
            totalSampleFrames++
            if (right != null && l == r) identicalChannelFrames++
            val a = max(kotlin.math.abs(l.toLong()), kotlin.math.abs(r.toLong()))
            if (a > peakAbs) peakAbs = a
            frame[frameFill++] = (l + r) * 0.5 / fullScale
            if (frameFill == fftSize) {
                processFrame()
                frameFill = 0
            }
        }
    }

    private fun processFrame() {
        var energy = 0.0
        for (i in 0 until fftSize) energy += frame[i] * frame[i]
        val rmsDb = 10.0 * log10(energy / fftSize + 1e-20)
        if (rmsDb < -55.0) { framesSkippedQuiet++; return }   // Stille/Fade ignorieren
        val re = DoubleArray(fftSize) { frame[it] * window[it] }
        val im = DoubleArray(fftSize)
        fft(re, im)
        for (k in 0..half) powerSum[k] += (re[k] * re[k] + im[k] * im[k]) / (windowGain * windowGain)
        framesUsed++
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val t = re[i]; re[i] = re[j]; re[j] = t; val u = im[i]; im[i] = im[j]; im[j] = u }
        }
        var len = 2
        while (len <= n) {
            val step = n / len
            var i = 0
            while (i < n) {
                var k = 0
                for (m in 0 until len / 2) {
                    val wr = cosT[k]; val wi = sinT[k]
                    val a = i + m; val b = a + len / 2
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }

    fun evaluate(): AuthenticityResult {
        val reasons = mutableListOf<String>()
        val tz = if (orMask == 0L) bitsPerSample else java.lang.Long.numberOfTrailingZeros(orMask)
        val effectiveBits = (bitsPerSample - min(tz, bitsPerSample)).coerceAtLeast(1)

        if (framesUsed < 20 || totalSampleFrames == 0L) {
            return AuthenticityResult(AuthenticityVerdict.UNKNOWN, null, null, effectiveBits,
                listOf("Zu wenig hörbares Material für eine Spektrumanalyse"))
        }

        var fake = false
        var suspicious = false

        if (bitsPerSample > 16 && effectiveBits <= 16) {
            fake = true
            reasons += "${bitsPerSample}-Bit-Datei nutzt nur $effectiveBits Bit (aufgeblähter 16-Bit-Inhalt)"
        }
        if (channels >= 2 && identicalChannelFrames.toDouble() / totalSampleFrames > 0.999) {
            suspicious = true
            reasons += "Beide Kanäle identisch (Dual-Mono)"
        }

        // Mittleres Spektrum in dB (relativ zu Vollaussteuerung)
        val db = DoubleArray(half + 1) { 10.0 * log10(powerSum[it] / framesUsed + 1e-20) }
        val binHz = sampleRateHz.toDouble() / fftSize
        // 300-Hz-Glättung
        val w = max(1, (150.0 / binHz).toInt())
        val sm = DoubleArray(half + 1)
        for (k in 0..half) {
            var s = 0.0; var c = 0
            for (d in -w..w) { val q = k + d; if (q in 0..half) { s += db[q]; c++ } }
            sm[k] = s / c
        }
        fun at(hz: Double): Double = sm[min(half, (hz / binHz).toInt())]

        val nyq = sampleRateHz / 2.0
        val startHz = 8_000.0
        val floorRegion = (startHz / binHz).toInt()..half
        // Rauschboden = niedrigster Wert im oberen Spektrum
        // (Median der obersten 3 % des Spektrums; robust gegen einzelne Ausreißer)
        val topFrom = half - max(4, (half * 0.03).toInt())
        val floor = sm.copyOfRange(topFrom, half + 1).sorted().let { it[it.size / 2] }
        // Pegel der Musik im Mittelband als Referenz
        val ref = at(3_000.0)
        // Schwelle: 62 dB unter dem Mittenpegel, aber mindestens 10 dB über dem Rauschboden
        val threshold = max(floor + 10.0, ref - 62.0)
        if (ref - floor < 30.0) {
            return AuthenticityResult(
                if (fake) AuthenticityVerdict.FAKE else AuthenticityVerdict.UNKNOWN,
                null, null, effectiveBits,
                reasons + "Spektrum zu flach/leise für eine sichere Aussage"
            )
        }

        // Kante: höchste Frequenz, deren Pegel noch über dem Boden + margin liegt
        var edgeBin = floorRegion.first
        for (k in half downTo floorRegion.first) if (sm[k] > threshold) { edgeBin = k; break }
        val cutoff = edgeBin * binHz
        // Steilheit: Pegel 1 kHz unterhalb der Kante gegenüber 0,6 kHz oberhalb
        val below = at(max(startHz, cutoff - 1_000.0))
        val above = at(min(nyq - binHz, cutoff + 600.0))
        val cliff = below - above
        val relCut = cutoff / nyq

        val cutoffInt = cutoff.toInt()
        val cliffInt = cliff.toInt()
        val atNyquist = relCut > 0.965   // Spektrum reicht bis zur Nyquist-Grenze

        if (!atNyquist) {
            val sharp = cliff >= 20.0
            val brickwall = cliff >= 45.0
            if (sampleRateHz > 48_000 && cutoff in 20_500.0..27_500.0 && sharp) {
                fake = true
                reasons += "Hochgerechnet: Inhalt endet bei ${"%.1f".format(cutoff / 1000)} kHz (Quelle ca. 44,1/48 kHz) in einer ${sampleRateHz / 1000}-kHz-Datei"
            } else if (brickwall && cutoff < 19_500.0) {
                fake = true
                reasons += "Harter Tiefpass bei ${"%.1f".format(cutoff / 1000)} kHz (−${cliffInt} dB) – typisch für Lossy-Quelle (MP3/AAC)"
            } else if (brickwall && cutoff < 20_600.0) {
                suspicious = true
                reasons += "Tiefpass bei ${"%.1f".format(cutoff / 1000)} kHz (−${cliffInt} dB) – kann hochratiges MP3/AAC sein, aber auch ein alter Master"
            } else if (cutoff < 19_500.0) {
                suspicious = true
                reasons += "Spektrum endet früh bei ${"%.1f".format(cutoff / 1000)} kHz (flacher Abfall)"
            }
        }

        val verdict = when {
            fake -> AuthenticityVerdict.FAKE
            suspicious -> AuthenticityVerdict.SUSPICIOUS
            else -> AuthenticityVerdict.GENUINE
        }
        if (verdict == AuthenticityVerdict.GENUINE) {
            reasons += "Spektrum reicht bis ${"%.1f".format(cutoff / 1000)} kHz ohne künstlichen Schnitt"
        }
        return AuthenticityResult(verdict, cutoffInt, cliffInt, effectiveBits, reasons)
    }

    /** Hilfsfunktion für Tests/Anzeige: gemitteltes Spektrum in dB (Index = FFT-Bin). */
    fun spectrumDb(): DoubleArray =
        DoubleArray(half + 1) { 10.0 * log10(powerSum[it] / max(1, framesUsed) + 1e-20) }
}
