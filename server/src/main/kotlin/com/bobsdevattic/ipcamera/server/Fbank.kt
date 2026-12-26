package com.bobsdevattic.ipcamera.server

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Turns sound into what the stronger model was trained on: how loud each of 80 pitches is, 100 times per second. It
 * follows the Kaldi toolkit, for 16,000 samples per second.
 */
object Fbank {
    const val BINS = 80
    private const val FRAME = 400
    private const val SHIFT = 160
    private const val SIZE = 512
    private const val LOWEST = 20.0
    private const val HIGHEST = 7_600.0
    private const val SMALLEST = 1.1920929e-7f

    private val window = FloatArray(FRAME) { (0.5 - 0.5 * cos(2 * PI * it / (FRAME - 1))).pow(0.85).toFloat() }
    private val cosines = FloatArray(SIZE / 2) { cos(2 * PI * it / SIZE).toFloat() }
    private val sines = FloatArray(SIZE / 2) { -sin(2 * PI * it / SIZE).toFloat() }

    /** For each pitch, the first frequency that counts and the weights from there on. */
    private val filters: List<Pair<Int, FloatArray>> = run {
        fun mel(frequency: Double) = 1127 * ln(1 + frequency / 700)
        val low = mel(LOWEST)
        val step = (mel(HIGHEST) - low) / (BINS + 1)
        List(BINS) { bin ->
            val left = low + bin * step
            val weights = FloatArray(SIZE / 2) {
                val at = mel(it * 16_000.0 / SIZE)
                max(0.0, min((at - left) / step, (left + 2 * step - at) / step)).toFloat()
            }
            val first = weights.indexOfFirst { it > 0 }
            first to weights.copyOfRange(first, weights.indexOfLast { it > 0 } + 1)
        }
    }

    /** [BINS] values for each frame. */
    fun of(samples: FloatArray): FloatArray {
        val frames = (samples.size + SHIFT / 2) / SHIFT
        val out = FloatArray(frames * BINS)
        val real = FloatArray(SIZE)
        val imaginary = FloatArray(SIZE)
        for (frame in 0 until frames) {
            val start = frame * SHIFT + SHIFT / 2 - FRAME / 2
            real.fill(0f)
            imaginary.fill(0f)
            for (i in 0 until FRAME) {
                // Beyond the ends, the sound is mirrored.
                val at = start + i
                real[i] = samples[if (at < 0) -at - 1 else if (at >= samples.size) 2 * samples.size - 1 - at else at]
            }
            var mean = 0f
            for (i in 0 until FRAME) mean += real[i]
            mean /= FRAME
            for (i in 0 until FRAME) real[i] -= mean
            for (i in FRAME - 1 downTo 1) real[i] -= 0.97f * real[i - 1]
            real[0] -= 0.97f * real[0]
            for (i in 0 until FRAME) real[i] *= window[i]
            transform(real, imaginary)
            filters.forEachIndexed { bin, (first, weights) ->
                var sum = 0f
                for (i in weights.indices) {
                    val at = first + i
                    sum += weights[i] * (real[at] * real[at] + imaginary[at] * imaginary[at])
                }
                out[frame * BINS + bin] = ln(max(sum, SMALLEST))
            }
        }
        return out
    }

    /** A fast Fourier transform in place. */
    private fun transform(real: FloatArray, imaginary: FloatArray) {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                real[i] = real[j].also { real[j] = real[i] }
                imaginary[i] = imaginary[j].also { imaginary[j] = imaginary[i] }
            }
        }
        var length = 2
        while (length <= SIZE) {
            val half = length / 2
            for (start in 0 until SIZE step length) for (k in 0 until half) {
                val c = cosines[k * SIZE / length]
                val s = sines[k * SIZE / length]
                val a = start + k
                val b = a + half
                val x = real[b] * c - imaginary[b] * s
                val y = real[b] * s + imaginary[b] * c
                real[b] = real[a] - x
                imaginary[b] = imaginary[a] - y
                real[a] += x
                imaginary[a] += y
            }
            length *= 2
        }
    }
}
