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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import moe.rukamori.archivetune.extensions.toMediaItem
import moe.rukamori.archivetune.models.MediaMetadata
import moe.rukamori.archivetune.playback.MusicService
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

class Library(application: Application) : AndroidViewModel(application) {
    private val context = application
    internal var mixMediaSource: androidx.media3.exoplayer.source.MediaSource.Factory? = null
    internal var playbackSource: DataSource.Factory? = null

    internal fun rememberLibraryMix(id: String, title: String, entries: List<Track>): Playlist {
        val mix = Playlist(id, title, entries.distinctBy(Track::uri).map(Track::uri))
        if (playlists.any { it == mix }) {
            val stored = tracks.associateBy(Track::uri)
            if (entries.all { stored[it.uri] == it }) return mix
        }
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
    var tracks by mutableStateOf(readTracks())
        private set
    var playlists by mutableStateOf(readPlaylists())
        private set
    var importing by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    var previewing by mutableStateOf(false)
        private set
    internal var previewPosition by mutableStateOf<(() -> Float?)?>(null)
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

    internal fun mixTiming(track: Track, durationMs: Long = track.duration * 1000L): MixTrackTiming {
        val analysis = analyzed[track.uri]
        return MixTrackTiming(durationMs.coerceAtLeast(0), analysis?.bpm, analysis?.beatPhaseMs)
    }

    internal suspend fun analyzeMixTiming(track: Track): MixTrackTiming {
        if (analyzed[track.uri]?.takeIf { it.startSeconds == 0f }?.beatPhaseMs == null) {
            withTimeoutOrNull(18_000) { analyzeWindow(track, 0, requirePhase = true) }
        }
        return mixTiming(track)
    }

    private val waveformFailures = androidx.compose.runtime.mutableStateMapOf<String, String>()

    internal fun waveformFailure(track: Track): String? = waveformFailures[track.uri]

    internal suspend fun analyzeWindow(
        track: Track,
        startSeconds: Int,
        windowSeconds: Int = 45,
        requestedStart: Float = startSeconds.toFloat(),
        requestedEnd: Float = (startSeconds + windowSeconds).toFloat(),
        requirePhase: Boolean = false,
        onProgress: ((AudioAnalysis) -> Unit)? = null,
    ): AudioAnalysis? {
        waveformFailures.remove(track.uri)
        val trackIdentity = withContext(Dispatchers.IO) { waveformIdentity(track) }
        val identity = "$trackIdentity|$startSeconds|$windowSeconds"
        val key = Triple(identity, startSeconds, windowSeconds)
        fun AudioAnalysis.usable() = coversWaveform(requestedStart, requestedEnd) &&
            (!requirePhase || this.startSeconds == 0f && (bpm == null || beatPhaseMs != null))
        waveformWindows.entries.firstOrNull { (cachedKey, analysis) ->
            cachedKey.first.startsWith("$trackIdentity|") && analysis.usable()
        }?.key?.let { return waveformWindows[it] }
        val cached = withContext(Dispatchers.IO) {
            val window = waveformDiskCache.read(identity)
            if (window?.analysis?.usable() == true) window
            else if (track.duration <= 600) {
                val legacyLength = if (track.duration > 0) track.duration + 5 else 605
                waveformDiskCache.read("$trackIdentity|0|$legacyLength")
                    ?.takeIf { it.analysis.usable() } ?: window
            } else window
        }
        if (cached?.analysis?.usable() == true) {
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
        val previous = analyzed[track.uri]
        if (analysis.bpm != null && (previous == null || analysis.startSeconds < previous.startSeconds ||
                previous.beatPhaseMs == null && analysis.beatPhaseMs != null)) {
            analyzed[track.uri] = analysis.copy(waveform = emptyList(), bass = emptyList(), treble = emptyList())
        }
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
        savedMix(playlist, first, second) ?: MixSettings(automatic = true)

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

    internal fun previewMix(first: Track, second: Track, settings: MixSettings, a: MixTrackTiming, b: MixTrackTiming) {
        val previous = previewJob
        previewJob = viewModelScope.launch {
            previous?.cancelAndJoin()
            previewing = true
            previewError = null
            try {
                playMixPreview(context, DesktopMixAudio(context, mixMediaSource, playbackSource),
                    first, second, settings, a, b) { previewPosition = it }
            } catch (error: TimeoutCancellationException) {
                previewError = "La vista previa tardó demasiado en cargar."
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                previewError = error.message ?: "No se pudo reproducir la transición."
            } finally {
                previewing = false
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

    internal fun playMixed(
        service: MusicService,
        playlist: Playlist,
        entries: List<Track>,
        shared: LatteProject? = null,
        startIndex: Int = 0,
        nativeItems: Map<String, MediaItem> = emptyMap(),
    ) {
        if (entries.size < 2) return
        stopMixPreview()
        val settings = if (shared == null) {
            entries.zipWithNext().associate { (from, to) ->
                (from.uri to to.uri) to mixSettings(playlist, from, to)
            }
        } else {
            val tracksById = shared.tracks.mapIndexed { index, track -> track.id to entries[index].uri }.toMap()
            shared.mixes.associate { (from, to, config) ->
                (tracksById.getValue(from) to tracksById.getValue(to)) to config
            }
        }
        val playable = entries.map { track ->
            nativeItems[track.uri] ?: MediaMetadata(
                id = track.videoId ?: track.uri,
                title = track.title,
                artists = listOfNotNull(track.artist.takeIf(String::isNotBlank)?.let { MediaMetadata.Artist(null, it) }),
                duration = track.duration,
                thumbnailUrl = track.artwork,
            ).toMediaItem().let { item ->
                if (track.videoId == null) item.buildUpon().setUri(track.uri).build() else item
            }
        }
        if (!service.playMixedPlaylist(
                playlist.title, entries, playable, startIndex.coerceIn(entries.indices),
                settingsFor = { from, to ->
                    settings[entries[from].uri to entries[to].uri] ?: MixSettings(automatic = true)
                },
                timingFor = { index -> analyzeMixTiming(entries[index]) },
            )) {
            message = "La mezcla requiere el reproductor local de Espresso."
        }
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

}
