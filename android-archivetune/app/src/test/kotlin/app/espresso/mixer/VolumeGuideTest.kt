package app.espresso.mixer

import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeGuideTest {
    @Test
    fun overlapDisplaysTwoFlatGuidesAndKeepsBothGainsAtUnity() {
        val overlap = MixSettings(curve = MixCurve.Overlap)
        assertEquals(
            listOf(VolumePoint(0f, 0f), VolumePoint(0f, 1f), VolumePoint(1f, 1f), VolumePoint(1f, 1f)),
            overlap.volumeGuide(true, 120, 4000),
        )
        assertEquals(
            listOf(VolumePoint(0f, 1f), VolumePoint(0f, 1f), VolumePoint(1f, 1f), VolumePoint(1f, 0f)),
            overlap.volumeGuide(false, 120, 4000),
        )
        assertEquals(1.0, overlap.volumeGain(true, .25, 120, 4000), 0.0)
    }

    @Test
    fun smoothGuidesHaveTheMeasuredCurveAtTheCenter() {
        val smooth = MixSettings(curve = MixCurve.Smooth)
        for (incoming in listOf(false, true)) {
            val points = smooth.volumeGuide(incoming, 120, 4000)
            val right = points.indexOfFirst { it.position >= .5f }
            val start = points[right - 1]
            val end = points[right]
            val fraction = (.5f - start.position) / (end.position - start.position)
            val center = start.level + (end.level - start.level) * fraction
            assertEquals(.707107f, center, .005f)
            assertEquals(center.toDouble(), smooth.volumeGain(incoming, .5, 120, 4000), .0001)
        }
    }

    @Test
    fun cutsAndRampsUseTheCorrectEdgesAndHandoff() {
        val cut = MixSettings(curve = MixCurve.Cut)
        assertEquals(VolumePoint(.5f, 1f), cut.volumeGuide(true, 120, 4000)[2])
        assertEquals(VolumePoint(.5f, 1f), cut.volumeGuide(false, 120, 4000)[1])

        val fast = MixSettings(curve = MixCurve.FastExit)
        assertEquals(VolumePoint(.5f, 1f), fast.volumeGuide(false, 120, 4000)[1])
        val cutFadeIn = MixSettings(curve = MixCurve.CutFadeIn)
        assertEquals(VolumePoint(1f, 1f), cutFadeIn.volumeGuide(false, 120, 4000)[1])
        val bar = MixSettings(curve = MixCurve.BarFade)
        assertEquals(VolumePoint(.25f, 1f), bar.volumeGuide(true, 120, 8000)[1])
        assertEquals(
            listOf(VolumePoint(.25f, 1f), VolumePoint(.25f, 0f)),
            bar.volumeGuide(false, 120, 8000).subList(1, 3),
        )
    }
}
