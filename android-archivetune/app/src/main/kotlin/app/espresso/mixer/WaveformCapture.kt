package app.espresso.mixer

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

internal class WaveformCapture(private val startUs: Long, size: Int) {
    private val power = DoubleArray(size)
    private val counts = IntArray(size)
    private var lastPoint = -1
    @Volatile var complete = false
        private set

    @Synchronized
    fun add(input: ByteBuffer, sampleRate: Int, channelCount: Int, floatPcm: Boolean, bufferTimeUs: Long) {
        if (complete || channelCount <= 0 || sampleRate <= 0) return
        val pcm = input.duplicate().order(ByteOrder.nativeOrder())
        val frameBytes = (if (floatPcm) 4 else 2) * channelCount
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
            repeat(channelCount) {
                val value = if (floatPcm) pcm.float.toDouble() else pcm.short / 32768.0
                power[point] += value * value
            }
            counts[point] += channelCount
            lastPoint = maxOf(lastPoint, point)
        }
    }

    @Synchronized
    fun snapshot(): List<Double> =
        List(lastPoint + 1) { point ->
            if (counts[point] == 0) 0.0 else sqrt(power[point] / counts[point])
        }
}
