package app.espresso.mixer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay

@OptIn(UnstableApi::class)
internal class MixedPlaylist(context: Context, val items: List<Track>) : AutoCloseable {
    private val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    private val processors = List(2) { TransitionAudioProcessor() }
    private val players = processors.mapIndexed { index, processor ->
        transitionPlayer(context, processor).apply {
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
        active.setMediaItem(MediaItem.fromUri(items[position].uri))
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
        analysisFor: (Int) -> AudioAnalysis?,
        repeat: () -> Boolean,
        changed: () -> Unit,
        failed: () -> Unit
    ) {
        while (true) {
            val upcoming = if (index < items.lastIndex) index + 1 else if (repeat()) 0 else -1
            if (active.playerError != null) {
                active.pause()
                resetUpcoming()
                failed()
                return
            }
            if (upcoming < 0) {
                if (preparedIndex >= 0) resetUpcoming()
                delay(100)
                continue
            }
            val analysis = analysisFor(index)
            val bpm = analysis?.bpm
            val settings = settingsFor(index, upcoming)
            val cue = settings.incomingMs(analysisFor(upcoming))
            val balance = settings.balance(analysis, analysisFor(upcoming))
            if (preparedIndex != upcoming) {
                resetUpcoming()
                preparedIndex = upcoming
                next.volume = 0f
                processor(next).window = MixWindow(settings, true, bpm, cue,
                    settings.durationMs(bpm), speedFor(index, upcoming, settings), balance)
                next.setMediaItem(MediaItem.fromUri(items[upcoming].uri), cue)
                next.setPlaybackSpeed(speedFor(index, upcoming, settings))
                next.prepare()
            }

            if (active.playWhenReady && active.playbackState == Player.STATE_ENDED) {
                if (next.playbackState == Player.STATE_READY) handOff(upcoming, changed)
                else if (next.playerError != null || next.playbackState == Player.STATE_ENDED) {
                    playAt(upcoming)
                    changed()
                }
            } else if (active.isPlaying && next.playbackState == Player.STATE_READY && next.playerError == null) {
                val speed = speedFor(index, upcoming, settings)
                if (fadeStart == null && next.playbackParameters.speed != speed) next.setPlaybackSpeed(speed)
                if (fadeStart != null && !next.playWhenReady) next.play()
                if (fadeStart == null && processor(next).window?.startMs != cue) {
                    processor(next).window = MixWindow(settings, true, bpm, cue, settings.durationMs(bpm), speed, balance)
                    next.seekTo(cue)
                    delay(10)
                    continue
                }
                val limit = active.duration - settings.outgoingOffset * 1000L
                val available = ((next.duration - next.currentPosition) / next.playbackParameters.speed).toLong()
                val length = minOf(settings.durationMs(bpm), limit, available)
                val end = if (length >= 500) settings.endMs(active.duration, length, analysis) else limit
                if (fadeStart == null && length >= 500) {
                    processor(active).window = MixWindow(settings, false, bpm, end - length, length, balance = balance)
                    processor(next).window = MixWindow(settings, true, bpm, cue, length, speed, balance)
                }
                val position = active.currentPosition
                if (fadeStart == null && active.duration > 0 && next.duration > 0 && length >= 500 &&
                    position >= end - length && position < end) {
                    fadeStart = end - length
                    fadeDuration = length
                    next.volume = MIX_GAIN
                    next.play()
                }
                fadeStart?.let { start ->
                    val fraction = ((position - start).toFloat() / fadeDuration).coerceIn(0f, 1f)
                    if (fraction >= 1f) handOff(upcoming, changed)
                }
            } else if (fadeStart != null && (next.playerError != null ||
                    next.playbackState == Player.STATE_ENDED || !active.playWhenReady && next.playWhenReady)) {
                resetUpcoming()
            } else if (fadeStart != null && !active.isPlaying && next.isPlaying) {
                next.pause()
            }
            val untilMix = processor(active).window?.startMs?.minus(active.currentPosition)
            delay(if (fadeStart != null || untilMix != null && untilMix in 0..200) 10 else 50)
        }
    }

    private fun handOff(position: Int, changed: () -> Unit) {
        val outgoing = active
        active = next
        index = position
        preparedIndex = -1
        fadeStart = null
        // Keep the incoming decoder and output open across the hand-off.
        processor(active).continueEffectsFrom(processor(outgoing))
        outgoing.stop()
        processor(outgoing).clearMix()
        processor(active).window = null
        outgoing.setAudioAttributes(audio, false)
        active.setAudioAttributes(audio, true)
        active.volume = MIX_GAIN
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
        processor(active).clearMix()
        processor(next).clearMix()
        active.volume = MIX_GAIN
        active.setPlaybackSpeed(1f)
    }

    override fun close() {
        players.forEach { it.release() }
    }
}
