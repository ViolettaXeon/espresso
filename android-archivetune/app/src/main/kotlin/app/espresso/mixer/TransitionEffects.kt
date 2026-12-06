package app.espresso.mixer

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min

enum class MixEq(val label: String) {
    None("Sin ecualización"), BassSwap("Graves al centro"), BassStart("Graves al inicio"),
    BassEnd("Graves al final"), BassFast("Graves rápido"), BassLong("Graves gradual")
}

enum class MixFilter(val label: String) {
    None("Sin filtro"), LowIncoming("Paso bajo en entrada"), LowOutgoing("Paso bajo en salida"),
    LowBoth("Paso bajo en ambas pistas"), HighOutgoing("Paso alto en salida"),
    HighIncoming("Paso alto en entrada"), Split("Paso alto en salida y bajo en entrada"),
    HighBoth("Paso alto en ambas pistas"), ReverseSplit("Paso bajo en salida y alto en entrada"),
    HighMidOutgoing("Paso alto desde el centro")
}

enum class MixEffect(val label: String) {
    None("Sin efecto"), Echo("Eco en salida"), Reverb("Reverberación en salida"),
    ReverbMid("Reverberación al centro"), EchoThreeQuarters("Eco de ¾ pulso"),
    EchoBeat("Eco de un pulso")
}

internal data class AudioTreatment(
    val lowPass: Float = 0f,
    val highPass: Float = 0f,
    val bassGain: Float = 1f,
    val wet: Float = 0f,
    val delayMs: Float = 250f,
    val reverb: Boolean = false
)

internal fun MixSettings.treatment(progress: Float, incoming: Boolean, bpm: Int?): AudioTreatment {
    val x = progress.coerceIn(0f, 1f)
    val cutoff = if (incoming) (1 - x) * (1 - x) else x * x
    val bassMovement = when (eq) {
        MixEq.None -> 1f
        MixEq.BassStart -> (x * 4).coerceIn(0f, 1f)
        MixEq.BassEnd -> ((x - .75f) * 4).coerceIn(0f, 1f)
        MixEq.BassSwap -> ((x - .375f) * 4).coerceIn(0f, 1f)
        MixEq.BassFast -> ((x - .35f) * 5).coerceIn(0f, 1f)
        MixEq.BassLong -> x
    }
    val bass = if (eq == MixEq.None) 1f else .12f + .88f * if (incoming) bassMovement else 1f - bassMovement
    val low = when (filter) {
        MixFilter.LowBoth -> true
        MixFilter.LowIncoming, MixFilter.Split -> incoming
        MixFilter.LowOutgoing, MixFilter.ReverseSplit -> !incoming
        else -> false
    }
    val high = when (filter) {
        MixFilter.HighIncoming, MixFilter.ReverseSplit -> incoming
        MixFilter.HighBoth -> true
        MixFilter.HighOutgoing, MixFilter.HighMidOutgoing, MixFilter.Split -> !incoming
        else -> false
    }
    return AudioTreatment(
        lowPass = if (low) cutoff else 0f,
        highPass = if (!high) 0f else if (filter == MixFilter.HighMidOutgoing) minOf(1f, x * 2) else cutoff,
        bassGain = bass,
        wet = when {
            incoming || effect == MixEffect.None -> 0f
            effect == MixEffect.ReverbMid -> .42f * (1 - 2 * kotlin.math.abs(x - .5f))
            else -> .42f * x
        },
        delayMs = (when (effect) {
            MixEffect.EchoThreeQuarters -> 45_000f
            MixEffect.EchoBeat -> 60_000f
            else -> 30_000f
        }) / (bpm ?: 120).coerceIn(60, 180),
        reverb = effect == MixEffect.Reverb || effect == MixEffect.ReverbMid
    )
}

internal class PcmTreatment(private val sampleRate: Int, private val channels: Int) {
    private val tapCapacity = (sampleRate + 1).coerceAtLeast(1)
    private val delay = FloatArray(tapCapacity * channels)
    private val low = FloatArray(channels)
    private val high = FloatArray(channels)
    private val bass = FloatArray(channels)
    private val bassCoefficient = coefficient(165f)
    private val smoothing = coefficient(65f)
    private var lowCoefficient = 1f
    private var highCoefficient = 0f
    private var lowTarget = 1f
    private var highTarget = 0f
    private var bassGain = 1f
    private var wet = 0f
    private var target = AudioTreatment()
    private var write = 0
    private var echoFrames = frames(250f)
    private val reverbFirst = frames(31f)
    private val reverbSecond = frames(47f)
    private val reverbThird = frames(71f)

    fun setTreatment(value: AudioTreatment) {
        if (value == target) return
        target = value
        lowTarget = if (value.lowPass == 0f) 1f else coefficient(20_000f * exp(-4.1f * value.lowPass))
        highTarget = if (value.highPass == 0f) 0f else coefficient(28f * exp(4.5f * value.highPass))
        echoFrames = frames(value.delayMs)
    }

    fun process(sample: Float, channel: Int): Float {
        if (channel == 0) {
            lowCoefficient += (lowTarget - lowCoefficient) * smoothing
            highCoefficient += (highTarget - highCoefficient) * smoothing
            bassGain += (target.bassGain - bassGain) * smoothing
            wet += (target.wet - wet) * smoothing
        }
        low[channel] += lowCoefficient * (sample - low[channel])
        high[channel] += highCoefficient * (low[channel] - high[channel])
        val filtered = low[channel] - if (highCoefficient > .00001f) high[channel] else 0f
        bass[channel] += bassCoefficient * (filtered - bass[channel])
        val dry = filtered + (bassGain - 1f) * bass[channel]
        val echo = if (target.reverb) {
            tap(reverbFirst, channel) * .46f + tap(reverbSecond, channel) * .32f + tap(reverbThird, channel) * .22f
        } else tap(echoFrames, channel)
        delay[write * channels + channel] = (dry + echo * .37f * wet).coerceIn(-1f, 1f)
        if (channel == channels - 1) write = (write + 1) % tapCapacity
        return (dry + echo * wet).coerceIn(-1f, 1f)
    }

    private fun tap(offset: Int, channel: Int): Float =
        delay[((write - offset + tapCapacity) % tapCapacity) * channels + channel]

    private fun frames(ms: Float): Int = (sampleRate * ms / 1000).toInt().coerceIn(1, (tapCapacity - 1).coerceAtLeast(1))

    private fun coefficient(hz: Float) = 1f - exp((-2 * PI * min(hz, sampleRate * .48f) / sampleRate).toFloat())
}
