package app.espresso.mixer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.io.File

@OptIn(UnstableApi::class)
internal suspend fun playMixPreview(
    context: Context,
    audio: DesktopMixAudio,
    first: Track,
    second: Track,
    settings: MixSettings,
    incomingSpeed: Double,
    bpm: Int?,
    outgoingSpeed: Double,
    progress: (Float) -> Unit,
) {
    val (firstDuration, secondDuration) = audio.durations(first, second)
    val window = settings.desktopWindow(firstDuration, secondDuration, bpm, incomingSpeed, outgoingSpeed, audition = true)
    require(window.overlap > 0 || settings.curve == MixCurve.None && window.lead + window.tail > 0) { "Los puntos elegidos no dejan suficiente audio para la transición." }
    val file = File.createTempFile("mix-preview-", ".wav", context.cacheDir)
    try {
        audio.render(first, second, settings, bpm, window, audition = true, file)
        val player = mixPlayer(context)
        try {
            player.setMediaSource(audio.wave(file))
            player.prepare()
            player.play()
            withTimeout(window.lead + window.overlap + window.tail + 15_000) {
                while (player.playWhenReady && player.playbackState != Player.STATE_ENDED) {
                    player.playerError?.let { throw it }
                    progress((player.currentPosition - window.lead).toFloat() / window.overlap.coerceAtLeast(1))
                    delay(10)
                }
            }
        } finally {
            player.release()
        }
    } finally {
        file.delete()
    }
}

private fun mixAudioAttributes() = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

@OptIn(UnstableApi::class)
internal fun mixPlayer(context: Context): ExoPlayer = ExoPlayer.Builder(context).build().apply {
    setAudioAttributes(mixAudioAttributes(), true)
    setHandleAudioBecomingNoisy(true)
}

internal fun formatMixPlaybackError(track: Track, error: PlaybackException): String {
    val detail = error.cause?.message?.takeUnless { "://" in it }
    return "No se pudo reproducir «${track.title}» (${error.errorCodeName})." +
        (detail?.let { " $it" } ?: "")
}

internal class MixSeekException : IllegalStateException("La fuente no permite saltar al fragmento seleccionado.")
