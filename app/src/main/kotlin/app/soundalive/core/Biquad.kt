package app.soundalive.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 2차 IIR 필터(RBJ Audio EQ Cookbook 계수). 안드로이드 API를 쓰지 않으므로 JVM 단위 테스트에서 그대로 돈다.
 */
class Biquad private constructor(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double,
) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y.toFloat()
    }

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }

    companion object {
        private const val Q_BUTTERWORTH = 0.7071067811865476

        fun lowPass(sampleRate: Int, cutoffHz: Double, q: Double = Q_BUTTERWORTH): Biquad {
            val w0 = 2 * PI * cutoffHz / sampleRate
            val alpha = sin(w0) / (2 * q)
            val c = cos(w0)
            val a0 = 1 + alpha
            return Biquad(
                b0 = (1 - c) / 2 / a0,
                b1 = (1 - c) / a0,
                b2 = (1 - c) / 2 / a0,
                a1 = -2 * c / a0,
                a2 = (1 - alpha) / a0,
            )
        }

        fun highPass(sampleRate: Int, cutoffHz: Double, q: Double = Q_BUTTERWORTH): Biquad {
            val w0 = 2 * PI * cutoffHz / sampleRate
            val alpha = sin(w0) / (2 * q)
            val c = cos(w0)
            val a0 = 1 + alpha
            return Biquad(
                b0 = (1 + c) / 2 / a0,
                b1 = -(1 + c) / a0,
                b2 = (1 + c) / 2 / a0,
                a1 = -2 * c / a0,
                a2 = (1 - alpha) / a0,
            )
        }

        /** 진폭이 [amp]인 사인파의 RMS. 테스트와 정규화에서 쓴다. */
        fun sineRms(amp: Double) = amp / sqrt(2.0)
    }
}
