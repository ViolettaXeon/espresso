package app.espresso.mixer

import kotlin.math.*

enum class MixEq(val label: String) {
    None("Sin ecualización"), BassSwap("Intercambio de graves central"),
    BassStart("Intercambio de graves inicial"), ThreeBands("Desvanecimiento de 3 bandas")
}

enum class MixFilter(val label: String) {
    None("Sin filtro"), LowIncoming("Paso bajo en entrada"), LowOutgoing("Paso bajo en salida"),
    LowBoth("Paso bajo en ambas pistas"), HighOutgoing("Paso alto en salida"),
    HighIncoming("Paso alto en entrada"), Split("Paso alto en salida y bajo en entrada"),
    HighBoth("Paso alto en ambas pistas")
}

enum class MixEffect(val label: String) {
    None("Sin efecto"), Echo("Eco de ½ en salida"), Reverb("Reverberación en salida"),
    EchoThreeQuarters("Eco de ¾ en salida")
}

internal data class AudioTreatment(
    val gain: Float = 1f, val bass: Float = 1f, val mid: Float = 1f, val high: Float = 1f,
    val sweep: Float = 0f, val send: Float = 0f
)

internal fun MixSettings.treatment(progress: Float, incoming: Boolean, swap: Float = .5f): AudioTreatment {
    val x = progress.coerceIn(0f, 1f)
    val phase = if (incoming) x else 1f - x
    val t = (1 - 2 * phase).coerceAtLeast(0f)
    val sweep = t * t * (3 - 2 * t)
    val low = filter == MixFilter.LowBoth || if (incoming)
        filter == MixFilter.LowIncoming || filter == MixFilter.Split else filter == MixFilter.LowOutgoing
    val high = filter == MixFilter.HighBoth || if (incoming)
        filter == MixFilter.HighIncoming else filter == MixFilter.HighOutgoing || filter == MixFilter.Split
    val three = eq == MixEq.ThreeBands
    val gain = curve.gain(x, incoming)
    val central = eq == MixEq.BassSwap || three
    val highGain = if (three) sin(PI * (phase + .065 * sin(2 * PI * phase)) / 2).toFloat() else 1f
    return AudioTreatment(
        gain = gain,
        bass = when {
            eq == MixEq.None -> 1f
            (eq == MixEq.BassStart || x >= swap) != incoming -> 0f
            central && curve == MixCurve.Smooth -> 1f / max(.5f, gain)
            else -> 1f
        },
        mid = when {
            three && curve != MixCurve.Smooth -> MixCurve.Smooth.gain(phase, true)
            curve == MixCurve.Overlap && (eq == MixEq.BassStart || eq == MixEq.BassSwap) ->
                1f - .24f * sin(PI * x).toFloat()
            else -> 1f
        },
        high = if (three && curve == MixCurve.Smooth) highGain / max(.000001f, gain) else highGain,
        sweep = if (low) sweep else if (high) -sweep else 0f,
        send = if (incoming || effect == MixEffect.None) 0f else max(0f, 2 * x - 1)
    )
}

// Timing is in decoded source frames. Media3 applies playback speed downstream.
internal data class MixWindow(val settings: MixSettings, val incoming: Boolean, val bpm: Int?,
    val startMs: Long, val durationMs: Long, val speed: Float = 1f, val balance: Float = 0f)

internal class BeatLoop(rate: Int, private val channels: Int, periodMs: Double, origin: Long = 0) {
    private val search = min((rate * .08).toInt(), (periodMs * rate / 4000).toInt())
    private val initial = origin
    private var pickup = 0L
    private var found = false
    private val period = periodMs * rate / 1000
    private val seam = min((rate * .006).toInt(), (period / 8).toInt())
    private val audio = FloatArray((ceil(period).toInt() + search + 1) * channels)
    private var cycle = 0L
    private var start = 0L
    private var end = period.roundToLong()
    private var weight = 0f

    fun sample(position: Long, channel: Int, input: Float): Float {
        val frame = position - initial
        if (!found && frame < search && abs(input) > .035f) {
            found = true
            pickup = max(0L, frame - seam / 2)
            end += pickup
        }
        if (frame >= end) {
            start = end - pickup
            cycle++
            end = pickup + ((cycle + 1) * period).roundToLong()
        }
        val index = (frame - start).toInt() * channels + channel
        if (cycle == 0L) audio[index] = input
        // Fade before the boundary, never over the first attack of the next beat.
        if (channel == 0) weight = if (end - frame > seam) 1f else
            (.5 - .5 * cos(PI * (end - frame - 1) / seam)).toFloat()
        val before = pickup - (end - frame)
        val prior = if (weight < 1f && before >= 0) audio[before.toInt() * channels + channel] else 0f
        return audio[index] * weight + prior * (1f - weight)
    }
}

internal class PcmTreatment(private val rate: Int, private val channels: Int) {
    private val low = FloatArray(channels)
    private val low2 = FloatArray(channels)
    private val middle = FloatArray(channels)
    private val first = FloatArray(channels)
    private val second = FloatArray(channels)
    private val bassPole = coefficient(175.0)
    private val midPole = coefficient(1800.0)
    private val smooth = coefficient(20.0)
    private var gain = 1f
    private var bass = 1f
    private var target = AudioTreatment()
    private var pole = 1f
    private var loop: BeatLoop? = null
    private var configured: MixWindow? = null
    private var plan: MixWindow? = null
    private var elapsed = 0L
    private var refresh = false
    private var length = 0L
    private var swap = .5f
    private val bassSmooth = coefficient(80.0)
    private var edge = 1f
    private var fx: Reflections? = null
    private var finished = false
    private var tail: Reflections? = null

    fun receiveTail(value: Reflections?) { tail = value }
    fun detach(): Reflections? = fx.also { fx = null }

    fun configure(window: MixWindow?, sourceFrame: Long) {
        if (window == configured) return
        configured = window
        finished = false
        edge = 1f
        pole = 1f
        plan = window
        loop = null
        fx = null
        target = AudioTreatment()
        if (window == null) return
        elapsed = sourceFrame - window.startMs * rate / 1000
        refresh = true
        length = (window.durationMs * window.speed.toDouble() * rate / 1000).roundToLong().coerceAtLeast(1)
        val settings = window.settings
        val beatLength = beatMs(window.bpm)
        val center = window.durationMs * .5
        val change = if (settings.syncTempo && center >= beatLength)
            (round(center / beatLength) * beatLength).coerceIn(beatLength, window.durationMs - beatLength)
            else center
        swap = ((change - 6) / window.durationMs).toFloat()
        if (window.incoming) {
            gain = 0f
            bass = 0f
        } else {
            val beat = beatMs(window.bpm)
            if (settings.loopBeats > 0 && settings.loopBeats * beat < window.durationMs)
                loop = BeatLoop(rate, channels, settings.loopBeats * beat, max(0L, elapsed))
            if (settings.effect != MixEffect.None)
                fx = Reflections(rate, channels, settings, beat)
        }
    }

    private fun update() {
        val window = plan ?: return
        if (elapsed < 0) return
        if (elapsed >= length) {
            target = if (window.incoming) AudioTreatment() else AudioTreatment(gain = 0f)
            plan = null
            loop = null
            if (!window.incoming) { gain = 0f; finished = true }
            return
        }
        if (refresh || elapsed % 64 == 0L) {
            refresh = false
            val x = elapsed.toFloat() / length
            target = window.settings.treatment(x, window.incoming, swap)
            if (window.balance != 0f) {
                val trim = exp(window.balance * sin(PI * x)).toFloat()
                target = target.copy(gain = target.gain * (if (window.incoming) 1 / trim else trim))
            }
            val amount = target.sweep.toDouble()
            pole = coefficient(if (amount >= 0) 18000 * (150.0 / 18000).pow(amount) else 25 * 100.0.pow(-amount))
        }
        if (!window.incoming) edge = min(1f, (length - elapsed - 1) / (.004f * rate))
    }

    fun process(input: Float, channel: Int): Float {
        if (channel == 0) {
            update()
            if (plan == null) edge = 1f
            gain += smooth * (target.gain - gain)
            bass += bassSmooth * (target.bass - bass)
        }
        if ((elapsed < -rate / 20 || configured == null && gain == 1f && bass == 1f) && tail == null) {
            if (channel == channels - 1) elapsed++
            return input
        }
        val sample = if (elapsed >= 0) loop?.sample(elapsed, channel, input) ?: input else input
        low[channel] += bassPole * (sample - low[channel])
        val upper = sample - low[channel]
        low2[channel] += bassPole * (upper - low2[channel])
        val body = upper - low2[channel]
        middle[channel] += midPole * (body - middle[channel])
        val eq = (sample - body) * bass + middle[channel] * target.mid + (body - middle[channel]) * target.high
        val highPass = target.sweep < 0
        first[channel] += pole * (eq - first[channel])
        val stage = if (highPass) eq - first[channel] else first[channel]
        second[channel] += pole * (stage - second[channel])
        val filtered = if (highPass) stage - second[channel] else second[channel]
        val dry = eq + (filtered - eq) * min(1f, abs(target.sweep) * 12)
        val wet = if (finished || elapsed < 0) 0f else fx?.process(upper * target.send, channel) ?: 0f
        val residual = tail?.drain(rate, channels, channel) ?: 0f
        if (channel == channels - 1) {
            elapsed++
            if (tail?.done == true) tail = null
        }
        val sum = dry * gain * edge + wet + residual
        return if (abs(sum) <= .88f) sum else sign(sum) * (.88f + .12f * tanh((abs(sum) - .88f) / .12f))
    }

    private fun coefficient(hz: Double) = (1 - exp(-2 * PI * hz / rate)).toFloat()
}
