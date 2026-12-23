package app.espresso.mixer

import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun estimateBeat(envelope: List<Double>, start: Float, envelopeRate: Int): Pair<Int, Double>? {
    if (envelope.size < envelopeRate * 8 || (envelope.maxOrNull() ?: 0.0) < .0001) return null
    val onsets = DoubleArray(envelope.size) { index ->
        if (index < 4) 0.0 else (envelope[index] - envelope[index - 4]).coerceAtLeast(0.0)
    }
    val mean = onsets.average()
    for (index in onsets.indices) onsets[index] -= mean

    fun score(lag: Int): Double {
        var correlation = 0.0
        var left = 0.0
        var right = 0.0
        for (index in lag until onsets.size) {
            val a = onsets[index]
            val b = onsets[index - lag]
            correlation += a * b
            left += a * a
            right += b * b
        }
        return correlation / sqrt(left * right).coerceAtLeast(1e-10)
    }

    // Score repeated beats, not just one coincident pair of attacks.
    val scores = DoubleArray(301) { if (it < 33) 0.0 else score(it) }
    fun strength(lag: Int) = scores[lag] + .45 * scores[2 * lag] + .25 * scores[3 * lag]
    var best = (33..100).maxBy(::strength)
    if (scores[best] <= .12) return null
    // A dotted beat may win on syncopated music. Require independent
    // evidence at both the shorter period and its double.
    if (best >= 68) {
        val center = (best * 2.0 / 3).roundToInt()
        val straight = (center - 1..center + 1).maxBy(::strength)
        if (scores[straight] > .16 && scores[2 * straight] > .12 &&
            strength(straight) >= .72 * strength(best)) best = straight
    }
    val curvature = scores[best - 1] - 2 * scores[best] + scores[best + 1]
    val delta = if (curvature < 0)
        (.5 * (scores[best - 1] - scores[best + 1]) / curvature).coerceIn(-.5, .5) else 0.0
    val period = best + delta
    val bpm = (60.0 * envelopeRate / period).roundToInt()
    var real = 0.0
    var imaginary = 0.0
    for (index in 1 until onsets.lastIndex) {
        val onset = onsets[index]
        if (onset <= 0 || onset < onsets[index - 1] || onset < onsets[index + 1]) continue
        val angle = 2 * Math.PI * index / period
        real += onset * kotlin.math.cos(angle)
        imaginary += onset * kotlin.math.sin(angle)
    }
    val phase = kotlin.math.atan2(imaginary, real) * period / (2 * Math.PI)
    // Anchor the rounded editor grid at the beat nearest the window centre.
    // Projecting a fractional period back to time zero introduces drift on late cues.
    val anchor = phase + kotlin.math.round((onsets.size / 2.0 - phase) / period) * period
    val grid = 60_000.0 / (desktopGridTempo(bpm) ?: return null)
    val absoluteMs = start * 1000.0 + anchor * 1000 / envelopeRate
    return bpm to (absoluteMs % grid)
}
