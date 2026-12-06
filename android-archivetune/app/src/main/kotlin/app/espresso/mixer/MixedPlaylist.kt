package app.espresso.mixer

import androidx.media3.exoplayer.source.MediaSource
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import kotlin.math.cos

internal fun MixCurve.gains(fraction: Float): Pair<Float, Float> = when (this) {
    MixCurve.Smooth -> {
        val incoming = ((1 - cos(fraction * Math.PI)) / 2).toFloat()
        (1f - incoming) to incoming
    }
    MixCurve.Linear -> (1f - fraction) to fraction
    MixCurve.Overlap, MixCurve.BarOverlap -> (if (fraction < 1f) 1f else 0f) to 1f
    MixCurve.Custom -> MixEnvelopes.Crossfade.outgoing.at(fraction) to MixEnvelopes.Crossfade.incoming.at(fraction)
    MixCurve.FadeInOut -> minOf(1f, (1 - fraction) * 2) to minOf(1f, fraction * 2)
    MixCurve.CutFadeOut -> minOf(1f, (1 - fraction) * 2) to 1f
    MixCurve.CutFadeIn, MixCurve.BarFade -> (if (fraction < 1f) 1f else 0f) to minOf(1f, fraction * 2)
    MixCurve.FastExit -> (1f - (fraction - .6f).coerceAtLeast(0f) / .4f).coerceAtLeast(0f) to minOf(1f, fraction * 2)
    MixCurve.Cut, MixCurve.None -> if (fraction < .5f) 1f to 0f else 0f to 1f
}

@OptIn(UnstableApi::class)
internal class MixedPlaylist(context: Context, val items: List<Track>, source: MediaSource.Factory?) : AutoCloseable {
    private val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    private val processors = List(2) { TransitionAudioProcessor() }
    private val players = processors.mapIndexed { index, processor ->
        transitionPlayer(context, processor, source).apply {
            setAudioAttributes(audio, index == 0)
            setHandleAudioBecomingNoisy(true)
        }
    }
    var active = players[0]
        private set
    private val next get() = players.first { it !== active }
    private fun processor(player: ExoPlayer) = processors[players.indexOf(player)]
    var index = 0
        private set
    private var preparedIndex = -1
    private var fadeStart: Long? = null
    private var fadeDuration = 0L

    fun playAt(position: Int) {
        index = position
        resetUpcoming()
        active.setMediaItem(items[position].toMixMediaItem())
        active.prepare()
        active.play()
    }

    fun pauseOrResume() {
        if (active.playbackState == Player.STATE_ENDED) {
            playAt(index)
        } else if (active.playWhenReady) {
            active.pause()
            next.pause()
        } else {
            active.play()
            if (fadeStart != null) next.play()
        }
    }

    fun seek(position: Long) {
        if (fadeStart != null) resetUpcoming()
        active.seekTo(position)
    }

    suspend fun run(
        settingsFor: (Int, Int) -> MixSettings,
        speedFor: (Int, Int, MixSettings) -> Float,
        bpmFor: (Int) -> Int?,
        outgoingSpeedFor: (Int, MixSettings) -> Float,
        repeat: () -> Boolean,
        changed: () -> Unit,
        failed: (Track, PlaybackException) -> Unit
    ) {
        while (true) {
            val upcoming = if (index < items.lastIndex) index + 1 else if (repeat()) 0 else -1
            active.playerError?.let { error ->
                active.pause()
                resetUpcoming()
                failed(items[index], error)
                return
            }
            if (upcoming < 0) {
                if (preparedIndex >= 0) resetUpcoming()
                delay(100)
                continue
            }
            if (preparedIndex != upcoming) {
                resetUpcoming()
                preparedIndex = upcoming
                val settings = settingsFor(index, upcoming)
                next.volume = 0f
                val bpm = settings.advanced.bpmA.takeIf { it > 0 } ?: bpmFor(index)
                processor(next).treatment = settings.treatment(
                    0f, true, bpm, dryGain = settings.playbackGains(0f, bpm).second,
                )
                next.setMediaItem(items[upcoming].toMixMediaItem(), settings.incomingStartMs())
                next.setPlaybackSpeed(speedFor(index, upcoming, settings))
                next.prepare()
            }

            if (active.playWhenReady && active.playbackState == Player.STATE_ENDED) {
                if (next.playbackState == Player.STATE_READY && next.playerError == null) handOff(upcoming, changed)
                else if (next.playerError != null || next.playbackState == Player.STATE_ENDED) {
                    playAt(upcoming)
                    changed()
                }
            } else if (active.isPlaying && next.playbackState == Player.STATE_READY && next.playerError == null) {
                val settings = settingsFor(index, upcoming)
                val speed = speedFor(index, upcoming, settings)
                if (fadeStart == null && next.playbackParameters.speed != speed) next.setPlaybackSpeed(speed)
                if (fadeStart != null && !next.playWhenReady) next.play()
                val requested = settings.durationMs(settings.advanced.bpmA.takeIf { it > 0 } ?: bpmFor(index))
                val outgoingSpeed = outgoingSpeedFor(index, settings)
                val length = settings.playbackOverlapMs(
                    requested, active.duration, next.duration - next.currentPosition, outgoingSpeed, speed,
                )
                val end = settings.outgoingEndMs(active.duration, length, outgoingSpeed)
                val sourceLength = (length * outgoingSpeed).toLong()
                val position = active.currentPosition
                if (fadeStart == null && active.duration > 0 && next.duration > 0 && length >= 500 &&
                    position >= end - sourceLength && position < end) {
                    active.setPlaybackSpeed(outgoingSpeed)
                    fadeStart = position
                    fadeDuration = (end - position).coerceAtLeast(1)
                    next.play()
                }
                fadeStart?.let { start ->
                    val fraction = ((position - start).toFloat() / fadeDuration).coerceIn(0f, 1f)
                    val bpm = settings.advanced.bpmA.takeIf { it > 0 } ?: bpmFor(index)
                    val overlapMs = (fadeDuration / outgoingSpeed).toLong()
                    val (outgoing, incoming) = settings.playbackGains(fraction, bpm, overlapMs)
                    processor(active).treatment = settings.treatment(fraction, false, bpm, overlapMs, outgoingSpeed, outgoing)
                    processor(next).treatment = settings.treatment(fraction, true, bpm, overlapMs, speed, incoming)
                    active.volume = 1f
                    next.volume = 1f
                    if (fraction >= 1f) handOff(upcoming, changed)
                }
            } else if (fadeStart != null && (next.playerError != null ||
                    next.playbackState == Player.STATE_ENDED || !active.playWhenReady && next.playWhenReady)) {
                resetUpcoming()
            } else if (fadeStart != null && !active.isPlaying && next.isPlaying) {
                next.pause()
            }
            delay(25)
        }
    }

    private fun handOff(position: Int, changed: () -> Unit) {
        val outgoing = active
        active = next
        index = position
        preparedIndex = -1
        fadeStart = null
        // Keep the incoming decoder and output open across the hand-off.
        outgoing.stop()
        processor(active).treatment = AudioTreatment()
        outgoing.setAudioAttributes(audio, false)
        active.setAudioAttributes(audio, true)
        active.volume = 1f
        active.setPlaybackSpeed(1f)
        active.play()
        changed()
    }

    private fun resetUpcoming() {
        next.stop()
        next.clearMediaItems()
        next.setPlaybackSpeed(1f)
        preparedIndex = -1
        fadeStart = null
        processor(active).treatment = AudioTreatment()
        processor(next).treatment = AudioTreatment()
        active.volume = 1f
        active.setPlaybackSpeed(1f)
    }

    override fun close() {
        players.forEach { it.release() }
    }
}
