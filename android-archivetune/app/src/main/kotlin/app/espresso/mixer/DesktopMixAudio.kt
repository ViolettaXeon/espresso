package app.espresso.mixer

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal const val RENDERED_MIX_MEDIA_ID = "espresso-rendered-mix"

@OptIn(UnstableApi::class)
internal class DesktopMixAudio(
    private val context: Context,
    private val online: MediaSource.Factory?,
    private val dataSource: DataSource.Factory?,
) {
    private val local = DefaultMediaSourceFactory(context)
    private fun source(track: Track) = if (track.videoId == null) local else checkNotNull(online)

    fun mediaSource(track: Track, start: Long, end: Long?): MediaSource {
        if (start == 0L && end == null) return source(track).createMediaSource(track.toMixMediaItem())
        val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(start).apply {
            end?.let { setEndPositionMs(it) }
        }.build()
        return source(track).createMediaSource(track.toMixMediaItem().buildUpon()
            .setClippingConfiguration(clipping).build())
    }

    private suspend fun <T> seekable(track: Track, block: suspend (Track) -> T): T = try {
        block(track)
    } catch (error: MixSeekException) {
        val id = track.videoId ?: throw error
        val factory = dataSource ?: throw error
        withOnlineMixFile(context, factory, id) { uri ->
            block(track.copy(uri = uri.toString(), videoId = null))
        }
    }

    suspend fun duration(track: Track): Long = withTimeout(25_000) {
        val player = ExoPlayer.Builder(context).build()
        try {
            player.setMediaSource(mediaSource(track, 0, null))
            player.prepare()
            while (player.duration <= 0) {
                player.playerError?.let { throw it }
                delay(20)
            }
            player.duration
        } finally {
            player.release()
        }
    }

    suspend fun durations(a: Track, b: Track): Pair<Long, Long> = coroutineScope {
        val first = async { duration(a) }
        val second = async { duration(b) }
        first.await() to second.await()
    }

    suspend fun render(
        a: Track,
        b: Track,
        settings: MixSettings,
        bpm: Int?,
        window: DesktopMixWindow,
        audition: Boolean,
        file: File,
    ) = coroutineScope {
        val (startA, startB, overlap, lead, _, speedA, _) = window
        val beat = 60_000.0 / settings.mixTempo(bpm)
        val loop = settings.advanced.loopBeats * beat
        val playedA = if (loop > 0 && loop < overlap) loop + 6 else overlap.toDouble()
        // WSOLA can inspect adjacent grains outside the selected audio.
        val outgoing = async {
            if (lead + overlap == 0L) MixPcm(0, FloatArray(0))
            else seekable(a) { capture(it, startA - lead, startA + (playedA * speedA).roundToLong() + 65) }
        }
        val incoming = async {
            if (overlap + window.tail == 0L) MixPcm(0, FloatArray(0))
            else seekable(b) { capture(it, (startB - lead).coerceAtLeast(0), window.endB + 65) }
        }
        val pcmA = outgoing.await()
        val pcmB = incoming.await()
        withContext(Dispatchers.Default) {
            val cancel = currentCoroutineContext()
            val samples = DesktopMixRenderer.render(pcmA, pcmB, settings, bpm, window, audition, cancel::ensureActive)
            writeWave(file, samples, cancel::ensureActive)
        }
    }

    fun wave(file: File): MediaSource = local.createMediaSource(
        MediaItem.Builder().setUri(Uri.fromFile(file)).setMediaId(RENDERED_MIX_MEDIA_ID).build(),
    )

    private suspend fun capture(track: Track, start: Long, end: Long): MixPcm {
        val capture = StereoCapture(start, end)
        val player = ExoPlayer.Builder(context, pcmCaptureRenderers(context, capture::add)).build()
        try {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
            player.setMediaSource(mediaSource(track, 0L, null), start)
            player.prepare()
            player.play()
            val timelineWindow = Timeline.Window()
            val startedAt = SystemClock.elapsedRealtime()
            while (!capture.complete && player.playbackState != Player.STATE_ENDED) {
                player.playerError?.let { throw it }
                val duration = player.duration
                if (duration > start && end >= duration && capture.reachedTrackEnd(duration)) break
                val lastProgress = maxOf(startedAt, capture.lastFrameTimeMs)
                check(SystemClock.elapsedRealtime() - lastProgress < 25_000) {
                    "La pista «${track.title}» dejó de entregar audio durante la preparación de la mezcla."
                }
                val timeline = player.currentTimeline
                if (start > 0 && !timeline.isEmpty && !timeline.getWindow(0, timelineWindow).isPlaceholder &&
                    !player.isCurrentMediaItemSeekable) throw MixSeekException()
                delay(10)
            }
            return capture.build(minOf(end, player.duration.takeIf { it > 0 } ?: end))
        } finally {
            player.release()
        }
    }
}

internal fun MixSettings.desktopWindow(
    durationA: Long,
    durationB: Long,
    bpmA: Int?,
    speedB: Double,
    speedA: Double,
    cursor: Long = 0,
    audition: Boolean,
): DesktopMixWindow {
    val startB = incomingStartMs().coerceIn(0, durationB)
    val requested = durationMs(bpmA).coerceIn(0, 60_000)
    val overlap = minOf(
        playbackOverlapMs(requested, durationA, durationB - startB, speedA, speedB),
        ((durationA - cursor).coerceAtLeast(0) / speedA).toLong(),
    )
    val sourceLength = (overlap.toDouble() * speedA).roundToLong().coerceAtMost(durationA - cursor)
    val startA = (outgoingEndMs(durationA, overlap, speedA) - sourceLength).coerceIn(cursor, durationA - sourceLength)
    val effectTail = if (overlap > 0) (effect.tailSeconds(60.0 / mixTempo(bpmA)) * 1000).roundToLong() else 0L
    val after = if (audition) maxOf(2_000, effectTail) else effectTail
    val available = (durationB - startB - (overlap.toDouble() * speedB).roundToLong()).coerceAtLeast(0)
    return DesktopMixWindow(startA, startB, overlap, if (audition) minOf(5_000, startA) else 0L,
        minOf(after, available), speedA, speedB)
}

// Map timestamped decoder output onto the desktop's 44.1 kHz stereo frame clock.
private class StereoCapture(private val startMs: Long, private val endMs: Long) {
    private var rate = 0
    private var firstNative = 0L
    private var endNative = 0L
    private var filled = 0
    private var writtenFrom = Int.MAX_VALUE
    @Volatile var lastFrameTimeMs = 0L
        private set
    private var samples = FloatArray(0)
    @Volatile var complete = false
        private set

    @Synchronized
    fun add(input: ByteBuffer, sampleRate: Int, channels: Int, floatPcm: Boolean, presentationUs: Long) {
        if (complete) return
        if (rate == 0) {
            rate = sampleRate
            firstNative = startMs * rate / 1000
            endNative = (endMs * rate + 999) / 1000 + 1
            samples = FloatArray((endNative - firstNative).toInt() * 2)
        }
        check(rate == sampleRate && channels > 0) { "Cambió el formato PCM durante la transición." }
        val pcm = input.duplicate().order(ByteOrder.nativeOrder())
        val bytes = channels * if (floatPcm) 4 else 2
        val frames = pcm.remaining() / bytes
        val start = (presentationUs * rate / 1_000_000.0).roundToLong()
        val skip = (firstNative - start).coerceIn(0L, frames.toLong()).toInt()
        pcm.position(pcm.position() + skip * bytes)
        val first = start + skip
        var frame = first
        while (pcm.remaining() >= bytes && frame < endNative) {
            val index = (frame++ - firstNative).toInt()
            val left = if (floatPcm) pcm.float else pcm.short / 32768f
            val right = if (channels == 1) left else if (floatPcm) pcm.float else pcm.short / 32768f
            pcm.position(pcm.position() + (channels - 2).coerceAtLeast(0) * bytes / channels)
            samples[index * 2] = left
            samples[index * 2 + 1] = right
        }
        if (frame > first) {
            writtenFrom = minOf(writtenFrom, (first - firstNative).toInt())
            val capturedFrames = (frame - firstNative).toInt()
            if (capturedFrames > filled) {
                filled = capturedFrames
                lastFrameTimeMs = SystemClock.elapsedRealtime()
            }
        }
        complete = frame >= endNative
    }

    // An end-of-file request includes decoder lookahead. Stop once the actual track
    // ends, including sources whose last PCM buffer arrives before the reported EOS.
    @Synchronized
    fun reachedTrackEnd(durationMs: Long): Boolean {
        if (filled == 0) return false
        val capturedEndMs = (firstNative + filled) * 1000 / rate
        return capturedEndMs >= durationMs ||
            capturedEndMs >= durationMs - 25 && SystemClock.elapsedRealtime() - lastFrameTimeMs > 250
    }

    @Synchronized
    fun build(expectedEndMs: Long): MixPcm {
        if (filled == 0 || writtenFrom > rate / 40 ||
            firstNative + filled < (expectedEndMs - 120) * rate / 1000) throw MixSeekException()
        val first = (startMs * MIX_SAMPLE_RATE / 1000.0).roundToInt()
        if (rate == MIX_SAMPLE_RATE && first == firstNative.toInt() && filled * 2 == samples.size) {
            return MixPcm(first, samples)
        }
        val last = ((firstNative + filled) * MIX_SAMPLE_RATE.toDouble() / rate).roundToInt()
        val output = FloatArray((last - first).coerceAtLeast(0) * 2)
        for (i in output.indices step 2) {
            val native = (first + i / 2) * rate.toDouble() / MIX_SAMPLE_RATE - firstNative
            val frame = native.toInt().coerceIn(0, filled - 1)
            val next = (frame + 1).coerceAtMost(filled - 1)
            val mix = (native - frame).coerceIn(0.0, 1.0).toFloat()
            for (channel in 0..1) {
                val a = samples[frame * 2 + channel]
                val b = samples[next * 2 + channel]
                output[i + channel] = a + (b - a) * mix
            }
        }
        return MixPcm(first, output)
    }
}

private fun writeWave(file: File, samples: FloatArray, checkActive: () -> Unit) {
    val size = samples.size * 2
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray())
    header.putInt(16).putShort(1).putShort(2).putInt(MIX_SAMPLE_RATE)
    header.putInt(MIX_SAMPLE_RATE * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(size)
    file.outputStream().buffered().use { output ->
        output.write(header.array())
        val block = ByteArray(16_384)
        val samplesPerBlock = block.size / 2
        for (start in samples.indices step samplesPerBlock) {
            checkActive()
            val count = minOf(samplesPerBlock, samples.size - start)
            for (index in 0 until count) {
                val value = (samples[start + index] * 32768).roundToInt().coerceIn(-32768, 32767)
                block[index * 2] = value.toByte()
                block[index * 2 + 1] = (value ushr 8).toByte()
            }
            output.write(block, 0, count * 2)
        }
    }
}
