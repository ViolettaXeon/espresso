package app.espresso.mixer

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

internal class WaveformCapture(private val startUs: Long, size: Int) {
    private val power = DoubleArray(size)
    private val bassPower = DoubleArray(size)
    private val treblePower = DoubleArray(size)
    private var bassState = 0.0
    private var trebleState = 0.0
    private val counts = IntArray(size)
    @Volatile private var lastPoint = -1
    val capturedSeconds: Float get() = (lastPoint + 1) / 100f
    @Volatile var complete = false
        private set

    @Synchronized
    fun add(input: ByteBuffer, sampleRate: Int, channelCount: Int, floatPcm: Boolean, bufferTimeUs: Long) {
        if (complete || channelCount <= 0 || sampleRate <= 0) return
        val pcm = input.duplicate().order(ByteOrder.nativeOrder())
        val frameBytes = (if (floatPcm) 4 else 2) * channelCount
        val bassAlpha = 1 - kotlin.math.exp(-2 * Math.PI * 180 / sampleRate)
        val trebleAlpha = 1 - kotlin.math.exp(-2 * Math.PI * 1800 / sampleRate)
        var frame = 0L
        while (pcm.remaining() >= frameBytes) {
            val timeUs = bufferTimeUs - startUs + frame++ * 1_000_000L / sampleRate
            if (timeUs < 0) {
                pcm.position(pcm.position() + frameBytes)
                continue
            }
            val point = (timeUs / 10_000L).toInt()
            if (point >= power.size) {
                complete = true
                return
            }
            var mono = 0.0
            repeat(channelCount) {
                val value = if (floatPcm) pcm.float.toDouble() else pcm.short / 32768.0
                power[point] += value * value
                mono += value
            }
            mono /= channelCount
            bassState += bassAlpha * (mono - bassState)
            trebleState += trebleAlpha * (mono - trebleState)
            val treble = mono - trebleState
            bassPower[point] += bassState * bassState * channelCount
            treblePower[point] += treble * treble * channelCount
            counts[point] += channelCount
            lastPoint = maxOf(lastPoint, point)
        }
    }

    @Synchronized
    fun snapshot(): WaveformBands = WaveformBands(rms(power), rms(bassPower), rms(treblePower))

    private fun rms(values: DoubleArray): List<Double> =
        List(lastPoint + 1) { point ->
            if (counts[point] == 0) 0.0 else sqrt(values[point] / counts[point])
        }
}

internal data class WaveformBands(val full: List<Double>, val bass: List<Double>, val treble: List<Double>)
