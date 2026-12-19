package app.espresso.mixer

import kotlin.math.*

// Four damped comb filters and two all-pass diffusers per channel.
internal class MixRoom(rate: Int, channel: Int, decay: Double) {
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
