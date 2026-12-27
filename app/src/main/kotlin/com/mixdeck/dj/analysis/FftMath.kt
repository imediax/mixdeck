package com.mixdeck.dj.analysis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin iterative in-place Radix-2 Cooley-Tukey FFT.
 */
object FftMath {

    fun hannWindow(size: Int): FloatArray {
        val w = FloatArray(size)
        if (size <= 1) {
            if (size == 1) w[0] = 1f
            return w
        }
        val denom = (size - 1).toDouble()
        for (i in 0 until size) {
            w[i] = (0.5 * (1.0 - cos(2.0 * PI * i / denom))).toFloat()
        }
        return w
    }

    /**
     * In-place forward FFT. [real] and [imag] must have the same power-of-2 length.
     */
    fun fft(real: FloatArray, imag: FloatArray) {
        val n = real.size
        require(n == imag.size && n > 0 && (n and (n - 1)) == 0) { "FFT size must be a power of 2" }

        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n ushr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit ushr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        // Butterfly stages
        var len = 2
        while (len <= n) {
            val half = len ushr 1
            val angle = -2.0 * PI / len.toDouble()
            val wStepR = cos(angle).toFloat()
            val wStepI = sin(angle).toFloat()
            var start = 0
            while (start < n) {
                var wr = 1f
                var wi = 0f
                for (k in 0 until half) {
                    val i1 = start + k
                    val i2 = i1 + half
                    val tr = wr * real[i2] - wi * imag[i2]
                    val ti = wr * imag[i2] + wi * real[i2]
                    real[i2] = real[i1] - tr
                    imag[i2] = imag[i1] - ti
                    real[i1] += tr
                    imag[i1] += ti
                    val nextWr = wr * wStepR - wi * wStepI
                    wi = wr * wStepI + wi * wStepR
                    wr = nextWr
                }
                start += len
            }
            len = len shl 1
        }
    }
}
