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
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.ensureActive

data class Track(
    val uri: String,
    val title: String,
    val artist: String,
    val filename: String = "",
    val artwork: String? = null
)
data class Playlist(val id: String, val title: String, val trackIds: List<String>)
data class PlayHistory(val track: Track, val times: Int)

class Library(application: Application) : AndroidViewModel(application), Player.Listener {
    private val context = application
    private val preferences = context.getSharedPreferences("library", 0)
    private val streamFallbacks = java.util.concurrent.ConcurrentHashMap<String, File>()
    private var streamRecovery: Job? = null
    private var recoveringTrack: String? = null
    private val casualPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(ResolvingDataSource.Factory(
            DefaultDataSource.Factory(context, OkHttpDataSource.Factory(Network.client))
        ) { request ->
            val id = request.uri.takeIf { it.scheme == "espresso-youtube" }?.lastPathSegment
            if (id == null) request else try {
                val cached = streamFallbacks[id]?.takeIf(File::isFile)
                request.withUri(if (cached != null) Uri.fromFile(cached)
                    else Uri.parse(runBlocking { YouTubePlayback.resolve(id).url }))
            } catch (error: Exception) {
                throw java.io.IOException("No se pudo resolver el audio de YouTube Music.", error)
            }
        }))
        .build().apply {
        setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        setHandleAudioBecomingNoisy(true)
        addListener(this@Library)
    }

    var player by mutableStateOf(casualPlayer)
        private set
    private var mixedPlaylist: MixedPlaylist? = null
    private var mixedJob: Job? = null
    var queue by mutableStateOf<List<Track>>(emptyList())
        private set
    var mixingPlaylist by mutableStateOf(false)
        private set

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

    internal var discovery by mutableStateOf<Discovery?>(null)
        private set
    internal var discoveryLoading by mutableStateOf(false)
        private set
    internal var discoveryError by mutableStateOf<String?>(null)
        private set
    private var lastDiscovery: Long? = null

    internal fun loadDiscovery(retry: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (discoveryLoading || (!retry && lastDiscovery?.let { now - it < 2 * 60 * 60 * 1000L } == true)) return
        lastDiscovery = now
        discoveryLoading = true
        discoveryError = null
        viewModelScope.launch {
            try {
                val result = withTimeoutOrNull(30_000) { MusicCatalog.discover() }
                if (result == null || result.empty) discoveryError = Network.connectionMessage(context)
                    ?: "YouTube Music no devolvió contenido. Inténtalo de nuevo."
                if (result != null && !result.empty) discovery = result
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                discoveryError = Network.connectionMessage(context) ?: Network.failureMessage(error, "YouTube Music")
                    ?: "No se pudo abrir YouTube Music. Inténtalo de nuevo."
            } finally {
                discoveryLoading = false
            }
        }
    }

    fun notify(message: String) { this.message = message }

    internal var audioDownloads by mutableStateOf<List<AudioDownload>>(emptyList())
        private set
    private var activeDownload: Job? = null
    private var activeDownloadId: String? = null
    internal val downloadingOnline get() = audioDownloads.any(AudioDownload::pending)

    internal fun playOnline(entry: MusicEntry) = playOnlineCollection(listOf(entry))

    internal fun playOnlineCollection(entries: List<MusicEntry>, shuffled: Boolean = false, start: Int = 0) {
        val songs = entries.filter(MusicEntry::playable)
        val queue = songs.map { entry ->
            downloadedTrack(entry) ?: Track("espresso-youtube:///${entry.id}", entry.title, entry.subtitle, artwork = entry.artwork)
        }
        if (queue.isNotEmpty()) play(queue, if (shuffled) queue.indices.random() else start.coerceIn(queue.indices), shuffled)
    }

    var sleepMinutes by mutableStateOf<Int?>(null)
        private set
    var history by mutableStateOf(readArray("playHistory") { item ->
        val track = Track(item.getString("uri"), item.getString("title"), item.getString("artist"),
            artwork = item.optString("artwork").ifBlank { null })
        PlayHistory(track, item.optInt("times", 1))
    })
        private set
    var favorites by mutableStateOf(preferences.getStringSet("favoriteTracks", emptySet()).orEmpty().toSet())
        private set
    private var lastRecordedUri: String? = null

    fun toggleFavorite(track: Track) {
        favorites = if (track.uri in favorites) favorites - track.uri else favorites + track.uri
        preferences.edit().putStringSet("favoriteTracks", favorites).apply()
    }

    private fun rememberPlayback() {
        val track = current ?: return
        if (track.uri == lastRecordedUri) return
        lastRecordedUri = track.uri
        val previous = history.firstOrNull { it.track.uri == track.uri }
        history = (listOf(PlayHistory(track, (previous?.times ?: 0) + 1)) +
            history.filterNot { it.track.uri == track.uri }).take(250)
        preferences.edit().putString("playHistory", JSONArray(history.map { item ->
            JSONObject().put("uri", item.track.uri).put("title", item.track.title)
                .put("artist", item.track.artist).put("artwork", item.track.artwork).put("times", item.times)
        }).toString()).apply()
    }

    fun downloaded(track: Track): Boolean =
        track.uri.startsWith(File(context.filesDir, "youtube-audio").toURI().toString())

    private var sleepJob: Job? = null

    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        sleepMinutes = minutes
        if (minutes == null) return
        sleepJob = viewModelScope.launch {
            delay(minutes * 60_000L)
            stopMixPreview()
            val mix = mixedPlaylist
            if (mix != null && player.playWhenReady) mix.pauseOrResume() else player.pause()
            sleepMinutes = null
            message = "La reproducción se pausó al terminar el temporizador."
        }
    }

    internal fun downloadOnline(entry: MusicEntry) = enqueueDownloads(listOf(entry))

    internal fun enqueueDownloads(entries: List<MusicEntry>) {
        val pending = audioDownloads.filter(AudioDownload::pending).map { it.entry.id }.toSet()
        val requested = entries.distinctBy(MusicEntry::id)
            .filter { it.playable && it.id !in pending && it.id != activeDownloadId && downloadedTrack(it) == null }
        if (requested.isEmpty()) return
        val ids = requested.map(MusicEntry::id).toSet()
        audioDownloads = audioDownloads.filterNot { it.entry.id in ids } +
            requested.map { AudioDownload(it, DownloadState.Queued) }
        startDownload()
    }

    internal fun cancelDownload(id: String) {
        val item = audioDownloads.firstOrNull { it.entry.id == id && it.pending } ?: return
        updateDownload(id, DownloadState.Cancelled)
        if (item.state == DownloadState.Downloading) activeDownload?.cancel()
    }

    internal fun cancelDownloads() {
        audioDownloads = audioDownloads.map { if (it.pending) it.copy(state = DownloadState.Cancelled) else it }
        activeDownload?.cancel()
    }

    private fun updateDownload(id: String, state: DownloadState, progress: Float? = null) {
        audioDownloads = audioDownloads.map { if (it.entry.id == id) it.copy(state = state, progress = progress) else it }
    }

    private fun startDownload() {
        if (activeDownload != null) return
        val entry = audioDownloads.firstOrNull { it.state == DownloadState.Queued }?.entry ?: return
        updateDownload(entry.id, DownloadState.Downloading)
        activeDownloadId = entry.id
        activeDownload = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val stream = YouTubePlayback.resolve(entry.id)
                val extension = if (stream.mime == "audio/mp4") "m4a" else "webm"
                val folder = File(context.filesDir, "youtube-audio")
                check(folder.isDirectory || folder.mkdirs())
                val file = File(folder, "${entry.id}.$extension")
                YouTubePlayback.download(stream, file) { done, total ->
                    withContext(Dispatchers.Main.immediate) {
                        val progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
                        updateDownload(entry.id, DownloadState.Downloading, progress)
                    }
                }
                tracks = tracks + Track(file.toURI().toString(), entry.title, entry.subtitle,
                    "${entry.title.take(100)}.$extension", entry.artwork)
                save()
                updateDownload(entry.id, DownloadState.Completed)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (audioDownloads.any { it.entry.id == entry.id && it.state == DownloadState.Downloading })
                    updateDownload(entry.id, DownloadState.Failed)
            } finally {
                activeDownload = null
                activeDownloadId = null
                if (viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.isActive == true) startDownload()
            }
        }
        activeDownload?.start()
    }

    private fun downloadedTrack(entry: MusicEntry): Track? {
        val folder = File(context.filesDir, "youtube-audio")
        return listOf("m4a", "webm").firstNotNullOfOrNull { extension ->
            val file = File(folder, "${entry.id}.$extension")
            if (file.isFile) tracks.firstOrNull { it.uri == file.toURI().toString() } else null
        }
    }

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

    fun mixSettings(playlist: Playlist, first: Track, second: Track): MixSettings =
        savedMix(playlist, first, second) ?: MixSettings()

    private fun savedMix(playlist: Playlist, first: Track, second: Track): MixSettings? = runCatching {
        preferences.getString(mixKey(playlist, first, second), null)?.let { JSONObject(it).mixSettings() }
    }.getOrNull()

    fun saveMix(playlist: Playlist, first: Track, second: Track, settings: MixSettings) {
        preferences.edit().putString(mixKey(playlist, first, second), settings.toJson().toString()).apply()
    }

    fun importProject(uri: Uri) {
        if (importing) return
        importing = true
        viewModelScope.launch {
            try {
                val available = tracks
                val (project, matches) = withContext(Dispatchers.IO) {
                    val document = context.contentResolver.openInputStream(uri)?.use { stream ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            ensureActive()
                            val read = stream.read(buffer)
                            if (read < 0) break
                            require(output.size() + read <= maxProjectBytes) { "El archivo de proyecto es demasiado grande." }
                            output.write(buffer, 0, read)
                        }
                        decodeLatteProject(output.toString(Charsets.UTF_8.name()))
                    } ?: error("No se pudo abrir el archivo de proyecto.")
                    val byFilename = available.groupBy { filename(it).lowercase() }
                    val resolved = document.tracks.associate { entry ->
                        val track = byFilename[entry.filename.lowercase()]?.singleOrNull()
                            ?: error("Importa una copia con un nombre único de «${entry.filename}» en Biblioteca.")
                        entry.id to track
                    }
                    require(resolved.values.distinctBy(Track::uri).size == resolved.size) {
                        "Esta playlist repite un archivo. Android admite una entrada por archivo en la misma lista."
                    }
                    document to resolved
                }

                val playlist = Playlist(UUID.randomUUID().toString(), project.title,
                    project.tracks.map { matches.getValue(it.id).uri })
                val editor = preferences.edit()
                for (mix in project.mixes) {
                    val key = mixKey(playlist, matches.getValue(mix.from), matches.getValue(mix.to))
                    editor.putString(key, mix.settings.toJson().toString())
                }
                playlists = playlists + playlist
                save(editor)
                message = if (project.windows && project.mixes.isNotEmpty())
                    "Playlist importada. Los ajustes avanzados de Windows se adaptaron a los controles disponibles en Android."
                else "Proyecto importado en Biblioteca."
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message = error.message ?: "No se pudo importar el proyecto."
            } finally {
                importing = false
            }
        }
    }

    fun exportProject(playlist: Playlist, uri: Uri) {
        if (importing) return
        importing = true
        viewModelScope.launch {
            try {
                val byUri = tracks.associateBy(Track::uri)
                val entries = playlist.trackIds.map(byUri::getValue)
                val ids = entries.associate { it.uri to UUID.randomUUID().toString() }
                require(entries.size <= 2_000) { "La playlist excede el límite de 2.000 pistas." }
                val mixPrefix = "mix:[\"${playlist.id}\","
                val mixes = preferences.all.mapNotNull { (key, value) ->
                    if (!key.startsWith(mixPrefix) || value !is String) return@mapNotNull null
                    val pair = JSONArray(key.removePrefix("mix:"))
                    val from = ids[pair.getString(1)] ?: return@mapNotNull null
                    val to = ids[pair.getString(2)] ?: return@mapNotNull null
                    ProjectMix(from, to, JSONObject(value).mixSettings())
                }
                require(mixes.size <= 2_000) { "El proyecto contiene demasiadas transiciones." }
                withContext(Dispatchers.IO) {
                    val files = entries.map { ProjectTrack(ids.getValue(it.uri), filename(it)) }
                    require(files.none { it.filename.isBlank() }) { "Hay archivos sin un nombre disponible." }
                    require(files.distinctBy { it.filename.lowercase() }.size == files.size) {
                        "El proyecto necesita un nombre de archivo distinto por pista."
                    }
                    val encoded = LatteProject(playlist.title, files, mixes).encode().toByteArray()
                    require(encoded.size <= maxProjectBytes) { "El proyecto excede el tamaño permitido." }
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(encoded) }
                        ?: error("No se pudo abrir el archivo de destino.")
                }
                message = "Proyecto guardado."
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message = error.message ?: "No se pudo guardar el proyecto."
            } finally {
                importing = false
            }
        }
    }

    private fun filename(track: Track): String =
        track.filename.ifBlank { documentFilename(Uri.parse(track.uri)) }

    private fun documentFilename(uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()

    fun previewMix(first: Track, second: Track, settings: MixSettings) {
        val mix = mixedPlaylist
        if (mix == null) player.pause() else if (player.playWhenReady) mix.pauseOrResume()
        val previous = previewJob
        previewJob = viewModelScope.launch {
            previous?.cancelAndJoin()
            previewProgress = 0f
            previewError = null
            try {
                val speed = if (settings.syncTempo)
                    TempoAnalysis.matchingSpeed(analyzed[first.uri]?.bpm, analyzed[second.uri]?.bpm) else 1f
                MixPreview(context).use { preview -> preview.play(first, second, settings, speed, analyzed[first.uri], analyzed[second.uri]) { previewProgress = it } }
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
        val filename = documentFilename(uri)
        val metadata = MediaMetadataRetriever()
        try {
            metadata.setDataSource(context, uri)
            val title = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val artist = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            Track(uri.toString(), title?.takeIf(String::isNotBlank)
                ?: filename.substringBeforeLast('.').ifBlank { "Audio sin título" },
                artist?.takeIf(String::isNotBlank) ?: "Archivo local", filename)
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
        startQueue(queue, index, shuffled)
    }

    private fun startQueue(queue: List<Track>, index: Int, shuffled: Boolean) {
        streamRecovery?.cancel()
        recoveringTrack = null
        stopMixPreview()
        stopMixedPlaylist()
        this.queue = queue
        lastRecordedUri = null
        player.shuffleModeEnabled = shuffled
        player.setMediaItems(queue.map { track ->
            MediaItem.Builder().setUri(track.uri).setMediaId(track.uri)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist).build())
                .build()
        }, index, 0)
        player.prepare()
        player.play()
    }

    fun playMixed(playlist: Playlist, entries: List<Track>) {
        if (entries.size < 2) return
        stopMixPreview()
        stopMixedPlaylist()
        casualPlayer.pause()
        casualPlayer.removeListener(this)
        queue = entries
        lastRecordedUri = null
        mixingPlaylist = true
        shuffle = false
        val mix = MixedPlaylist(context, entries)
        mixedPlaylist = mix
        mix.playAt(0)
        showMixPlayer(mix)
        val settings = entries.zipWithNext().associate { (from, to) ->
            (from.uri to to.uri) to mixSettings(playlist, from, to)
        }
        val tempoJob = viewModelScope.launch {
            for (track in entries) analyze(track)
        }
        mixedJob = viewModelScope.launch {
            try {
                mix.run(
                    settingsFor = { from, to -> settings[entries[from].uri to entries[to].uri] ?: MixSettings() },
                    speedFor = { from, to, config ->
                        if (config.syncTempo) TempoAnalysis.matchingSpeed(analyzed[entries[from].uri]?.bpm,
                            analyzed[entries[to].uri]?.bpm) else 1f
                    },
                    analysisFor = { index -> analyzed[entries[index].uri] },
                    repeat = { repeat },
                    changed = { showMixPlayer(mix) },
                    failed = { message = "No se pudo reproducir una pista de la mezcla." }
                )
            } finally {
                tempoJob.cancel()
            }
        }
    }

    private fun showMixPlayer(mix: MixedPlaylist) {
        if (player !== mix.active) {
            player.removeListener(this)
            player = mix.active
            player.addListener(this)
        }
        current = mix.items[mix.index]
        playing = player.isPlaying
        if (playing) rememberPlayback()
    }

    private fun stopMixedPlaylist() {
        val mix = mixedPlaylist ?: return
        mixedJob?.cancel()
        mixedPlaylist = null
        mixingPlaylist = false
        player.removeListener(this)
        mix.close()
        player = casualPlayer
        player.addListener(this)
        player.repeatMode = if (repeat) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
    }

    fun seekTo(position: Long) {
        mixedPlaylist?.seek(position) ?: player.seekTo(position)
    }

    fun skip(next: Boolean) {
        val mix = mixedPlaylist
        if (mix == null) {
            if (next) player.seekToNextMediaItem() else player.seekToPrevious()
            return
        }
        val destination = mix.index + if (next) 1 else -1
        if (destination in mix.items.indices || repeat) jumpToQueue(destination.mod(mix.items.size))
        else if (!next) seekTo(0)
    }

    fun jumpToQueue(index: Int) {
        if (index !in queue.indices) return
        stopMixPreview()
        mixedPlaylist?.let { mix ->
            mix.playAt(index)
            showMixPlayer(mix)
        } ?: player.seekToDefaultPosition(index)
    }

    fun togglePlay() {
        stopMixPreview()
        mixedPlaylist?.let { it.pauseOrResume(); return }
        if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
        if (player.playWhenReady) player.pause() else player.play()
    }

    fun toggleShuffle() { if (!mixingPlaylist) player.shuffleModeEnabled = !shuffle }
    fun toggleRepeat() {
        if (mixingPlaylist) repeat = !repeat
        else player.repeatMode = if (repeat) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ALL
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        playing = isPlaying
        if (isPlaying) rememberPlayback()
    }
    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { shuffle = shuffleModeEnabled }
    override fun onRepeatModeChanged(repeatMode: Int) { repeat = repeatMode != Player.REPEAT_MODE_OFF }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (mixingPlaylist) return
        current = queue.firstOrNull { it.uri == mediaItem?.mediaId }
        if (player.isPlaying) rememberPlayback()
    }
    override fun onPlayerError(error: PlaybackException) {
        val track = current
        val id = track?.uri?.takeIf { it.startsWith("espresso-youtube:///") }?.substringAfterLast('/')
        if (player === casualPlayer && id != null && streamFallbacks[id]?.isFile != true) {
            if (recoveringTrack == id) return
            streamRecovery?.cancel()
            recoveringTrack = id
            val index = player.currentMediaItemIndex
            val position = player.currentPosition
            val resume = player.playWhenReady
            streamRecovery = viewModelScope.launch {
                try {
                    val file = YouTubePlayback.bufferForPlayback(context.cacheDir, id)
                    streamFallbacks[id] = file
                    if (player === casualPlayer && current?.uri == track?.uri && player.currentMediaItemIndex == index) {
                        player.seekTo(index, position)
                        player.prepare()
                        player.playWhenReady = resume
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (current?.uri == track?.uri) message = Network.failureMessage(failure, "YouTube Music")
                        ?: "No se pudo reproducir esta canción en línea. Inténtalo de nuevo."
                } finally {
                    if (recoveringTrack == id) recoveringTrack = null
                }
            }
            return
        }
        message = Network.failureMessage(error, "YouTube Music")
            ?: "No se pudo reproducir el archivo. Comprueba que siga disponible."
    }

    fun clearMessage() { message = null }

    private fun readTracks(): List<Track> = readArray("tracks") { item ->
        Track(item.getString("uri"), item.getString("title"), item.getString("artist"), item.optString("filename"),
            item.optString("artwork").ifBlank { null })
    }

    private fun readPlaylists(): List<Playlist> = readArray("playlists") { item ->
        val entries = item.getJSONArray("tracks")
        Playlist(item.getString("id"), item.getString("title"), List(entries.length(), entries::getString))
    }

    private fun <T> readArray(key: String, decode: (JSONObject) -> T): List<T> = runCatching {
        val array = JSONArray(preferences.getString(key, "[]"))
        List(array.length()) { decode(array.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun save(editor: android.content.SharedPreferences.Editor = preferences.edit()) {
        editor.putString("tracks", JSONArray(tracks.map {
            JSONObject().put("uri", it.uri).put("title", it.title).put("artist", it.artist)
                .put("filename", it.filename).put("artwork", it.artwork)
        }).toString()).putString("playlists", JSONArray(playlists.map {
            JSONObject().put("id", it.id).put("title", it.title).put("tracks", JSONArray(it.trackIds))
        }).toString()).apply()
    }

    override fun onCleared() {
        stopMixedPlaylist()
        casualPlayer.release()
    }
}
