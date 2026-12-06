package app.espresso.mixer

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min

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

internal data class AudioTreatment(
    val lowPass: Float = 0f,
    val highPass: Float = 0f,
    val bassGain: Float = 1f,
    val wet: Float = 0f,
    val delayMs: Float = 250f,
    val reverb: Boolean = false,
    val midGain: Float = 1f,
    val trebleGain: Float = 1f,
    val noise: Float = 0f,
    val loopMs: Float = 0f,
    val loopActive: Boolean = false,
    val singleTap: Boolean = false,
    val dryGain: Float = 1f,
    val effectInput: Boolean = true
)

internal fun MixSettings.treatment(
    progress: Float,
    incoming: Boolean,
    bpm: Int?,
    overlapMs: Long = durationMs(bpm),
    sourceSpeed: Float = 1f,
    dryGain: Float = 1f,
): AudioTreatment {
    val x = progress.coerceIn(0f, 1f)
    val cutoff = if (incoming) (1f - 2f * x).coerceAtLeast(0f) else (2f * x - 1f).coerceAtLeast(0f)
    val bassMovement = when (eq) {
        MixEq.BassStart -> ramp(x, 0f, .025f)
        MixEq.BassEnd -> ramp(x, .975f, 1f)
        MixEq.BassFast -> ramp(x, .49f, .51f)
        MixEq.BassLong -> ramp(x, .90f, 1f)
        MixEq.BassFade -> smoothBand(ramp(x, .25f, .65f))
        else -> ramp(x, .485f, .515f)
    }
    val bass = when (eq) {
        MixEq.None -> 1f
        MixEq.BassFade -> if (incoming) 1f else 1f - .88f * bassMovement
        MixEq.Custom -> (if (incoming) advanced.eq.incoming else advanced.eq.outgoing).at(x)
        else -> .12f + .88f * (if (incoming) bassMovement else 1f - bassMovement)
    }
    val low = when (filter) {
        MixFilter.LowBoth -> true
        MixFilter.LowIncoming, MixFilter.Split -> incoming
        MixFilter.LowOutgoing, MixFilter.ReverseSplit -> !incoming
        else -> false
    }
    val high = when (filter) {
        MixFilter.HighIncoming, MixFilter.ReverseSplit -> incoming
        MixFilter.HighBoth -> true
        MixFilter.HighOutgoing, MixFilter.HighMidOutgoing, MixFilter.NoiseOut, MixFilter.Split -> !incoming
        else -> false
    }
    val reverb = effect in setOf(MixEffect.Reverb, MixEffect.ReverbMid, MixEffect.ReverbCut)
    val cut = effect in setOf(MixEffect.ReverbCut, MixEffect.EchoHalfCut, MixEffect.EchoThreeQuartersCut,
        MixEffect.EchoBeatCut, MixEffect.DelayHalfCut, MixEffect.DelayThreeQuartersCut)
    val tempo = mixTempo(bpm)
    val bandPhase = if (incoming) x else 1f - x
    val beatMs = 60_000f / tempo
    val remainingMs = (1f - x) * overlapMs
    val delayBeats = when (effect) {
        MixEffect.EchoThreeQuarters, MixEffect.EchoThreeQuartersCut, MixEffect.DelayThreeQuartersCut -> .75f
        MixEffect.EchoBeat, MixEffect.EchoBeatCut -> 1f
        else -> .5f
    }
    val effectRamp = if (effect == MixEffect.ReverbMid) {
        if (x < .5f) x * 2f else 0f
    } else ramp(x, .5f, 1f)
    val cutDry = !incoming && cut && remainingMs <= beatMs * delayBeats
    return AudioTreatment(
        lowPass = when {
            filter == MixFilter.Custom -> 1f - (if (incoming) advanced.filter.incoming else advanced.filter.outgoing).at(x)
            low -> cutoff
            else -> 0f
        },
        highPass = if (!high) 0f else if (filter == MixFilter.HighMidOutgoing) ramp(x, .5f, .85f) else cutoff,
        bassGain = bass,
        wet = if (incoming || effect == MixEffect.None) 0f else .65f * effectRamp,
        delayMs = beatMs * delayBeats * sourceSpeed,
        reverb = reverb,
        midGain = if (eq == MixEq.ThreeBands) smoothBand(bandPhase) else 1f,
        trebleGain = if (eq == MixEq.ThreeBands) smoothBand((bandPhase * 1.5f).coerceAtMost(1f)) else 1f,
        noise = if (filter == MixFilter.NoiseOut && !incoming) .08f * x else 0f,
        loopMs = if (incoming) 0f else beatMs * advanced.loopBeats * sourceSpeed,
        loopActive = !incoming && advanced.loopBeats > 0,
        singleTap = effect == MixEffect.DelayHalfCut || effect == MixEffect.DelayThreeQuartersCut,
        dryGain = if (cutDry) 0f else dryGain,
        effectInput = !cutDry
    )
}

private fun ramp(x: Float, from: Float, to: Float): Float =
    ((x - from) / (to - from)).coerceIn(0f, 1f)

private fun smoothBand(x: Float): Float = ((1 - kotlin.math.cos(PI * x)) * .5).toFloat()

internal class PcmTreatment(private val sampleRate: Int, private val channels: Int) {
    private val tapCapacity = (sampleRate + 1).coerceAtLeast(1)
    private val delay = FloatArray(tapCapacity * channels)
    private val low = FloatArray(channels)
    private val lowSecond = FloatArray(channels)
    private val high = FloatArray(channels)
    private val bass = FloatArray(channels)
    private val mid = FloatArray(channels)
    private val midCoefficient = coefficient(2_200f)
    private var loop = FloatArray(0)
    private var loopFrame = 0
    private var loopFilled = 0
    private var random = 1
    private val bassCoefficient = coefficient(165f)
    private val smoothing = coefficient(65f)
    private var lowCoefficient = 1f
    private var highCoefficient = 0f
    private var lowTarget = 1f
    private var highTarget = 0f
    private var bassGain = 1f
    private var wet = 0f
    private var dryGain = 1f
    private var midGain = 1f
    private var trebleGain = 1f
    private var target = AudioTreatment()
    private var write = 0
    private var echoFrames = frames(250f)
    private val reverbFirst = frames(31f)
    private val reverbSecond = frames(47f)
    private val reverbThird = frames(71f)

    fun setTreatment(value: AudioTreatment) {
        if (value == target) return
        if (value.loopMs != target.loopMs) {
            val frames = (sampleRate * value.loopMs / 1000).toInt().coerceIn(0, sampleRate * 24)
            loop = FloatArray(frames * channels)
            loopFrame = 0
            loopFilled = 0
        }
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
            dryGain += (target.dryGain - dryGain) * smoothing
            midGain += (target.midGain - midGain) * smoothing
            trebleGain += (target.trebleGain - trebleGain) * smoothing
        }
        var source = sample
        if (loop.isNotEmpty()) {
            val size = loop.size / channels
            val index = loopFrame * channels + channel
            if (target.loopActive && loopFilled >= size) source = loop[index]
            else loop[index] = sample
            if (channel == channels - 1) {
                loopFrame = (loopFrame + 1) % size
                loopFilled = minOf(size, loopFilled + 1)
            }
        }
        low[channel] += lowCoefficient * (source - low[channel])
        lowSecond[channel] += lowCoefficient * (low[channel] - lowSecond[channel])
        high[channel] += highCoefficient * (lowSecond[channel] - high[channel])
        val filtered = lowSecond[channel] - if (highCoefficient > .00001f) high[channel] else 0f
        bass[channel] += bassCoefficient * (filtered - bass[channel])
        mid[channel] += midCoefficient * (filtered - mid[channel])
        random = random * 1_664_525 + 1_013_904_223
        val noise = ((random ushr 8) / 8_388_608f - 1f) * target.noise
        val dry = bassGain * bass[channel] + midGain * (mid[channel] - bass[channel]) +
            trebleGain * (filtered - mid[channel]) + noise
        val echo = if (target.reverb) {
            tap(reverbFirst, channel) * .46f + tap(reverbSecond, channel) * .32f + tap(reverbThird, channel) * .22f
        } else tap(echoFrames, channel)
        val effectInput = if (target.effectInput) dry else 0f
        val feedback = if (target.singleTap) 0f else echo * .37f * wet
        delay[write * channels + channel] = (effectInput + feedback).coerceIn(-1f, 1f)
        if (channel == channels - 1) write = (write + 1) % tapCapacity
        return (dry * dryGain + echo * wet).coerceIn(-1f, 1f)
    }

    private fun tap(offset: Int, channel: Int): Float =
        delay[((write - offset + tapCapacity) % tapCapacity) * channels + channel]

    private fun frames(ms: Float): Int = (sampleRate * ms / 1000).toInt().coerceIn(1, (tapCapacity - 1).coerceAtLeast(1))

    private fun coefficient(hz: Float) = 1f - exp((-2 * PI * min(hz, sampleRate * .48f) / sampleRate).toFloat())
}
