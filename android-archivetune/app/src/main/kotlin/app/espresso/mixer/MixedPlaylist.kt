package app.espresso.mixer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.playback.queueEntryId
import java.io.File

@OptIn(UnstableApi::class)
internal class MixedPlaylist(
    private val context: Context,
    private val player: ExoPlayer,
    private val items: List<Track>,
    private val mediaItems: List<MediaItem>,
    private val audio: DesktopMixAudio,
) {
    private data class Rendered(val window: DesktopMixWindow, val file: File?)

    private val durations = mutableMapOf<Int, Long>()
    private val timings = mutableMapOf<Int, MixTrackTiming>()
    private val renderedFiles = mutableMapOf<Int, File>()

    private fun source(index: Int, start: Long = 0, end: Long? = null): MediaSource =
        audio.mediaSource(items[index], start, end, mediaItems[index])

    fun matchesQueue(): Boolean =
        player.mediaItemCount == mediaItems.size && mediaItems.indices.all(::matchesAt)

    private fun matchesAt(index: Int): Boolean =
        index in 0 until player.mediaItemCount &&
            player.getMediaItemAt(index).queueEntryId == mediaItems[index].queueEntryId

    fun prepareQueue(start: Int) {
        player.setMediaSources(items.indices.map { source(it) }, start, C.TIME_UNSET)
    }

    suspend fun run(
        start: Int,
        settingsFor: (Int, Int) -> MixSettings,
        timingFor: suspend (Int) -> MixTrackTiming,
        skippedMix: () -> Unit,
    ) {
        var cursor = 0L
        for (from in start until items.lastIndex) {
            if (!matchesQueue()) return
            // The selected song waits for its first transition. For later songs,
            // prepare one ahead and keep the native queue and its controls usable.
            while (from > start && player.currentMediaItemIndex < from - 1 && matchesAt(from)) {
                delay(250)
            }
            if (!matchesAt(from) || !matchesAt(from + 1)) return
            val canReplaceCurrent = player.playbackState == Player.STATE_IDLE &&
                player.currentMediaItemIndex == from && from == start
            if (!canReplaceCurrent && player.currentMediaItemIndex >= from) {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                cursor = 0
                continue
            }
            val plan = withTimeoutOrNull(30_000) {
                prepare(from, settingsFor(from, from + 1), timingFor, cursor)
            }
            if (!matchesAt(from) || !matchesAt(from + 1)) {
                plan?.file?.delete()
                return
            }
            val firstStillIdle = canReplaceCurrent && player.playbackState == Player.STATE_IDLE &&
                player.currentMediaItemIndex == from
            if (firstStillIdle || player.currentMediaItemIndex < from) {
                if (plan != null) {
                    val nextStart = plan.window.endB.coerceAtMost((durations.getValue(from + 1) - 1).coerceAtLeast(0))
                    val updated = listOf(transitionSource(from, cursor, plan), source(from + 1, nextStart))
                    if (firstStillIdle) {
                        val allSources = items.indices.map { index ->
                            when (index) {
                                from -> updated[0]
                                from + 1 -> updated[1]
                                else -> source(index)
                            }
                        }
                        player.setMediaSources(allSources, from, C.TIME_UNSET)
                    } else {
                        player.addMediaSources(from, updated)
                        player.removeMediaItems(from + 2, from + 4)
                    }
                    plan.file?.let { renderedFiles[from] = it }
                    cursor = nextStart
                } else {
                    skippedMix()
                    cursor = 0
                }
            } else {
                plan?.file?.delete()
                cursor = 0
            }
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
        }
        if (matchesAt(start) && player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    private fun transitionSource(index: Int, cursor: Long, rendered: Rendered): MediaSource {
        val (window, file) = rendered
        if (file == null) return source(index, cursor, window.startA.takeIf { it > cursor })
        val wrapper = ConcatenatingMediaSource2.Builder().setMediaItem(mediaItems[index])
        val leadStart = window.startA - window.lead
        val dryDuration = leadStart - cursor
        if (dryDuration > 0) wrapper.add(source(index, cursor, leadStart), dryDuration)
        wrapper.add(audio.wave(file), window.lead + window.overlap + window.tail)
        return wrapper.build()
    }

    private suspend fun prepare(
        from: Int,
        settings: MixSettings,
        timingFor: suspend (Int) -> MixTrackTiming,
        cursor: Long,
    ): Rendered? {
        val to = from + 1
        var file: File? = null
        var ready = false
        try {
            val a = items[from]
            val b = items[to]
            val (durationA, durationB) = coroutineScope {
                val first = async { durations[from] ?: audio.duration(a).also { durations[from] = it } }
                val second = async { durations[to] ?: audio.duration(b).also { durations[to] = it } }
                first.await() to second.await()
            }
            val (timingA, timingB) = coroutineScope {
                val left = async {
                    if (!settings.automatic && settings.advanced.bpmA > 0) {
                        MixTrackTiming(durationA, settings.advanced.bpmA)
                    } else timings[from] ?: timingFor(from).also { timings[from] = it }
                }
                val right = async {
                    if (!settings.automatic && (!settings.syncTempo || settings.advanced.bpmB > 0)) {
                        MixTrackTiming(durationB, settings.advanced.bpmB.takeIf { it > 0 })
                    } else timings[to] ?: timingFor(to).also { timings[to] = it }
                }
                left.await().copy(durationMs = durationA) to right.await().copy(durationMs = durationB)
            }
            val (resolved, bpm, window) = settings.desktopPlan(
                timingA, timingB, audition = false, cursor = cursor.coerceAtMost(durationA),
            )
            if (window.overlap > 0) {
                file = File.createTempFile("mix-playlist-", ".wav", context.cacheDir)
                audio.render(a, b, resolved, bpm, window, audition = false, file)
            } else if (window.startA <= cursor) {
                return null
            }
            ready = true
            return Rendered(window, file)
        } catch (_: TimeoutCancellationException) {
            return null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.w("EspressoMixer", "Could not render playlist transition", error)
            return null
        } finally {
            if (!ready) file?.delete()
        }
    }

    fun releaseDetachedFiles(force: Boolean = false) {
        if (renderedFiles.isEmpty()) return
        val attachedIds = if (force) emptySet() else (0 until player.mediaItemCount)
            .mapNotNullTo(mutableSetOf()) { player.getMediaItemAt(it).queueEntryId }
        val iterator = renderedFiles.iterator()
        while (iterator.hasNext()) {
            val (index, file) = iterator.next()
            val id = mediaItems[index].queueEntryId
            if (id !in attachedIds) {
                file.delete()
                iterator.remove()
            }
        }
    }

    fun hasRenderedFiles(): Boolean = renderedFiles.isNotEmpty()
}
