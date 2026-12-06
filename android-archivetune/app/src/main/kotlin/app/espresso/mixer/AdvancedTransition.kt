package app.espresso.mixer

import java.io.Serializable

enum class MixCurve(val label: String) {
    Smooth("Crossfade suave"), Overlap("Superposición"), Cut("Corte central"),
    FadeInOut("Fundido de entrada y salida"), CutFadeOut("Corte con salida gradual"),
    CutFadeIn("Corte con entrada gradual"), Custom("Personalizado"), None("Sin transición"),
    Linear("Crossfade"), FastExit("Fade in, salida rápida"),
    BarFade("Corte con fade in de 1 compás"), BarOverlap("Corte con superposición de 1 compás")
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
    val advanced: AdvancedTransition = AdvancedTransition(),
)

data class Envelope(val start: Float, val middle: Float, val end: Float) : Serializable {
    fun at(x: Float): Float =
        if (x < .5f) start + (middle - start) * x * 2f else middle + (end - middle) * (x * 2f - 1f)
}

data class MixEnvelopes(val outgoing: Envelope, val incoming: Envelope) : Serializable {
    companion object {
        val Crossfade = MixEnvelopes(Envelope(1f, .7f, 0f), Envelope(0f, .7f, 1f))
        val Bass = MixEnvelopes(Envelope(1f, .6f, 0f), Envelope(0f, .6f, 1f))
        val Filter = MixEnvelopes(Envelope(1f, 1f, .25f), Envelope(.25f, 1f, 1f))
    }
}

data class AdvancedTransition(
    val bars: Int = 0,
    val overlapLimit: Float = 0f,
    val targetBpm: Int = 0,
    val loopBeats: Int = 0,
    val startA: Float? = null,
    val startB: Float? = null,
    val volume: MixEnvelopes = MixEnvelopes.Crossfade,
    val eq: MixEnvelopes = MixEnvelopes.Bass,
    val filter: MixEnvelopes = MixEnvelopes.Filter,
    val bpmA: Int = 0,
    val bpmB: Int = 0,
) : Serializable

internal fun outgoingSpeedFor(settings: MixSettings, bpm: Int?): Double =
    if (settings.syncTempo && settings.advanced.targetBpm > 0) {
        desktopTempoRatio(settings.advanced.targetBpm, bpm)
    } else 1.0

internal fun MixSettings.mixTempo(bpm: Int?): Float =
    desktopGridTempo(
        advanced.targetBpm.takeIf { syncTempo && it > 0 } ?: bpm,
    ) ?: 120f

internal fun MixSettings.durationMs(bpm: Int?): Long {
    if (curve == MixCurve.None) return 0L
    val duration = if (advanced.bars > 0) (advanced.bars * 240_000f / mixTempo(bpm)).toLong() else seconds * 1000L
    return if (advanced.bars > 0 && advanced.overlapLimit > 0f) minOf(duration, (advanced.overlapLimit * 1000).toLong()) else duration
}

internal fun MixSettings.incomingStartMs(): Long =
    advanced.startB?.let { (it * 1000).toLong() } ?: incomingOffset * 1000L

internal fun MixSettings.outgoingEndMs(duration: Long, overlap: Long, speed: Double = 1.0): Long =
    advanced.startA?.let { minOf(duration, (it * 1000).toLong() + (overlap * speed).toLong()) }
        ?: (duration - outgoingOffset * 1000L)

internal fun MixSettings.playbackOverlapMs(
    requested: Long,
    outgoingDuration: Long,
    incomingAvailable: Long,
    outgoingSpeed: Double,
    incomingSpeed: Double,
): Long {
    val outgoingAvailable = if (outgoingDuration <= 0L) requested else {
        val sourceStart = advanced.startA?.let { (it * 1000).toLong() }
        val available = if (sourceStart != null) outgoingDuration - sourceStart
            else outgoingDuration - outgoingOffset * 1000L
        (available / outgoingSpeed).toLong()
    }
    return minOf(requested, outgoingAvailable, (incomingAvailable / incomingSpeed).toLong()).coerceAtLeast(0)
}

internal fun MixSettings.volumeGain(incoming: Boolean, x: Double, bpm: Int?, overlapMs: Long): Double {
    return when (curve) {
        MixCurve.Smooth -> {
            val gain = (1 - kotlin.math.cos(Math.PI * x)) * .5
            if (incoming) gain else 1 - gain
        }
        MixCurve.Overlap -> 1.0
        MixCurve.FadeInOut -> minOf(1.0, if (incoming) x * 2 else (1 - x) * 2)
        MixCurve.CutFadeOut -> if (incoming) (if (x >= .5) 1.0 else 0.0) else minOf(1.0, (1 - x) * 2)
        MixCurve.CutFadeIn -> if (incoming) minOf(1.0, x * 2) else if (x < .995) 1.0 else 0.0
        MixCurve.Cut, MixCurve.None -> if (incoming == (x >= .5)) 1.0 else 0.0
        MixCurve.Custom -> (if (incoming) advanced.volume.incoming else advanced.volume.outgoing).at(x.toFloat()).toDouble()
        MixCurve.Linear -> if (incoming) x else 1 - x
        MixCurve.FastExit -> if (incoming) minOf(1.0, x * 2) else (1 - (x - .6).coerceAtLeast(0.0) / .4).coerceAtLeast(0.0)
        MixCurve.BarFade, MixCurve.BarOverlap -> {
            val oneBar = (240_000.0 / mixTempo(bpm) / overlapMs.coerceAtLeast(1)).coerceAtMost(1.0)
            if (!incoming) {
                if (x < 1 - oneBar || x == 0.0) 1.0 else 0.0
            } else if (curve == MixCurve.BarOverlap) 1.0 else (x / oneBar).coerceAtMost(1.0)
        }
    }
}

internal fun desktopGridTempo(bpm: Int?): Float? {
    var tempo = bpm?.takeIf { it > 0 }?.toFloat() ?: return null
    while (tempo >= 180f) tempo /= 2f
    return tempo
}

internal fun desktopTempoRatio(target: Int?, source: Int?): Double {
    val a = desktopGridTempo(target) ?: return 1.0
    val b = desktopGridTempo(source) ?: return 1.0
    val ratio = a.toDouble() / b
    return ratio / Math.pow(2.0, kotlin.math.round(kotlin.math.log2(ratio)))
}
