package app.espresso.mixer

import kotlin.math.*
import org.junit.Test

class TransitionTest {
    @Test fun settingsRoundTrip() {
        val mix = MixSettings(seconds = 5, extraMs = 200, loopBeats = 1, eq = MixEq.ThreeBands,
            filter = MixFilter.HighBoth, effect = MixEffect.EchoThreeQuarters, syncTempo = false)
        check(mix.toJson().mixSettings() == mix)
        check(org.json.JSONObject("{}").mixSettings() == MixSettings())
        val analysis = AudioAnalysis(120, emptyList(), 120)
        check(mix.incomingMs(analysis) == 0L)
        check(mix.copy(syncTempo = true).incomingMs(analysis) == 120L)
        check(mix.copy(syncTempo = true).endMs(10000, 4000, analysis) == 9620L)
    }

    @Test fun reverbDecaysAfterTheCut() {
        val a = PcmTreatment(44100, 2)
        val b = PcmTreatment(48000, 1)
        a.configure(MixWindow(MixSettings(effect = MixEffect.Reverb), false, 120, 0, 1000), 0)
        repeat(44100) {
            a.process(if (it == 44099) .8f else 0f, 0)
            a.process(0f, 1)
        }
        b.receiveTail(a.detach())
        var peak = 0f
        repeat(60000) { peak = max(peak, abs(b.process(0f, 0))) }
        check(peak > .001f && b.process(0f, 0) == 0f)
    }

    @Test fun controlsAreIndependent() {
        val mix = MixSettings(bars = 8, curve = MixCurve.Overlap, eq = MixEq.BassSwap, filter = MixFilter.LowIncoming)
        check(mix.durationMs(103) == 18641L)
        check(mix.copy(bars = 0, seconds = 5, extraMs = 200).durationMs(null) == 5200L)
        for (step in 0..100) {
            val x = step / 100f
            val a = mix.treatment(x, false)
            val b = mix.treatment(x, true)
            check(a.gain == 1f && b.gain == 1f && a.bass + b.bass == 1f)
            check(b.bass == if (step < 50) 0f else 1f)
            check(abs(MixCurve.Smooth.gain(x, true) + MixCurve.Smooth.gain(x, false) - 1f) < .0001f)
        }
        val eq = mix.copy(eq = MixEq.ThreeBands)
        check(eq.treatment(.4f, true).high > eq.treatment(.4f, true).mid)
        check(mix.copy(eq = MixEq.BassStart).treatment(0f, false).bass == 0f)
    }

    @Test fun repeatKeepsAttackAndTempo() {
        val period = 44100 * 60.0 / 127
        val loop = BeatLoop(44100, 2, beatMs(127))
        val beats = (0..12).map { (it * period).roundToLong() }.toSet()
        for (i in 0L..beats.last()) {
            check(loop.sample(i, 0, if (i == 0L) 1f else 0f) == if (i in beats) 1f else 0f)
            check(loop.sample(i, 1, 0f) == 0f)
        }
    }

    @Test fun outgoingBassIsRemoved() {
        val pcm = PcmTreatment(48000, 1)
        val mix = MixSettings(curve = MixCurve.Overlap, eq = MixEq.BassSwap)
        pcm.configure(MixWindow(mix, false, 120, 1000, 2000), 0)
        var peak = 0f
        for (i in 0 until 144000) {
            val y = pcm.process(.5f * sin(2 * PI * 50 * i / 48000).toFloat(), 0)
            if (i == 72240) check(y > .49f)
            if (i > 105600) peak = max(peak, abs(y))
        }
        check(peak < .05f)
    }

    @Test fun effectSurvivesHandOff() {
        for ((effect, delay) in listOf(MixEffect.Echo to 12000, MixEffect.EchoThreeQuarters to 18000)) {
            val a = PcmTreatment(48000, 1)
            val b = PcmTreatment(48000, 1)
            a.configure(MixWindow(MixSettings(eq = MixEq.ThreeBands, effect = effect), false, 120, 0, 1000), 0)
            repeat(48000) { a.process(if (it == 47000) .8f else 0f, 0) }
            b.receiveTail(a.detach())
            repeat(delay - 1000) { check(b.process(0f, 0) == 0f) }
            check(b.process(0f, 0) > .18f)
        }
    }
}
