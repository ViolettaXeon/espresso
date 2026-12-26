package app.espresso.mixer

import kotlin.math.PI
import kotlin.math.abs

enum class MixEq(val label: String) {
    None("Sin ecualización"), BassSwap("Graves al centro"), BassStart("Graves al inicio"),
    BassEnd("Graves al final"), BassFast("Graves rápido"), BassLong("Graves gradual"), ThreeBands("Tres bandas"), BassFade("Fade out del bajo"), Custom("Personalizado")
}

enum class MixFilter(val label: String) {
    None("Sin filtro"), LowIncoming("Paso bajo en entrada"), LowOutgoing("Paso bajo en salida"),
    LowBoth("Paso bajo en ambas pistas"), HighOutgoing("Paso alto en salida"),
    HighIncoming("Paso alto en entrada"), Split("Paso alto en salida y bajo en entrada"),
    HighBoth("Paso alto en ambas pistas"), ReverseSplit("Paso bajo en salida y alto en entrada"),
    HighMidOutgoing("Paso alto desde el centro"), NoiseOut("Ruido en salida"), Custom("Personalizado")
}

enum class MixEffect(val label: String) {
    None("Sin efecto"), Echo("Eco en salida"), Reverb("Reverberación en salida"),
    ReverbMid("Reverberación al centro"), EchoThreeQuarters("Eco de ¾ pulso"),
    EchoBeat("Eco de un pulso"), ReverbCut("Reverberación al corte"),
    EchoHalfCut("Eco de ½ pulso al corte"), EchoThreeQuartersCut("Eco de ¾ pulso al corte"),
    EchoBeatCut("Eco de un pulso al corte"), DelayHalfCut("Delay de ½ pulso al corte"),
    DelayThreeQuartersCut("Delay de ¾ pulso al corte")
}

internal fun MixSettings.bassGain(incoming: Boolean, x: Double): Double {
    if (eq == MixEq.None) return 1.0
    if (eq == MixEq.Custom) {
        return (if (incoming) advanced.eq.incoming else advanced.eq.outgoing).at(x.toFloat()).toDouble()
    }
    if (eq == MixEq.BassFade) return if (incoming) 1.0 else 1 - smoothBand((2 * x).coerceAtMost(1.0))
    val split = when (eq) {
        MixEq.BassStart -> 1.0
        MixEq.BassEnd -> if (x >= 1.0) 1.0 else 0.0
        MixEq.BassFast -> ((x - .35) * 5).coerceIn(0.0, 1.0)
        MixEq.BassLong -> x
        else -> if (x >= .5) 1.0 else 0.0
    }
    return if (incoming) split else 1 - split
}

// Reduce overlap trim in the bands already removed from the other deck.
private fun MixSettings.masking(incoming: Boolean, x: Double, highs: Boolean): Double {
    val other = filterAmount(!incoming, x)
    val attenuation = if (other > 0) (if (highs) 1.5 else .9) else (if (highs) .25 else .85)
    return kotlin.math.sin(PI * x) * maxOf(0.0, 1 - attenuation * abs(other))
}

internal fun MixSettings.midGain(incoming: Boolean, x: Double): Double = when {
    eq == MixEq.ThreeBands && curve != MixCurve.Smooth -> smoothFaderGain(if (incoming) x else 1 - x)
    curve == MixCurve.Overlap && (eq == MixEq.BassSwap || eq == MixEq.BassStart || eq == MixEq.BassEnd) ->
        1 - (if (incoming) .29 else .34) * masking(incoming, x, false)
    else -> 1.0
}

internal fun MixSettings.trebleGain(incoming: Boolean, x: Double): Double {
    if (curve == MixCurve.Overlap && (eq == MixEq.BassSwap || eq == MixEq.BassStart || eq == MixEq.BassEnd))
        return 1 - (if (incoming) .18 else .26) * masking(incoming, x, true)
    if (eq != MixEq.ThreeBands) return 1.0
    val phase = if (incoming) x else 1 - x
    val gain = smoothFaderGain(phase + .065 * kotlin.math.sin(2 * PI * phase))
    return if (curve == MixCurve.Smooth) gain / maxOf(.000001, smoothFaderGain(phase)) else gain
}

private fun ease(t: Double) = t * t * (3 - 2 * t)

internal fun MixSettings.filterAmount(incoming: Boolean, x: Double): Double {
    if (filter == MixFilter.Custom)
        return 1.0 - (if (incoming) advanced.filter.incoming else advanced.filter.outgoing).at(x.toFloat())

    if (incoming) {
        val sweep = ease((1 - x * 2).coerceAtLeast(0.0))
        return when (filter) {
            MixFilter.LowIncoming, MixFilter.LowBoth, MixFilter.Split -> .86 * ease((1 - x / .55).coerceAtLeast(0.0))
            MixFilter.HighIncoming, MixFilter.HighBoth, MixFilter.ReverseSplit -> -sweep
            else -> 0.0
        }
    }
    val phase = (x * 2 - 1).coerceAtLeast(0.0)
    val sweep = ease(phase * (.65 + .35 * phase))
    return when (filter) {
        MixFilter.LowOutgoing, MixFilter.LowBoth, MixFilter.ReverseSplit -> sweep
        MixFilter.HighOutgoing, MixFilter.HighBoth, MixFilter.Split, MixFilter.NoiseOut -> -sweep
        MixFilter.HighMidOutgoing -> -ease(minOf(1.0, x * 2))
        else -> 0.0
    }
}

internal val MixEffect.isCut: Boolean
    get() = when (this) {
        MixEffect.ReverbCut, MixEffect.EchoHalfCut, MixEffect.EchoThreeQuartersCut,
        MixEffect.EchoBeatCut, MixEffect.DelayHalfCut, MixEffect.DelayThreeQuartersCut -> true
        else -> false
    }

internal val MixEffect.isReverb: Boolean
    get() = this == MixEffect.Reverb || this == MixEffect.ReverbCut || this == MixEffect.ReverbMid

internal val MixEffect.echoBeats: Double
    get() = when (this) {
        MixEffect.Echo, MixEffect.EchoHalfCut, MixEffect.DelayHalfCut -> .5
        MixEffect.EchoThreeQuarters, MixEffect.EchoThreeQuartersCut, MixEffect.DelayThreeQuartersCut -> .75
        MixEffect.EchoBeat, MixEffect.EchoBeatCut -> 1.0
        else -> 0.0
    }

internal val MixSettings.tapCount: Int
    get() = if (effect == MixEffect.DelayHalfCut || effect == MixEffect.DelayThreeQuartersCut) 1 else echoRepeats

// Keep the wet input independent of the outgoing fader and filter.
internal fun MixEffect.send(elapsed: Double, duration: Double, beat: Double): Double {
    if (this == MixEffect.None || duration <= 0) return 0.0
    val end = if (this == MixEffect.ReverbMid) duration * .5 else duration
    val width = minOf(end, when {
        isCut -> minOf(.18, if (isReverb) beat else echoBeats * beat)
        isReverb -> 2 * beat
        else -> echoBeats * beat
    })
    val left = end - elapsed
    if (left <= 0 || left >= width) return 0.0
    val attack = if (isReverb && !isCut) width * .85 else minOf(.018, width * .2)
    return ease(minOf(1.0, (width - left) / attack)) * ease(minOf(1.0, left / minOf(.008, width * .2)))
}

private fun smoothBand(x: Double): Double = (1 - kotlin.math.cos(PI * x)) * .5

internal fun MixEffect.outgoingDryGain(elapsed: Double, duration: Double): Double = when {
    this == MixEffect.ReverbMid -> (1 - (elapsed - duration * .5).coerceAtLeast(0.0) * 4).coerceIn(0.0, 1.0)
    isCut && elapsed >= (duration - .02).coerceAtLeast(0.0) -> 0.0
    else -> 1.0
}
