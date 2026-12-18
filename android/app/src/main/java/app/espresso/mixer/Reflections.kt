package app.espresso.mixer

import kotlin.math.*
import kotlin.random.Random

// Keep the delay line alive across the decoder hand-off. Only one audio thread
// owns the line at a time, including when the two tracks use different rates.
internal class Reflections(private val rate: Int, private val channels: Int, effect: MixEffect, beatMs: Double) {
    private val reverb = effect == MixEffect.Reverb
    private val random = Random(81)
    private val taps = IntArray(if (reverb) 48 else 4) { i ->
        val seconds = if (reverb) .018 + 1.202 * (i + random.nextDouble()) / 48
            else beatMs / 1000 * (if (effect == MixEffect.EchoThreeQuarters) .75 else .5) * (i + 1)
        max(1, (seconds * rate).roundToInt())
    }
    private val gains = FloatArray(taps.size) { i ->
        if (reverb) (.095 * exp(-5.0 * taps[i] / rate) * (if (random.nextBoolean()) 1 else -1)).toFloat()
        else .3f / (1 shl i)
    }
    private val capacity = taps.last() + 1
    private val ring = FloatArray(capacity * channels)
    private var cursor = 0
    private var remaining = capacity
    private var phase = 0
    private val frame = FloatArray(channels)
    val done get() = remaining <= 0

    fun process(input: Float, channel: Int): Float {
        var result = 0f
        for (i in taps.indices) {
            val index = cursor - taps[i]
            val source = if (channels == 2 && i % 2 == 1) 1 - channel else channel
            result += ring[(if (index < 0) index + capacity else index) * channels + source] * gains[i]
        }
        ring[cursor * channels + channel] = input
        if (channel == channels - 1 && ++cursor == capacity) cursor = 0
        return result
    }

    fun drain(outputRate: Int, outputChannels: Int, channel: Int): Float {
        if (channel == 0) {
            phase += rate
            while (phase >= outputRate && remaining > 0) {
                for (c in frame.indices) frame[c] = process(0f, c)
                phase -= outputRate
                remaining--
            }
        }
        return if (outputChannels == 1 && channels == 2) (frame[0] + frame[1]) * .5f else frame[channel % channels]
    }
}
