package app.espresso.mixer

import android.app.Application
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class Track(val uri: String, val title: String, val artist: String)
data class Playlist(val id: String, val title: String, val trackIds: List<String>)

class Library(application: Application) : AndroidViewModel(application), Player.Listener {
    private val context = application
    private val preferences = context.getSharedPreferences("library", 0)
    val player = ExoPlayer.Builder(context).build().apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        setHandleAudioBecomingNoisy(true)
        addListener(this@Library)
    }

    var tracks by mutableStateOf(readTracks())
        private set
    var playlists by mutableStateOf(readPlaylists())
        private set
    var current by mutableStateOf<Track?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var repeat by mutableStateOf(false)
        private set
    var importing by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    var previewProgress by mutableStateOf<Float?>(null)
        private set
    var previewError by mutableStateOf<String?>(null)
        private set
    private var previewJob: Job? = null
    private val analyzed = mutableMapOf<String, AudioAnalysis>()

    suspend fun analyze(track: Track): AudioAnalysis? {
        analyzed[track.uri]?.let { return it }
        val result = withContext(Dispatchers.IO) {
            withTimeoutOrNull(15_000) {
                try {
                    TempoAnalysis.read(context, Uri.parse(track.uri))
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
            }
        }
        if (result != null) analyzed[track.uri] = result
        return result
    }

    private fun mixKey(playlist: Playlist, first: Track, second: Track) =
        "mix:" + JSONArray(listOf(playlist.id, first.uri, second.uri)).toString()

    fun mixSettings(playlist: Playlist, first: Track, second: Track): MixSettings = runCatching {
        val saved = JSONObject(preferences.getString(mixKey(playlist, first, second), null) ?: "{}")
        MixSettings(
            saved.optInt("seconds", 8).coerceIn(1, 30),
            saved.optInt("outgoingOffset").coerceIn(0, 30),
            saved.optInt("incomingOffset").coerceIn(0, 30),
            MixCurve.valueOf(saved.optString("curve", MixCurve.Smooth.name)),
            saved.optBoolean("syncTempo", true)
        )
    }.getOrDefault(MixSettings())

    fun saveMix(playlist: Playlist, first: Track, second: Track, settings: MixSettings) {
        preferences.edit().putString(mixKey(playlist, first, second), JSONObject()
            .put("seconds", settings.seconds).put("outgoingOffset", settings.outgoingOffset)
            .put("incomingOffset", settings.incomingOffset).put("curve", settings.curve.name)
            .put("syncTempo", settings.syncTempo)
            .toString()).apply()
    }

    fun previewMix(first: Track, second: Track, settings: MixSettings) {
        player.pause()
        val previous = previewJob
        previewJob = viewModelScope.launch {
            previous?.cancelAndJoin()
            previewProgress = 0f
            previewError = null
            try {
                val speed = if (settings.syncTempo)
                    TempoAnalysis.matchingSpeed(analyzed[first.uri]?.bpm, analyzed[second.uri]?.bpm) else 1f
                MixPreview(context).use { preview -> preview.play(first, second, settings, speed) { previewProgress = it } }
            } catch (error: TimeoutCancellationException) {
                previewError = "La vista previa tardó demasiado en cargar."
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                previewError = error.message ?: "No se pudo reproducir la transición."
            } finally {
                previewProgress = null
            }
        }
    }

    fun stopMixPreview() {
        previewJob?.cancel()
        previewError = null
    }

    fun importAudio(uris: List<Uri>) {
        if (importing || uris.isEmpty()) return
        importing = true
        viewModelScope.launch {
            val existing = tracks.map { it.uri }.toSet()
            val candidates = uris.distinct().filter { it.toString() !in existing }
            val added = withContext(Dispatchers.IO) { candidates.mapNotNull(::readDocument) }
            tracks = tracks + added
            save()
            importing = false
            if (added.size < candidates.size) message = "No se pudieron importar algunos archivos."
        }
    }

    private fun readDocument(uri: Uri): Track? = runCatching {
        val resolver = context.contentResolver
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
        val metadata = MediaMetadataRetriever()
        try {
            metadata.setDataSource(context, uri)
            val title = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val artist = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            Track(uri.toString(), title?.takeIf(String::isNotBlank)
                ?: filename.substringBeforeLast('.').ifBlank { "Audio sin título" },
                artist?.takeIf(String::isNotBlank) ?: "Archivo local")
        } catch (error: Exception) {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            throw error
        } finally {
            metadata.release()
        }
    }.getOrNull()

    fun createPlaylist(title: String) {
        if (title.isBlank()) return
        playlists = playlists + Playlist(UUID.randomUUID().toString(), title.trim(), emptyList())
        save()
    }

    fun setPlaylistTracks(id: String, trackIds: List<String>) {
        playlists = playlists.map { if (it.id == id) it.copy(trackIds = trackIds) else it }
        save()
    }

    fun play(queue: List<Track>, index: Int = 0, shuffled: Boolean = false) {
        if (index !in queue.indices) return
        stopMixPreview()
        player.shuffleModeEnabled = shuffled
        player.setMediaItems(queue.map { track ->
            MediaItem.Builder().setUri(track.uri).setMediaId(track.uri)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist).build())
                .build()
        }, index, 0)
        player.prepare()
        player.play()
    }

    fun togglePlay() {
        stopMixPreview()
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        if (player.playWhenReady) player.pause() else player.play()
    }

    fun toggleShuffle() { player.shuffleModeEnabled = !shuffle }
    fun toggleRepeat() {
        player.repeatMode = if (repeat) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ALL
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { shuffle = shuffleModeEnabled }
    override fun onRepeatModeChanged(repeatMode: Int) { repeat = repeatMode != Player.REPEAT_MODE_OFF }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        current = tracks.firstOrNull { it.uri == mediaItem?.mediaId }
    }
    override fun onPlayerError(error: PlaybackException) {
        message = "No se pudo reproducir el archivo. Comprueba que siga disponible."
    }

    fun clearMessage() { message = null }

    private fun readTracks(): List<Track> = readArray("tracks") { item ->
        Track(item.getString("uri"), item.getString("title"), item.getString("artist"))
    }

    private fun readPlaylists(): List<Playlist> = readArray("playlists") { item ->
        val entries = item.getJSONArray("tracks")
        Playlist(item.getString("id"), item.getString("title"), List(entries.length(), entries::getString))
    }

    private fun <T> readArray(key: String, decode: (JSONObject) -> T): List<T> = runCatching {
        val array = JSONArray(preferences.getString(key, "[]"))
        List(array.length()) { decode(array.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun save() {
        preferences.edit().putString("tracks", JSONArray(tracks.map {
            JSONObject().put("uri", it.uri).put("title", it.title).put("artist", it.artist)
        }).toString()).putString("playlists", JSONArray(playlists.map {
            JSONObject().put("id", it.id).put("title", it.title).put("tracks", JSONArray(it.trackIds))
        }).toString()).apply()
    }

    override fun onCleared() { player.release() }
}
