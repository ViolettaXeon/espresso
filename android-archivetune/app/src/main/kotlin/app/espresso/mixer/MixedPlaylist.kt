package app.espresso.mixer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.io.File

@OptIn(UnstableApi::class)
internal class MixedPlaylist(
    private val context: Context,
    val items: List<Track>,
    private val audio: DesktopMixAudio,
) : AutoCloseable {
    private data class Segment(val track: Int, val source: MediaSource, val rendered: File? = null)

    val active = mixPlayer(context).apply {
        volume = MIX_GAIN
        addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                volume = if (mediaItem?.mediaId == RENDERED_MIX_MEDIA_ID) 1f else MIX_GAIN
            }
        })
    }
    private val segments = mutableListOf<Segment>()
    private val durations = mutableMapOf<Int, Long>()
    private val timings = mutableMapOf<Int, MixTrackTiming>()
    private var generation = 0
    private var requestedTrack = 0
    private var requestedStart = 0L
    var index = 0
        private set

    fun playAt(position: Int) = reset(position, 0, true)

    private fun reset(position: Int, start: Long, playing: Boolean) {
        generation++
        index = position
        requestedTrack = position
        requestedStart = start
        active.stop()
        active.clearMediaItems()
        segments.forEach { it.rendered?.delete() }
        segments.clear()
        active.playWhenReady = playing
    }

    fun pauseOrResume() {
        if (active.playbackState == Player.STATE_ENDED) playAt(index)
        else active.playWhenReady = !active.playWhenReady
    }

    fun seek(position: Long) = reset(index, position, active.playWhenReady)

    suspend fun run(
        settingsFor: (Int, Int) -> MixSettings,
        timingFor: suspend (Int) -> MixTrackTiming,
        repeat: () -> Boolean,
        changed: () -> Unit,
        skippedMix: () -> Unit,
        failed: (Track, PlaybackException) -> Unit,
    ) = coroutineScope {
        fun updateTrack() {
            segments.getOrNull(active.currentMediaItemIndex)?.let { segment ->
                if (segment.track != index) {
                    index = segment.track
                    changed()
                }
            }
        }

        var preparedGeneration = -1
        var nextTrack = requestedTrack
        var cursor = requestedStart
        var prepareAfterItem = 0
        while (true) {
            if (preparedGeneration != generation) {
                preparedGeneration = generation
                nextTrack = requestedTrack
                cursor = requestedStart
                prepareAfterItem = 0
            }
            val playingItem = active.currentMediaItemIndex
            updateTrack()
            active.playerError?.let {
                failed(items[index], it)
                return@coroutineScope
            }
            if (nextTrack == -1 && repeat() && active.playWhenReady && active.playbackState == Player.STATE_ENDED) {
                playAt(0)
                changed()
                continue
            }
            if (nextTrack == -1 || playingItem < prepareAfterItem) {
                delay(20)
                continue
            }

            val from = nextTrack
            val to = if (from < items.lastIndex) from + 1 else if (repeat()) 0 else -1
            val a = items[from]
            val plan = if (to >= 0) {
                val settings = settingsFor(from, to)
                val job = async { prepare(from, to, settings, timingFor, cursor) }
                while (!job.isCompleted && generation == preparedGeneration && active.playerError == null) {
                    updateTrack()
                    delay(20)
                }
                if (!job.isCompleted) {
                    job.cancel()
                    continue
                }
                job.await()
            } else null
            if (generation != preparedGeneration) {
                plan?.second?.delete()
                continue
            }
            if (plan == null && to >= 0) skippedMix()

            val obsolete = active.currentMediaItemIndex.coerceIn(0, segments.size)
            if (obsolete > 0) {
                active.removeMediaItems(0, obsolete)
                segments.take(obsolete).forEach { it.rendered?.delete() }
                segments.subList(0, obsolete).clear()
            }

            val preparedAt = segments.size
            val window = plan?.first
            val file = plan?.second
            val start = if (window == null) durations[from]?.let { minOf(it, cursor) } ?: cursor
                else minOf(cursor, window.startA)
            val newSegments = buildList {
                if (window == null || window.startA > start)
                    add(Segment(from, audio.mediaSource(a, start, window?.startA)))
                if (file != null) add(Segment(from, audio.wave(file), file))
            }
            if (newSegments.isNotEmpty()) {
                val hadMedia = segments.isNotEmpty()
                val endedWhileRendering = active.playbackState == Player.STATE_ENDED
                segments.addAll(newSegments)
                active.addMediaSources(newSegments.map { it.source })
                if (endedWhileRendering) active.seekToDefaultPosition(preparedAt)
                if (!hadMedia || active.playbackState == Player.STATE_IDLE) active.prepare()
                prepareAfterItem = preparedAt
            }
            nextTrack = to
            cursor = window?.endB ?: 0L
        }
    }

    private suspend fun prepare(
        from: Int,
        to: Int,
        settings: MixSettings,
        timingFor: suspend (Int) -> MixTrackTiming,
        cursor: Long,
    ): Pair<DesktopMixWindow, File?>? {
        var file: File? = null
        var ready = false
        try {
            val a = items[from]
            val b = items[to]
            val (durationA, durationB) = if (from in durations && to in durations)
                durations.getValue(from) to durations.getValue(to)
            else audio.durations(a, b).also {
                durations[from] = it.first
                durations[to] = it.second
            }
            val (timingA, timingB) = coroutineScope {
                val left = async { timings[from] ?: timingFor(from).also { timings[from] = it } }
                val right = async { timings[to] ?: timingFor(to).also { timings[to] = it } }
                left.await().copy(durationMs = durationA) to right.await().copy(durationMs = durationB)
            }
            val (resolved, bpm, window) = settings.desktopPlan(
                timingA, timingB, audition = false, cursor = cursor.coerceAtMost(durationA),
            )
            if (window.overlap > 0) {
                file = File.createTempFile("mix-playlist-", ".wav", context.cacheDir)
                audio.render(a, b, resolved, bpm, window, audition = false, file)
            }
            ready = true
            return window to file
        } catch (_: TimeoutCancellationException) {
            return null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return null
        } finally {
            if (!ready) file?.delete()
        }
    }

    override fun close() {
        active.release()
        segments.forEach { it.rendered?.delete() }
    }
}
