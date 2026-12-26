package app.espresso.mixer

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopMixRendererTest {
    @Test
    fun tempoDisambiguatesDottedPulsesWithoutSpeedingUpSlowMusic() {
        fun pulse(i: Int, period: Int) = if (i % period < 3) 1.0 else 0.0
        val slow = List(2400) { pulse(it, 87) }
        assertEquals(69, estimateBeat(slow, 0f, 100)?.first)
        val syncopated = List(2400) { pulse(it, 87) + .95 * pulse(it, 58) }
        assertEquals(103, estimateBeat(syncopated, 0f, 100)?.first)
        assertEquals(350.0, MixTrackTiming(8000, 120, -150.0).snap(0.0, 8000.0), .01)
    }

    @Test
    fun movingAnIdenticalRhythmLaterPreservesTheLocalGrid() {
        val envelope = List(2400) { if (it % 58 < 3) 1.0 else 0.0 }
        fun snap(start: Int): Double {
            val (bpm, phase) = requireNotNull(estimateBeat(envelope, start.toFloat(), 100))
            val offset = start * 1000.0
            return MixTrackTiming(300000, bpm, phase).snap(offset + 11600, 300000.0) - offset
        }
        assertEquals(snap(0), snap(168), .01)
    }

    @Test
    fun playlistRenderReturnsToNativeLevelAtBothSplices() {
        val track = MixPcm(0, FloatArray(MIX_SAMPLE_RATE * 4) { .5f })
        val window = DesktopMixWindow(100, 0, 1000, 100, 100, 1.0, 1.0)
        val output = DesktopMixRenderer.render(
            track, track, MixSettings(curve = MixCurve.Linear), 120, window, audition = false,
        ) {}
        assertEquals(.5f, output.first(), .00001f)
        assertEquals(.5f * MIX_GAIN, output[MIX_SAMPLE_RATE], .00001f)
        assertEquals(.5f, output.last(), .00001f)
    }

    @Test
    fun overlapEndsTheDryDeckAtTheSelectedBoundary() {
        val outgoing = MixPcm(0, FloatArray(MIX_SAMPLE_RATE * 4) { .5f })
        val incoming = MixPcm(0, FloatArray(MIX_SAMPLE_RATE * 4))
        val window = DesktopMixWindow(100, 0, 1000, 100, 100, 1.0, 1.0)
        val output = DesktopMixRenderer.render(
            outgoing, incoming, MixSettings(curve = MixCurve.Overlap), 103, window, audition = false,
        ) {}
        val boundary = MIX_SAMPLE_RATE * 11 / 10 * 2
        assertEquals(.5f * MIX_GAIN, output[boundary - 12000], .00001f)
        assertTrue(output[boundary - 500] in 0f..0.01f)
        assertEquals(0f, output[boundary - 2], .00001f)
        assertEquals(0f, output[boundary], .00001f)
    }

    @Test
    fun eightBarAutomationSuppressesIncomingBassUntilTheMidpoint() {
        val take = MixTrackTiming(210_000, 103)
        val (settings, bpm, window) = MixSettings(automatic = true).desktopPlan(take, take, audition = true)
        assertEquals(8, settings.advanced.bars)
        assertEquals(18_641L, window.overlap)
        val mixWindow = window.copy(startA = 0, startB = 0, lead = 0, tail = 0)
        val duration = window.overlap / 1000.0
        val samples = (duration * MIX_SAMPLE_RATE).toInt() * 2 + 2
        fun render(frequency: Int, curve: MixCurve): FloatArray {
            val incoming = FloatArray(samples) { i ->
                (.25 * sin(2 * PI * frequency * (i / 2) / MIX_SAMPLE_RATE)).toFloat()
            }
            return DesktopMixRenderer.render(MixPcm(0, FloatArray(samples)), MixPcm(0, incoming),
                settings.copy(curve = curve), bpm, mixWindow, audition = false) {}
        }

        fun level(output: FloatArray, progress: Double): Double {
            val center = (duration * progress * MIX_SAMPLE_RATE).toInt()
            val meanSquare = (center - 2205 until center + 2205).sumOf { i ->
                val sample = output[2 * i].toDouble()
                sample * sample
            } / 4410
            return 20 * log10(sqrt(meanSquare) / (.25 * MIX_GAIN / sqrt(2.0)))
        }

        val bass = render(80, MixCurve.Overlap)
        val upperBass = render(140, MixCurve.Overlap)
        val mids = render(1000, MixCurve.Overlap)
        val ramp = render(1000, MixCurve.RampCut)
        assertTrue("80 Hz before the handoff", level(bass, .25) < -35)
        assertTrue("140 Hz just before the handoff", level(upperBass, .48) < -18)
        assertEquals(0.0, level(bass, .55), .2)
        assertEquals(0.0, level(upperBass, .55), .2)
        // Preserve early instrumental detail and open gradually to the handoff.
        assertTrue(level(mids, .125) in -16.0..-13.0)
        assertTrue(level(mids, .25) in -6.0..-3.0)
        assertTrue(level(ramp, .125) in -34.0..-30.0)
        assertEquals(-5.2, level(ramp, .55), .2)
    }

    @Test
    fun automationKeepsTheWindowsRampSeparateFromFilterAndBass() {
        val mix = MixSettings(curve = MixCurve.RampCut, eq = MixEq.BassSwap, filter = MixFilter.LowIncoming)
        assertEquals(.25, mix.volumeGain(true, .25, 103, 18_641), 0.0)
        assertEquals(1.0, mix.volumeGain(false, .99, 103, 18_641), 0.0)
        assertEquals(0.0, mix.volumeGain(false, .995, 103, 18_641), 0.0)
        assertEquals(.48847, mix.filterAmount(true, .25), .001)
        assertEquals(0.0, mix.bassGain(true, .499), 0.0)
        assertEquals(1.0, mix.bassGain(true, .5), 0.0)
        assertEquals(.75, MixSettings(eq = MixEq.BassLong).bassGain(true, .75), 0.0)
        assertEquals(.5, MixSettings(eq = MixEq.BassFast).bassGain(true, .45), .0001)
    }

    @Test
    fun oneBarModesCompleteTheirHandoffAfterTheFirstBar() {
        val fade = MixSettings(curve = MixCurve.BarFade)
        val overlap = MixSettings(curve = MixCurve.BarOverlap)
        assertEquals(.5, fade.volumeGain(true, .125, 120, 8000), 0.0)
        assertEquals(1.0, fade.volumeGain(true, .25, 120, 8000), 0.0)
        assertEquals(1.0, overlap.volumeGain(true, 0.0, 120, 8000), 0.0)
        assertEquals(1.0, overlap.volumeGain(false, .249, 120, 8000), 0.0)
        assertEquals(0.0, overlap.volumeGain(false, .25, 120, 8000), 0.0)
    }

    @Test
    fun threeBandFadeKeepsPowerThroughTheHandoff() {
        for (frequency in listOf(50, 1000, 6500)) {
            val n = MIX_SAMPLE_RATE * 4
            val left = FloatArray(2 * n)
            val right = FloatArray(2 * n)
            for (frame in 0 until n) {
                val value = (.2 * sin(2 * PI * frequency * frame / MIX_SAMPLE_RATE)).toFloat()
                left[frame * 2] = value
                right[frame * 2 + 1] = value
            }
            val output = DesktopMixRenderer.render(MixPcm(0, left), MixPcm(0, right),
                MixSettings(eq = MixEq.ThreeBands), 120, DesktopMixWindow(0, 0, 4000, 0, 0, 1.0, 1.0), true) {}
            fun power(start: Int) = (start until start + 7056).sumOf { output[it].toDouble() * output[it] }
            assertEquals(0.0, 10 * log10(power(172872) / power(13230)), .5)
        }
    }

    @Test
    fun effectCapturesOnlyTheLastSubdivisionAndReleasesAtTheCut() {
        val overlap = MixSettings(curve = MixCurve.Overlap, eq = MixEq.BassEnd, filter = MixFilter.LowIncoming)
        assertEquals(0.0, overlap.bassGain(true, .99), 0.0)
        check(overlap.midGain(false, .2) > overlap.copy(filter = MixFilter.None).midGain(false, .2))
        assertEquals(0.0, MixEffect.Echo.send(7.7, 8.0, .5), 0.0)
        assertEquals(1.0, MixEffect.Echo.send(7.7, 8.0, .75), 0.0)
        assertEquals(1.0, MixEffect.Echo.send(7.9, 8.0, .5), 0.0)
        assertEquals(0.0, MixEffect.Echo.send(8.0, 8.0, .5), 0.0)
        assertEquals(0.0, MixEffect.ReverbMid.send(4.1, 8.0, .5), 0.0)
    }

    @Test
    fun echoRepeatsAndDecayAreConfigurable() {
        val impulse = FloatArray(6 * MIX_SAMPLE_RATE)
        val hit = MIX_SAMPLE_RATE * 2 - 800
        impulse[hit * 2] = .6f
        val settings = MixSettings(curve = MixCurve.Overlap, effect = MixEffect.Echo,
            echoRepeats = 2, echoFeedback = 25, effectLevel = 40)
        val output = DesktopMixRenderer.render(MixPcm(0, impulse), MixPcm(0, FloatArray(impulse.size)),
            settings, 120, DesktopMixWindow(0, 0, 2000, 0, 1000, 1.0, 1.0), true) {}
        assertEquals(.24f, output[(hit + MIX_SAMPLE_RATE / 4) * 2], .01f)
        assertEquals(.06f, output[(hit + MIX_SAMPLE_RATE / 2) * 2 + 1], .01f)
        assertEquals(0f, output[(hit + MIX_SAMPLE_RATE * 3 / 4) * 2], 0f)
        assertEquals(2.2, settings.copy(effect = MixEffect.Reverb, reverbSeconds = 2.2).tailSeconds(.5), 0.0)
    }

    @Test
    fun cutEchoUsesTheWindowsSendJustBeforeTheCut() {
        val impulseFrame = MIX_SAMPLE_RATE * 19 / 10
        val echoFrame = impulseFrame + MIX_SAMPLE_RATE / 4
        val outgoing = FloatArray(MIX_SAMPLE_RATE * 6).apply { this[2 * impulseFrame] = .5f }
        val output = DesktopMixRenderer.render(
            MixPcm(0, outgoing), MixPcm(0, FloatArray(outgoing.size)),
            MixSettings(curve = MixCurve.CutFadeIn, effect = MixEffect.EchoHalfCut),
            120, DesktopMixWindow(0, 0, 2000, 0, 500, 1.0, 1.0), audition = false,
        ) {}
        assertEquals(.5 * MIX_GAIN, output[2 * impulseFrame].toDouble(), .000001)
        assertEquals(.5 * .3, output[2 * echoFrame].toDouble(), .000001)
    }
}
