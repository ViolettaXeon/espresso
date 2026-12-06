package app.espresso.mixer

import androidx.media3.datasource.DataSource
import moe.rukamori.archivetune.db.MusicDatabase
import moe.rukamori.archivetune.db.entities.PlaylistEntity
import moe.rukamori.archivetune.db.entities.PlaylistSongMap
import moe.rukamori.archivetune.db.entities.SongEntity
import moe.rukamori.archivetune.db.entities.ArtistEntity
import moe.rukamori.archivetune.db.entities.SongArtistMap
import java.time.LocalDateTime
import android.app.Application
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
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
import kotlinx.coroutines.delay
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
    val artwork: String? = null,
    val videoId: String? = null,
    val duration: Int = -1
)
internal fun Track.toMixMediaItem(): MediaItem =
    MediaItem.Builder().setUri(videoId ?: uri).apply {
        videoId?.let { setMediaId(it).setCustomCacheKey(it) }
    }.build()

data class Playlist(val id: String, val title: String, val trackIds: List<String>)

class Library(application: Application) : AndroidViewModel(application), Player.Listener {
    private val context = application
    internal var mixMediaSource: androidx.media3.exoplayer.source.MediaSource.Factory? = null
    internal var playbackSource: DataSource.Factory? = null

    internal fun rememberLibraryMix(id: String, title: String, entries: List<Track>): Playlist {
        val mix = Playlist(id, title, entries.distinctBy(Track::uri).map(Track::uri))
        tracks = (entries + tracks).distinctBy(Track::uri)
        playlists = playlists.filterNot { it.id == id } + mix
        save()
        return mix
    }

    private val preferences = context.getSharedPreferences("library", 0)

    internal fun isMixEnabled(playlistId: String): Boolean =
        preferences.getBoolean("mix-enabled:$playlistId", false)

    internal fun setMixEnabled(playlistId: String, enabled: Boolean) {
        preferences.edit().putBoolean("mix-enabled:$playlistId", enabled).apply()
    }
    private val casualPlayer = ExoPlayer.Builder(context)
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

    var previewProgress by mutableStateOf<Float?>(null)
        private set
    var previewError by mutableStateOf<String?>(null)
        private set
    private var previewJob: Job? = null
    private val analyzed = mutableMapOf<String, AudioAnalysis>()
    private val waveformDiskCache = WaveformDiskCache(java.io.File(context.cacheDir, "mix-waveforms"))

    private val waveformWindows = object : LinkedHashMap<Triple<String, Int, Int>, AudioAnalysis>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<String, Int, Int>, AudioAnalysis>?): Boolean =
            size > 12
    }

    internal fun analyzedTempo(track: Track): Int? = analyzed[track.uri]?.bpm

    suspend fun analyze(track: Track): AudioAnalysis? =
        if (track.videoId == null) analyzeWindow(track, 0) else analyzed[track.uri]

    private val waveformFailures = androidx.compose.runtime.mutableStateMapOf<String, String>()

    internal fun waveformFailure(track: Track): String? = waveformFailures[track.uri]

    internal suspend fun analyzeWindow(
        track: Track,
        startSeconds: Int,
        windowSeconds: Int = 45,
        requestedStart: Float = startSeconds.toFloat(),
        requestedEnd: Float = (startSeconds + windowSeconds).toFloat(),
        onProgress: ((AudioAnalysis) -> Unit)? = null,
    ): AudioAnalysis? {
        waveformFailures.remove(track.uri)
        val trackIdentity = withContext(Dispatchers.IO) { waveformIdentity(track) }
        val identity = "$trackIdentity|$startSeconds|$windowSeconds"
        val key = Triple(identity, startSeconds, windowSeconds)
        waveformWindows.entries.firstOrNull { (cachedKey, analysis) ->
            cachedKey.first.startsWith("$trackIdentity|") && analysis.coversWaveform(requestedStart, requestedEnd)
        }?.key?.let { return waveformWindows[it] }
        val cached = withContext(Dispatchers.IO) {
            val window = waveformDiskCache.read(identity)
            if (window?.analysis?.coversWaveform(requestedStart, requestedEnd) == true) window
            else if (track.duration <= 600) {
                val legacyLength = if (track.duration > 0) track.duration + 5 else 605
                waveformDiskCache.read("$trackIdentity|0|$legacyLength")
                    ?.takeIf { it.analysis.coversWaveform(requestedStart, requestedEnd) } ?: window
            } else window
        }
        if (cached?.analysis?.coversWaveform(requestedStart, requestedEnd) == true) {
            rememberWaveform(track, key, cached.analysis)
            return cached.analysis
        }
        var partial = cached?.analysis
        partial?.let { onProgress?.invoke(it) }
        var checkpointAt = 0L
        var failure = "WAVE_TIMEOUT"
        val video = track.videoId
        val result = try {
            val analysis = withTimeoutOrNull(if (video == null) 25_000 else 18_000) {
                if (video == null) {
                    withContext(Dispatchers.IO) {
                        TempoAnalysis.read(context, Uri.parse(track.uri), startSeconds, windowSeconds)
                    }
                } else {
                    val source = checkNotNull(mixMediaSource) { "WAVE_SOURCE" }
                    analyzePlaybackWaveform(context, source, track, startSeconds, windowSeconds) { progress ->
                        if (progress.windowSeconds > (partial?.windowSeconds ?: 0f)) {
                            partial = progress
                            onProgress?.invoke(progress)
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (checkpointAt == 0L || now - checkpointAt >= 5_000L) {
                                checkpointAt = now
                                viewModelScope.launch(Dispatchers.IO) {
                                    waveformDiskCache.write(identity, WaveformDiskCache.Entry(progress, false))
                                }
                            }
                        }
                    }
                }
            }
            if (analysis != null && analysis.waveform.isEmpty()) failure = "WAVE_SILENT"
            analysis?.takeIf { it.waveform.isNotEmpty() }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            failure = when (error) {
                is PlaybackException -> error.errorCodeName
                else -> error.message?.takeIf { it.startsWith("WAVE_") } ?: "WAVE_DECODE"
            }
            android.util.Log.w("EspressoMixer", "Waveform analysis failed ($failure)", error)
            null
        }
        val usablePartial = partial?.takeIf { it.coversWaveform(requestedStart, requestedEnd) }
        val resolved = result ?: usablePartial ?: if (video == null) null else {
            try {
                val source = playbackSource
                if (source == null) null else withTimeoutOrNull(45_000) {
                    withContext(Dispatchers.IO) {
                        withOnlineMixFile(context, source, video) { uri ->
                            TempoAnalysis.read(context, uri, startSeconds, windowSeconds)
                        }
                    }
                }?.takeIf { it.waveform.isNotEmpty() }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("EspressoMixer", "Waveform file fallback failed", error)
                null
            }
        }
        if (resolved != null) {
            rememberWaveform(track, key, resolved)
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                waveformDiskCache.write(identity, WaveformDiskCache.Entry(resolved, true))
            }
        } else {
            waveformFailures[track.uri] = failure
        }
        return resolved ?: partial
    }

    private fun rememberWaveform(track: Track, key: Triple<String, Int, Int>, analysis: AudioAnalysis) {
        waveformWindows[key] = analysis
        if (analysis.bpm != null) analyzed.putIfAbsent(track.uri, AudioAnalysis(analysis.bpm, emptyList()))
    }

    private fun waveformIdentity(track: Track): String {
        val uri = Uri.parse(track.uri)
        val revision = when {
            track.videoId != null -> ""
            uri.scheme == "file" -> uri.path?.let { path ->
                val file = java.io.File(path)
                "${file.length()}:${file.lastModified()}"
            }.orEmpty()
            else -> runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use ""
                    val size = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    val modified = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    listOf(size, modified).joinToString(":") { index ->
                        if (index < 0 || cursor.isNull(index)) "" else cursor.getLong(index).toString()
                    }
                }.orEmpty()
            }.getOrDefault("")
        }
        return "${track.uri}|$revision|${track.duration}"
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

    fun importProject(uri: Uri, database: MusicDatabase) {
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
                        val track = entry.videoId?.let { entry.toOnlineTrack() } ?: byFilename[entry.filename.lowercase()]?.singleOrNull()
                            ?: error("Importa una copia con un nombre único de «${entry.filename}» en Biblioteca.")
                        entry.id to track
                    }
                    require(resolved.values.distinctBy(Track::uri).size == resolved.size) {
                        "Esta playlist repite un archivo. Android admite una entrada por archivo en la misma lista."
                    }
                    document to resolved
                }

                val entries = project.tracks.map { matches.getValue(it.id) }
                val playlist = if (entries.isNotEmpty() && entries.all { it.videoId != null }) {
                    val entity = PlaylistEntity(name = project.title, isLocal = true, bookmarkedAt = LocalDateTime.now())
                    database.withTransaction {
                        insert(entity)
                        entries.forEachIndexed { index, track ->
                            val videoId = requireNotNull(track.videoId)
                            val inserted = insert(SongEntity(id = videoId, title = track.title,
                                duration = track.duration, thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"))
                            if (inserted != -1L && track.artist.isNotBlank()) {
                                val artistId = "ESPRESSO-" + UUID.nameUUIDFromBytes(track.artist.toByteArray())
                                insert(ArtistEntity(id = artistId, name = track.artist))
                                insert(SongArtistMap(songId = videoId, artistId = artistId, position = 0))
                            }
                            insert(PlaylistSongMap(playlistId = entity.id, songId = videoId, position = index))
                        }
                    }
                    Playlist(entity.id, project.title, entries.map(Track::uri))
                } else Playlist(UUID.randomUUID().toString(), project.title, entries.map(Track::uri))
                tracks = (tracks + entries).distinctBy(Track::uri)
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
                val encoded = projectFor(playlist).encode().toByteArray()
                withContext(Dispatchers.IO) {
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

    internal fun projectFor(playlist: Playlist): LatteProject {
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
        val files = entries.map {
            if (it.videoId != null) ProjectTrack(ids.getValue(it.uri), "", it.videoId, it.title, it.artist, it.duration)
            else ProjectTrack(ids.getValue(it.uri), filename(it))
        }
        val localFiles = files.filter { it.videoId == null }
        require(localFiles.all { it.filename.isNotBlank() }) { "Hay archivos sin un nombre disponible." }
        require(localFiles.distinctBy { it.filename.lowercase() }.size == localFiles.size) {
            "El proyecto necesita un nombre de archivo distinto por pista."
        }
        return LatteProject(playlist.title, files, mixes)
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
            previewProgress = Float.NaN
            previewError = null
            try {
                val outgoingBpm = settings.advanced.bpmA.takeIf { it > 0 } ?: analyzed[first.uri]?.bpm
                val incomingBpm = settings.advanced.bpmB.takeIf { it > 0 } ?: analyzed[second.uri]?.bpm
                val speed = if (settings.syncTempo) TempoAnalysis.matchingSpeed(
                    settings.advanced.targetBpm.takeIf { it > 0 } ?: outgoingBpm, incomingBpm,
                ) else 1f
                val outgoingSpeed = outgoingSpeedFor(settings, outgoingBpm)
                try {
                    MixPreview(context, mixMediaSource).use { preview ->
                        preview.play(first, second, settings, speed, outgoingBpm, outgoingSpeed) { previewProgress = it }
                    }
                } catch (error: MixSeekException) {
                    val source = playbackSource ?: throw error
                    if (first.videoId == null && second.videoId == null) throw error
                    withSeekableMixTrack(first, source) { seekableFirst ->
                        withSeekableMixTrack(second, source) { seekableSecond ->
                            MixPreview(context, null).use { preview ->
                                preview.play(seekableFirst, seekableSecond, settings, speed, outgoingBpm, outgoingSpeed) {
                                    previewProgress = it
                                }
                            }
                        }
                    }
                }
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

    private suspend fun withSeekableMixTrack(
        track: Track,
        source: DataSource.Factory,
        block: suspend (Track) -> Unit,
    ) {
        val videoId = track.videoId
        if (videoId == null) {
            block(track)
            return
        }
        withOnlineMixFile(context, source, videoId) { uri ->
            block(track.copy(uri = uri.toString(), videoId = null))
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
        stopMixPreview()
        stopMixedPlaylist()
        this.queue = queue
        player.shuffleModeEnabled = shuffled
        player.setMediaItems(queue.map { track ->
            MediaItem.Builder().setUri(track.uri).setMediaId(track.uri)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist).build())
                .build()
        }, index, 0)
        player.prepare()
        player.play()
    }

    internal fun playMixed(playlist: Playlist, entries: List<Track>, shared: LatteProject? = null, startIndex: Int = 0) {
        if (entries.size < 2) return
        if (entries.any { it.videoId != null } && mixMediaSource == null) {
            message = "El reproductor aún no está disponible."
            return
        }
        stopMixPreview()
        stopMixedPlaylist()
        casualPlayer.pause()
        casualPlayer.removeListener(this)
        queue = entries
        mixingPlaylist = true
        shuffle = false
        val mix = MixedPlaylist(context, entries, mixMediaSource.takeIf { entries.any { it.videoId != null } })
        mixedPlaylist = mix
        mix.playAt(startIndex.coerceIn(entries.indices))
        showMixPlayer(mix)
        val settings = if (shared == null) entries.zipWithNext().associate { (from, to) ->
            (from.uri to to.uri) to mixSettings(playlist, from, to)
        } else {
            val tracksById = shared.tracks.mapIndexed { index, track -> track.id to entries[index].uri }.toMap()
            shared.mixes.associate { (from, to, config) ->
                (tracksById.getValue(from) to tracksById.getValue(to)) to config
            }
        }
        val tempoJob = viewModelScope.launch {
            snapshotFlow { current?.uri }.collectLatest { uri ->
                val index = entries.indexOfFirst { it.uri == uri }.coerceAtLeast(0)
                entries.getOrNull(index)?.let { analyze(it) }
                entries.getOrNull(index + 1)?.let { analyze(it) }
            }
        }
        mixedJob = viewModelScope.launch {
            try {
                mix.run(
                    settingsFor = { from, to -> settings[entries[from].uri to entries[to].uri] ?: MixSettings() },
                    speedFor = { from, to, config ->
                        if (config.syncTempo) TempoAnalysis.matchingSpeed(
                            config.advanced.targetBpm.takeIf { it > 0 } ?: config.advanced.bpmA.takeIf { it > 0 } ?: analyzed[entries[from].uri]?.bpm,
                            config.advanced.bpmB.takeIf { it > 0 } ?: analyzed[entries[to].uri]?.bpm,
                        ) else 1f
                    },
                    bpmFor = { index -> analyzed[entries[index].uri]?.bpm },
                    outgoingSpeedFor = { index, config ->
                        outgoingSpeedFor(config, config.advanced.bpmA.takeIf { it > 0 } ?: analyzed[entries[index].uri]?.bpm)
                    },
                    repeat = { repeat },
                    changed = { showMixPlayer(mix) },
                    failed = { track, error ->
                        stopPlayback()
                        message = formatMixPlaybackError(track, error)
                    }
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
    }
    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { shuffle = shuffleModeEnabled }
    override fun onRepeatModeChanged(repeatMode: Int) { repeat = repeatMode != Player.REPEAT_MODE_OFF }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (mixingPlaylist) return
        current = queue.firstOrNull { it.uri == mediaItem?.mediaId }
    }
    override fun onPlayerError(error: PlaybackException) {
        message = "No se pudo reproducir el archivo. Comprueba que siga disponible."
    }

    fun stopPlayback() {
        stopMixPreview()
        stopMixedPlaylist()
        casualPlayer.stop()
        playing = false
    }

    fun clearMessage() { message = null }

    private fun readTracks(): List<Track> = readArray("tracks") { item ->
        Track(item.getString("uri"), item.getString("title"), item.getString("artist"), item.optString("filename"),
            item.optString("artwork").ifBlank { null }, item.optString("videoId").ifBlank { null }, item.optInt("duration", -1))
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
                .put("filename", it.filename).put("artwork", it.artwork).put("videoId", it.videoId).put("duration", it.duration)
        }).toString()).putString("playlists", JSONArray(playlists.map {
            JSONObject().put("id", it.id).put("title", it.title).put("tracks", JSONArray(it.trackIds))
        }).toString()).apply()
    }

    override fun onCleared() {
        stopMixedPlaylist()
        casualPlayer.release()
    }
}
