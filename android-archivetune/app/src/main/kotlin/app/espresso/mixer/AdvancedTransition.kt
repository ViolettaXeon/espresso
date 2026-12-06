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

internal fun outgoingSpeedFor(settings: MixSettings, bpm: Int?): Float =
    if (settings.syncTempo && settings.advanced.targetBpm > 0) {
        TempoAnalysis.matchingSpeed(settings.advanced.targetBpm, bpm)
    } else 1f

internal fun MixSettings.mixTempo(bpm: Int?): Float =
    (bpm ?: advanced.targetBpm.takeIf { it > 0 } ?: 120).coerceIn(40, 240) * outgoingSpeedFor(this, bpm)

internal fun MixSettings.durationMs(bpm: Int?): Long {
    if (curve == MixCurve.None) return 0L
    val duration = if (advanced.bars > 0) (advanced.bars * 240_000f / mixTempo(bpm)).toLong() else seconds * 1000L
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

internal fun MixSettings.gains(x: Float, bpm: Int?, overlapMs: Long = durationMs(bpm)): Pair<Float, Float> {
    return when (curve) {
        MixCurve.Custom -> advanced.volume.outgoing.at(x) to advanced.volume.incoming.at(x)
        MixCurve.BarFade, MixCurve.BarOverlap -> {
            val oneBar = (240_000f / mixTempo(bpm) / overlapMs.coerceAtLeast(1)).coerceAtMost(1f)
            val cut = 1f - oneBar
            val outgoing = if (x < cut || x == 0f) 1f else 0f
            val incoming = if (curve == MixCurve.BarOverlap) 1f else (x / oneBar).coerceAtMost(1f)
            outgoing to incoming
        }
        else -> curve.gains(x)
    }
}

internal fun MixSettings.playbackGains(x: Float, bpm: Int?, overlapMs: Long = durationMs(bpm)): Pair<Float, Float> {
    val (outgoing, incoming) = gains(x, bpm, overlapMs)
    // Keep the unfiltered deck at its normal level while the other deck is behind its filter.
    // Transfer the foreground over the middle of the blend instead of summing two lead vocals.
    if (curve == MixCurve.Overlap && eq == MixEq.BassSwap) {
        val handoff = ((x - .28f) / .44f).coerceIn(0f, 1f)
        val incomingGain = handoff * handoff * (3f - 2f * handoff)
        return (1f - incomingGain) to incomingGain
    }
    val headroom = maxOf(1f, outgoing + incoming)
    return outgoing / headroom to incoming / headroom
}

internal data class MixPreviewTiming(val transitionStartMs: Long) {
    val previewStartMs: Long get() = (transitionStartMs - 5_000L).coerceAtLeast(0)
    val leadInMs: Long get() = transitionStartMs - previewStartMs

    fun leadInProgress(positionMs: Long, transitionSourceLengthMs: Long): Float =
        ((positionMs - transitionStartMs).coerceIn(-leadInMs, 0L)).toFloat() /
            transitionSourceLengthMs.coerceAtLeast(1)
}

internal data class MixPreviewAutomation(
    val settings: MixSettings,
    val bpm: Int?,
    val incoming: Boolean,
    val startMs: Long,
    val overlapMs: Long,
    val speed: Float,
) {
    fun at(sourcePositionMs: Double): AudioTreatment {
        val progress = ((sourcePositionMs - startMs) / speed / overlapMs).toFloat()
        if (progress < 0f || incoming && progress >= 1f) return AudioTreatment()
        val x = progress.coerceAtMost(1f)
        val (outgoingGain, incomingGain) = settings.playbackGains(x, bpm, overlapMs)
        return settings.treatment(x, incoming, bpm, overlapMs, speed,
            if (incoming) incomingGain else outgoingGain)
    }
}
