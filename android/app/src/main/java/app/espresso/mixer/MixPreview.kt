package app.espresso.mixer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

@OptIn(UnstableApi::class)
class MixPreview(context: Context) : AutoCloseable {
    private val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    private val outgoingProcessor = TransitionAudioProcessor()
    private val incomingProcessor = TransitionAudioProcessor()
    private val outgoing = transitionPlayer(context, outgoingProcessor).apply {
        setAudioAttributes(audio, true)
        setHandleAudioBecomingNoisy(true)
    }
    private val incoming = transitionPlayer(context, incomingProcessor).apply {
        setAudioAttributes(audio, false)
        setHandleAudioBecomingNoisy(true)
    }

    suspend fun play(first: Track, second: Track, settings: MixSettings, incomingSpeed: Float, firstAnalysis: AudioAnalysis?,
        secondAnalysis: AudioAnalysis?, progress: (Float) -> Unit) {
        try {
            outgoing.volume = 0f
            incoming.volume = 0f
            outgoing.setMediaItem(MediaItem.fromUri(first.uri))
            incoming.setMediaItem(MediaItem.fromUri(second.uri))
            outgoing.prepare()
            incoming.prepare()
            awaitReady()

            val bpm = firstAnalysis?.bpm
            val start = settings.incomingMs(secondAnalysis)
            val overlap = minOf(settings.durationMs(bpm), outgoing.duration - settings.outgoingOffset * 1000L, ((incoming.duration - start) / incomingSpeed).toLong())
            val end = settings.endMs(outgoing.duration, overlap, firstAnalysis)
            require(overlap >= 500) { "Los puntos elegidos no dejan suficiente audio para la transición." }
            val balance = settings.balance(firstAnalysis, secondAnalysis)
            outgoingProcessor.window = MixWindow(settings, false, bpm, end - overlap, overlap, balance = balance)
            incomingProcessor.window = MixWindow(settings, true, bpm, start, overlap, incomingSpeed, balance)
            outgoing.seekTo(end - overlap)
            incoming.seekTo(start)
            incoming.setPlaybackSpeed(incomingSpeed)
            awaitReady()
            var elapsed = 0L
            outgoing.volume = MIX_GAIN
            incoming.volume = MIX_GAIN
            outgoing.play()
            incoming.play()

            withTimeout(overlap + 15_000) {
                while (elapsed < overlap && outgoing.playWhenReady && incoming.playWhenReady) {
                    outgoing.playerError?.let { throw it }
                    incoming.playerError?.let { throw it }
                    if (outgoing.playbackState == Player.STATE_ENDED || incoming.playbackState == Player.STATE_ENDED) break
                    elapsed = (outgoing.currentPosition - (end - overlap)).coerceIn(0, overlap)
                    val fraction = elapsed.toFloat() / overlap
                    progress(fraction)
                    delay(15)
                }
            }
            incomingProcessor.continueEffectsFrom(outgoingProcessor)
            outgoing.pause()
            incoming.setPlaybackSpeed(1f)
            progress(1f)
            val tail = when (settings.effect) {
                MixEffect.None -> 0L
                MixEffect.Reverb -> (settings.reverbSeconds * 1000).toLong()
                MixEffect.Echo -> (settings.echoRepeats * .5 * beatMs(bpm)).toLong()
                MixEffect.EchoThreeQuarters -> (settings.echoRepeats * .75 * beatMs(bpm)).toLong()
            }
            if (tail > 0) delay(minOf(tail + 250L, (incoming.duration - incoming.currentPosition).coerceAtLeast(0)))
        } finally {
            outgoing.stop()
            incoming.stop()
        }
    }

    private suspend fun awaitReady() = withTimeout(15_000) {
        while (outgoing.playbackState != Player.STATE_READY || incoming.playbackState != Player.STATE_READY) {
            outgoing.playerError?.let { throw it }
            incoming.playerError?.let { throw it }
            delay(20)
        }
        require(outgoing.duration > 0 && incoming.duration > 0) { "No se pudo leer la duración de las pistas." }
    }

    override fun close() {
        outgoing.release()
        incoming.release()
    }
}
