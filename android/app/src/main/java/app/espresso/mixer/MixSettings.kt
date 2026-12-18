package app.espresso.mixer

import kotlin.math.sin
import kotlin.math.ln
import kotlin.math.roundToLong

internal const val MIX_GAIN = .78f

enum class MixCurve(val label: String) {
    Smooth("Fundido"), Overlap("Superposición"), Cut("Corte central"), RampCut("Entrada progresiva")
}

data class MixSettings(
    val seconds: Int = 8,
    val outgoingOffset: Int = 0,
    val incomingOffset: Int = 0,
    val curve: MixCurve = MixCurve.Smooth,
    val syncTempo: Boolean = true,
    val eq: MixEq = MixEq.None,
    val filter: MixFilter = MixFilter.None,
    val effect: MixEffect = MixEffect.None,
    val bars: Int = 0,
    val loopBeats: Int = 0,
    val extraMs: Int = 0,
    val effectLevel: Int = 30,
    val echoFeedback: Int = 50,
    val echoRepeats: Int = 4,
    val reverbSeconds: Double = 1.6,
    val matchLevels: Boolean = true
) {
    fun balance(a: AudioAnalysis?, b: AudioAnalysis?): Float {
        if (!matchLevels || curve != MixCurve.Smooth && curve != MixCurve.Overlap ||
            a == null || b == null || minOf(a.level, b.level) < .005) return 0f
        return (.5 * ln(b.level / a.level)).coerceIn(-.345, .345).toFloat()
    }

    fun incomingMs(analysis: AudioAnalysis?): Long {
        val ms = incomingOffset * 1000L
        return if (syncTempo) analysis?.snap(ms) ?: ms else ms
    }

    fun endMs(total: Long, duration: Long, analysis: AudioAnalysis?): Long {
        val end = total - outgoingOffset * 1000L
        if (!syncTempo || analysis == null || end < duration) return end
        return analysis.snap(end - duration, total - duration) + duration
    }

    fun durationMs(bpm: Int?): Long = if (bars == 0) seconds * 1000L + extraMs
        else (bars * 4 * beatMs(bpm)).roundToLong()
}

internal fun beatMs(bpm: Int?): Double {
    val tempo = bpm?.takeIf { it > 0 } ?: 120
    return 60_000.0 / (if (tempo >= 180) tempo / 2.0 else tempo.toDouble())
}

internal fun MixCurve.gain(x: Float, incoming: Boolean): Float = when (this) {
    MixCurve.Smooth -> sin(Math.PI * (if (incoming) x else 1f - x) / 2).toFloat()
    MixCurve.Overlap -> 1f
    MixCurve.Cut -> if ((x >= .5f) == incoming) 1f else 0f
    MixCurve.RampCut -> if (incoming) x else if (x < .995f) 1f else 0f
}
