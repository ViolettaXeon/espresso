package app.espresso.mixer

import androidx.media3.exoplayer.source.MediaSource
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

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
)

@OptIn(UnstableApi::class)
class MixPreview(context: Context, source: MediaSource.Factory?) : AutoCloseable {
    private val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    private val outgoingProcessor = TransitionAudioProcessor()
    private val incomingProcessor = TransitionAudioProcessor()
    private val outgoing = transitionPlayer(context, outgoingProcessor, source).apply {
        setAudioAttributes(audio, true)
        setHandleAudioBecomingNoisy(true)
    }
    private val incoming = transitionPlayer(context, incomingProcessor, source).apply {
        setAudioAttributes(audio, false)
        setHandleAudioBecomingNoisy(true)
    }

    suspend fun play(first: Track, second: Track, settings: MixSettings, incomingSpeed: Float, bpm: Int?, outgoingSpeed: Float = 1f, progress: (Float) -> Unit) {
        try {
            val startIncoming = settings.playbackGains(0f, bpm).second
            outgoingProcessor.treatment = AudioTreatment()
            incomingProcessor.treatment = settings.treatment(0f, true, bpm, dryGain = startIncoming)
            outgoing.volume = 0f
            incoming.volume = 0f
            outgoing.setMediaItem(first.toMixMediaItem())
            incoming.setMediaItem(second.toMixMediaItem())
            outgoing.prepare()
            incoming.prepare()
            awaitReady(first, second)

            val requested = settings.durationMs(bpm).coerceAtLeast(500)
            val start = settings.incomingStartMs()
            val overlap = settings.playbackOverlapMs(requested, outgoing.duration, incoming.duration - start, outgoingSpeed, incomingSpeed)
            val end = settings.outgoingEndMs(outgoing.duration, overlap, outgoingSpeed)
            require(overlap >= 500) { "Los puntos elegidos no dejan suficiente audio para la transición." }
            val sourceLength = (overlap * outgoingSpeed).toLong()
            val sourceStart = end - sourceLength
            val timing = MixPreviewTiming(sourceStart)
            if ((sourceStart > 0 && !outgoing.isCurrentMediaItemSeekable) ||
                (start > 0 && !incoming.isCurrentMediaItemSeekable)) throw MixSeekException()
            outgoingProcessor.previewAutomation = MixPreviewAutomation(settings, bpm, false, sourceStart, overlap, outgoingSpeed)
            incomingProcessor.previewAutomation = MixPreviewAutomation(settings, bpm, true, start, overlap, incomingSpeed)
            outgoing.seekTo(timing.previewStartMs)
            incoming.seekTo(start)
            incoming.setPlaybackSpeed(incomingSpeed)
            awaitReady(first, second)
            if (kotlin.math.abs(outgoing.currentPosition - timing.previewStartMs) >= 1_000 ||
                kotlin.math.abs(incoming.currentPosition - start) >= 1_000) throw MixSeekException()

            outgoing.volume = 1f
            // During the lead-in only the outgoing deck is playing, at its original speed.
            if (timing.leadInMs > 0) {
                progress(timing.leadInProgress(timing.previewStartMs, sourceLength))
                outgoing.play()
                withTimeout(timing.leadInMs + 15_000L) {
                    while (outgoing.currentPosition < sourceStart) {
                        checkDecks(first, second)
                        check(outgoing.playbackState != Player.STATE_ENDED) {
                            "La pista de salida terminó antes del punto de mezcla."
                        }
                        progress(timing.leadInProgress(outgoing.currentPosition, sourceLength))
                        delay(10)
                    }
                }
            }

            outgoing.setPlaybackSpeed(outgoingSpeed)
            incoming.volume = 1f
            progress(0f)
            outgoing.play()
            incoming.play()

            withTimeout(overlap + 15_000L) {
                while (outgoing.playWhenReady && incoming.playWhenReady) {
                    checkDecks(first, second)
                    if (outgoing.playbackState == Player.STATE_ENDED || incoming.playbackState == Player.STATE_ENDED) break
                    if (outgoing.playbackState == Player.STATE_BUFFERING ||
                        incoming.playbackState == Player.STATE_BUFFERING) {
                        outgoing.pause()
                        incoming.pause()
                        awaitReady(first, second)
                        outgoing.play()
                        incoming.play()
                    }
                    val elapsed = ((outgoing.currentPosition - sourceStart) / outgoingSpeed)
                        .toLong().coerceIn(0L, overlap)
                    if (elapsed >= overlap) break
                    val fraction = elapsed.toFloat() / overlap
                    progress(fraction)
                    delay(10)
                }
            }

            outgoing.stop()
            incomingProcessor.treatment = AudioTreatment()
            incomingProcessor.previewAutomation = null
            incoming.setPlaybackSpeed(1f)
            val tailStart = incoming.currentPosition
            val tailEnd = minOf(incoming.duration, tailStart + 2_000L)
            progress(1f)
            withTimeout(12_000L) {
                while (incoming.playWhenReady && incoming.playbackState != Player.STATE_ENDED &&
                    incoming.currentPosition < tailEnd) {
                    checkDecks(first, second)
                    progress(1f + (incoming.currentPosition - tailStart).coerceAtLeast(0L).toFloat() / overlap)
                    delay(20)
                }
            }
        } finally {
            outgoing.stop()
            incoming.stop()
        }
    }

    private fun checkDecks(first: Track, second: Track) {
        outgoing.playerError?.let { throw IllegalStateException(formatMixPlaybackError(first, it), it) }
        incoming.playerError?.let { throw IllegalStateException(formatMixPlaybackError(second, it), it) }
    }

    private suspend fun awaitReady(first: Track, second: Track) = withTimeout(30_000) {
        while (outgoing.playbackState != Player.STATE_READY || incoming.playbackState != Player.STATE_READY) {
            checkDecks(first, second)
            delay(20)
        }
        require(outgoing.duration > 0 && incoming.duration > 0) { "No se pudo leer la duración de las pistas." }
    }

    override fun close() {
        outgoing.release()
        incoming.release()
    }
}

internal fun formatMixPlaybackError(track: Track, error: PlaybackException): String {
    val detail = error.cause?.message?.takeUnless { "://" in it }
    return "No se pudo reproducir «${track.title}» (${error.errorCodeName})." +
        (detail?.let { " $it" } ?: "")
}

internal class MixSeekException : IllegalStateException("La fuente no permite saltar al fragmento seleccionado.")
