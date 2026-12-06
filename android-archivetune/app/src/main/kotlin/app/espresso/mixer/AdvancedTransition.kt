package app.espresso.mixer

import java.io.Serializable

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

internal fun MixSettings.durationMs(bpm: Int?): Long {
    if (curve == MixCurve.None) return 0L
    val duration = if (advanced.bars > 0) advanced.bars * 240_000L / (bpm ?: 120) else seconds * 1000L
    return if (advanced.overlapLimit > 0f) minOf(duration, (advanced.overlapLimit * 1000).toLong()) else duration
}

internal fun MixSettings.incomingStartMs(): Long =
    advanced.startB?.let { (it * 1000).toLong() } ?: incomingOffset * 1000L

internal fun MixSettings.outgoingEndMs(duration: Long, overlap: Long, speed: Float = 1f): Long =
    advanced.startA?.let { minOf(duration, (it * 1000).toLong() + (overlap * speed).toLong()) }
        ?: (duration - outgoingOffset * 1000L)

internal fun MixSettings.playbackOverlapMs(
    requested: Long,
    outgoingDuration: Long,
    incomingAvailable: Long,
    outgoingSpeed: Float,
    incomingSpeed: Float,
): Long {
    val outgoingAvailable = if (outgoingDuration <= 0L) requested else {
        val sourceStart = advanced.startA?.let { (it * 1000).toLong() }
        val available = if (sourceStart != null) outgoingDuration - sourceStart
            else outgoingDuration - outgoingOffset * 1000L
        (available / outgoingSpeed).toLong()
    }
    return minOf(requested, outgoingAvailable, (incomingAvailable / incomingSpeed).toLong()).coerceAtLeast(0)
}

internal fun MixSettings.gains(x: Float): Pair<Float, Float> =
    if (curve == MixCurve.Custom) advanced.volume.outgoing.at(x) to advanced.volume.incoming.at(x)
    else curve.gains(x)
