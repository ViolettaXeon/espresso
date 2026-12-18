package app.espresso.mixer

import kotlin.math.*

// Keep the delay line alive across the decoder hand-off. Only one audio thread
// owns the line at a time, including when the two tracks use different rates.
internal class Reflections(private val rate: Int, private val channels: Int, settings: MixSettings, beatMs: Double) {
    private val level = settings.effectLevel * .01f
    private val rooms = if (settings.effect == MixEffect.Reverb)
        Array(channels) { Room(rate, it, settings.reverbSeconds) } else null
    private val taps = IntArray(if (rooms != null) 0 else settings.echoRepeats) { i ->
        val fraction = if (settings.effect == MixEffect.EchoThreeQuarters) .75 else .5
        max(1, (beatMs / 1000 * fraction * (i + 1) * rate).roundToInt())
    }
    private val gains = FloatArray(taps.size) { i -> level * (settings.echoFeedback * .01f).pow(i) }
    private val capacity = (taps.lastOrNull() ?: 0) + 1
    private val ring = FloatArray(capacity * channels)
    private var cursor = 0
    private var remaining = if (rooms != null) (settings.reverbSeconds * rate).roundToInt() else capacity
    private var phase = 0
    private val frame = FloatArray(channels)
    val done get() = remaining <= 0

    fun process(input: Float, channel: Int): Float {
        if (rooms != null) return rooms[channel].process(input) * level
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

// Four damped feedback combs followed by two all-pass diffusion stages.
private class Room(rate: Int, channel: Int, decay: Double) {
    private val sizes = intArrayOf(1307, 1559, 1789, 1999, 241, 79)
    private val lines = Array(6) { FloatArray(max(1, ((sizes[it] + 23 * channel) * rate / 44100.0).roundToInt())) }
    private val positions = IntArray(6)
    private val feedback = FloatArray(4) { .001.pow(lines[it].size / (rate * decay)).toFloat() }
    private val damped = FloatArray(4)

    fun process(input: Float): Float {
        var sum = 0f
        for (i in lines.indices) {
            val line = lines[i]
            val p = positions[i]
            val delayed = line[p]
            if (i < 4) {
                damped[i] += .62f * (delayed - damped[i])
                line[p] = input + damped[i] * feedback[i]
                sum += delayed * .32f
            } else {
                line[p] = sum + .55f * delayed
                sum = delayed - .55f * line[p]
            }
            positions[i] = if (p + 1 == line.size) 0 else p + 1
        }
        return sum
    }
}
