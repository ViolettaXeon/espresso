package app.espresso.mixer

import java.io.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.roundToLong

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
    val automatic: Boolean = false,
) : Serializable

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
    val mixSeconds: Double? = null,
) : Serializable

internal fun outgoingSpeedFor(settings: MixSettings, bpm: Int?): Double =
    if (settings.syncTempo && settings.curve != MixCurve.None && settings.advanced.targetBpm > 0) {
        desktopTempoRatio(settings.advanced.targetBpm, bpm)
    } else 1.0

internal fun MixSettings.mixTempo(bpm: Int?): Float =
    desktopGridTempo(
        advanced.targetBpm.takeIf { syncTempo && curve != MixCurve.None && it > 0 } ?: bpm,
    ) ?: 120f

internal fun MixSettings.durationMs(bpm: Int?): Long {
    if (curve == MixCurve.None) return 0L
    advanced.mixSeconds?.let { return (it * 1000).roundToLong() }
    if (advanced.bars == 0) return seconds * 1000L
    val bars = (advanced.bars * 240_000.0 / mixTempo(bpm)).roundToLong()
    return if (advanced.overlapLimit > 0f) minOf(bars, (advanced.overlapLimit * 1000.0).roundToLong()) else bars
}

internal data class MixTrackTiming(val durationMs: Long, val bpm: Int?, val beatPhaseMs: Double? = null) {
    fun snap(target: Double, maximum: Double): Double {
        val time = target.coerceIn(0.0, maximum)
        val tempo = desktopGridTempo(bpm) ?: return time
        val period = 60_000.0 / tempo
        val phase = beatPhaseMs ?: 0.0
        val lastBeat = kotlin.math.floor((maximum - phase) / period)
        if (lastBeat < 0) return time
        val beat = round((time - phase) / period).coerceIn(0.0, lastBeat)
        return (phase + beat * period).coerceIn(0.0, maximum)
    }
}

internal data class DesktopMixPlan(val settings: MixSettings, val bpm: Int?, val window: DesktopMixWindow)

internal fun MixSettings.desktopPlan(
    a: MixTrackTiming, b: MixTrackTiming, audition: Boolean, cursor: Long = 0,
): DesktopMixPlan {
    val settings = if (automatic) suggestDesktopMix(
        if (advanced.bpmA > 0) a.copy(bpm = advanced.bpmA) else a,
        if (advanced.bpmB > 0) b.copy(bpm = advanced.bpmB) else b,
    ).let { suggested -> suggested.copy(advanced = suggested.advanced.copy(bpmA = advanced.bpmA, bpmB = advanced.bpmB)) }
        else this
    val bpmA = settings.advanced.bpmA.takeIf { it > 0 } ?: a.bpm
    val bpmB = settings.advanced.bpmB.takeIf { it > 0 } ?: b.bpm
    val target = settings.advanced.targetBpm.takeIf { it > 0 } ?: bpmA
    val speedB = if (settings.syncTempo && settings.curve != MixCurve.None) desktopTempoRatio(target, bpmB) else 1.0
    val speedA = outgoingSpeedFor(settings, bpmA)
    return DesktopMixPlan(settings, bpmA, settings.desktopWindow(a.durationMs, b.durationMs, bpmA,
        speedB, speedA, cursor, audition))
}

// Mirrors PlaylistMix.Suggest and Transition.Suggest using the timing available on this device.
private fun suggestDesktopMix(a: MixTrackTiming, b: MixTrackTiming): MixSettings {
    val rate = if (a.bpm != null && b.bpm != null) desktopTempoRatio(a.bpm, b.bpm) else 0.0
    val sync = rate in .9..1.1
    val limit = minOf(a.durationMs, b.durationMs) * .25
    val bar = 240_000.0 / (desktopGridTempo(a.bpm) ?: 120f)
    val overlap = rate in .925..1.075 && limit >= 8 * bar
    val nearlySame = rate in .9925..1.0075
    val bars = when {
        overlap -> 8
        sync && limit >= 4 * bar -> 4
        limit >= 2 * bar -> 2
        else -> 1
    }
    val settings = MixSettings(
        curve = if (overlap) MixCurve.Overlap else MixCurve.Smooth,
        syncTempo = sync,
        eq = when {
            !sync -> MixEq.None
            overlap && !nearlySame -> MixEq.BassStart
            else -> MixEq.BassSwap
        },
        filter = if (overlap && nearlySame) MixFilter.LowIncoming else MixFilter.None,
        advanced = AdvancedTransition(bars = bars, overlapLimit = (limit / 1000).toFloat()),
    )
    val speedB = if (sync) rate else 1.0
    val duration = minOf(settings.durationMs(a.bpm).toDouble(), a.durationMs.toDouble(), b.durationMs / speedB)
    val maxA = (a.durationMs - duration).coerceAtLeast(0.0)
    val maxB = (b.durationMs - duration * speedB).coerceAtLeast(0.0)
    val target = (maxA - 2_000).coerceAtLeast(0.0)
    return settings.copy(advanced = settings.advanced.copy(
        startA = ((if (sync) a.snap(target, maxA) else target) / 1000.0).toFloat(),
        startB = ((if (sync) b.snap(0.0, maxB) else 0.0) / 1000.0).toFloat(),
    ))
}

internal fun MixSettings.volumeGain(incoming: Boolean, x: Double, bpm: Int?, overlapMs: Long): Double {
    return when (curve) {
        MixCurve.Smooth -> {
            val gain = (1 - cos(PI * x)) * .5
            if (incoming) gain else 1 - gain
        }
        MixCurve.Overlap -> if (incoming) {
            overlapIncomingGain(x)
        } else {
            overlapOutgoingGain(x, bpm, overlapMs)
        }
        MixCurve.FadeInOut -> minOf(1.0, if (incoming) x * 2 else (1 - x) * 2)
        MixCurve.CutFadeOut -> if (incoming) 1.0 else minOf(1.0, (1 - x) * 2)
        MixCurve.CutFadeIn -> if (incoming) minOf(1.0, x * 2) else if (x < .995) 1.0 else 0.0
        MixCurve.Cut, MixCurve.None -> if (incoming == (x >= .5)) 1.0 else 0.0
        MixCurve.Custom -> (if (incoming) advanced.volume.incoming else advanced.volume.outgoing).at(x.toFloat()).toDouble()
        MixCurve.Linear -> if (incoming) x else 1 - x
        MixCurve.FastExit -> if (incoming) minOf(1.0, x * 2) else (1 - (x - .6).coerceAtLeast(0.0) / .4).coerceAtLeast(0.0)
        MixCurve.BarFade, MixCurve.BarOverlap -> {
            val oneBar = oneBarFraction(bpm, overlapMs)
            when {
                !incoming -> if (x < oneBar) 1.0 else 0.0
                curve == MixCurve.BarOverlap -> 1.0
                else -> (x / oneBar).coerceAtMost(1.0)
            }
        }
    }
}

private fun MixSettings.oneBarFraction(bpm: Int?, overlapMs: Long): Double =
    (240_000.0 / mixTempo(bpm) / overlapMs.coerceAtLeast(1)).coerceAtMost(1.0)

internal data class VolumePoint(val position: Float, val level: Float)

// The editor shows the selected fader guide. The renderer also applies the
// gain shaping that hands off the lead during Superposición.
internal fun MixSettings.volumeGuide(incoming: Boolean, bpm: Int?, overlapMs: Long): List<VolumePoint> {
    if (overlapMs <= 0 || curve == MixCurve.None) return emptyList()
    val before = if (incoming) 0f else 1f
    val after = 1f - before
    val fullAtCenter = VolumePoint(.5f, 1f)
    val fullAtStart = VolumePoint(0f, 1f)
    val fullAtEnd = VolumePoint(1f, 1f)
    val points = when (curve) {
        MixCurve.Smooth -> List(65) { index ->
            val t = (if (incoming) index else 64 - index) / 64f
            // Cubic Bézier with control points (.4, 0) and (.4, 1).
            val position = 1.2f * t * (1 - t) + t * t * t
            val level = t * t * (3 - 2 * t)
            VolumePoint(if (incoming) position else 1 - position, level)
        }
        MixCurve.Overlap -> listOf(fullAtStart, fullAtEnd)
        MixCurve.FadeInOut, MixCurve.FastExit -> listOf(fullAtCenter)
        MixCurve.CutFadeOut -> if (incoming) listOf(fullAtStart) else listOf(fullAtCenter)
        MixCurve.CutFadeIn -> if (incoming) listOf(fullAtCenter) else listOf(fullAtEnd)
        MixCurve.Cut -> if (incoming) {
            listOf(VolumePoint(.5f - 1f / 30f, 0f), fullAtCenter)
        } else {
            listOf(fullAtCenter, VolumePoint(.5f + 1f / 30f, 0f))
        }
        MixCurve.BarFade, MixCurve.BarOverlap -> {
            val bar = oneBarFraction(bpm, overlapMs).toFloat()
            val handoff = VolumePoint(bar, 1f)
            when {
                !incoming -> listOf(handoff, VolumePoint(bar, 0f))
                curve == MixCurve.BarOverlap -> listOf(fullAtStart)
                else -> listOf(handoff)
            }
        }
        MixCurve.Custom -> listOf(0f, .5f, 1f).map { x ->
            VolumePoint(x, volumeGain(incoming, x.toDouble(), bpm, overlapMs).toFloat())
        }
        MixCurve.Linear, MixCurve.None -> emptyList()
    }
    return listOf(VolumePoint(0f, before)) + points + VolumePoint(1f, after)
}

private val MixSettings.hasFilteredBassHandoff: Boolean
    get() = eq == MixEq.BassSwap &&
        (filter == MixFilter.LowIncoming || filter == MixFilter.LowBoth || filter == MixFilter.Split)

private fun MixSettings.overlapIncomingGain(progress: Double): Double {
    val openByBassExchange = eq == MixEq.ThreeBands || hasFilteredBassHandoff
    val position = if (openByBassExchange) (2 * progress).coerceAtMost(1.0) else progress
    val rise = sin(PI * position * .5)
    val gain = rise * rise * rise
    // Keep the early entrance subdued, then let the first kick arrive at full level.
    return if (openByBassExchange) gain * gain else gain
}

private fun MixSettings.overlapOutgoingGain(progress: Double, bpm: Int?, overlapMs: Long): Double {
    val release = (2 * progress - 1).coerceAtLeast(0.0)
    val tail = (1 + cos(PI * release)) * .5
    if (!hasFilteredBassHandoff) return tail

    // Hand over the lead in the beat before the bass swap. Keep a quiet
    // outgoing layer after the swap so the end of its phrase can fade out.
    val background = .125
    if (progress >= .5) return background * tail
    val beat = (60_000.0 / mixTempo(bpm) / overlapMs.coerceAtLeast(1)).coerceAtMost(.25)
    val handoff = (1 - (.5 - progress) / beat).coerceAtLeast(0.0)
    return background + (1 - background) * (1 + cos(PI * handoff)) * .5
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

internal fun MixSettings.desktopWindow(
    durationA: Long,
    durationB: Long,
    bpmA: Int?,
    speedB: Double,
    speedA: Double,
    cursor: Long = 0,
    audition: Boolean,
): DesktopMixWindow {
    // Fit the full transition before applying the playlist's consumed audio cursor.
    val availableA = (durationA - if (advanced.startA == null) outgoingOffset * 1000L else 0L)
        .coerceAtLeast(0)
    val fittedOverlap = minOf(
        durationMs(bpmA), (availableA / speedA).roundToLong(), (durationB / speedB).roundToLong(),
    )
    val fittedA = (fittedOverlap * speedA).roundToLong()
    val fittedB = (fittedOverlap * speedB).roundToLong()
    val latestA = (availableA - fittedA).coerceAtLeast(0)
    val fittedStartA = advanced.startA?.let { (it * 1000.0).roundToLong().coerceIn(0, latestA) } ?: latestA
    val latestB = (durationB - fittedB).coerceAtLeast(0)
    val requestedB = advanced.startB?.let { (it * 1000.0).roundToLong() } ?: incomingOffset * 1000L
    val startB = requestedB.coerceIn(0, latestB)
    val overlap = minOf(fittedOverlap, ((durationA - cursor) / speedA).roundToLong()).coerceAtLeast(0)
    val sourceLength = (overlap * speedA).roundToLong().coerceAtMost(durationA - cursor)
    val startA = fittedStartA.coerceIn(cursor, durationA - sourceLength)
    val effectTail = if (overlap > 0) (effect.tailSeconds(60.0 / mixTempo(bpmA)) * 1000).roundToLong() else 0L
    val available = (durationB - startB - (overlap * speedB).roundToLong()).coerceAtLeast(0)
    val tail = if (audition) maxOf(minOf(2_000, available), effectTail) else minOf(available, effectTail)
    return DesktopMixWindow(startA, startB, overlap, if (audition) minOf(5_000, startA) else 0L,
        tail, speedA, speedB)
}
