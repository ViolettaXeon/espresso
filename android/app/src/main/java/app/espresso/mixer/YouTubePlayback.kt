package app.espresso.mixer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class OnlineAudio(val url: String, val mime: String)

internal object YouTubePlayback {
    private const val maxDownload = 128L * 1024 * 1024
    private val http = Network.client.newBuilder().callTimeout(22, TimeUnit.SECONDS).build()
    private val mediaHttp = http.newBuilder().callTimeout(180, TimeUnit.SECONDS).build()
    private val service by lazy {
        NewPipe.init(object : Downloader() {
            override fun execute(request: Request): Response {
                val builder = okhttp3.Request.Builder().url(request.url())
                request.headers().forEach { (name, values) -> values.forEach { builder.addHeader(name, it) } }
                val bytes = request.dataToSend()
                val method = request.httpMethod()
                builder.method(method, if (bytes != null || method == "POST") (bytes ?: byteArrayOf()).toRequestBody() else null)
                return http.newCall(builder.build()).execute().use { response ->
                    val payload = response.body
                    if (payload != null && payload.source().request(8L * 1024 * 1024 + 1)) {
                        throw IOException("La respuesta del catálogo es demasiado grande.")
                    }
                    Response(response.code, response.message, response.headers.toMultimap(),
                        payload?.string().orEmpty(), response.request.url.toString())
                }
            }
        })
        ServiceList.YouTube
    }
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val listId = Regex("[A-Za-z0-9_-]{4,126}")
    private val channelId = Regex("UC[A-Za-z0-9_-]{22}")

    private val discoveredProfile by lazy {
        try {
            service // Initialize NewPipe's downloader before requesting its client profile.
            val version = YoutubeParsingHelper.getYoutubeMusicClientVersion()
            version to YoutubeParsingHelper.getYoutubeMusicHeaders()
        } catch (_: Exception) {
            // The fallback transport can still use its bundled client version.
            null
        }
    }

    fun clientProfile(): Pair<String, Map<String, List<String>>>? = discoveredProfile

    suspend fun search(query: String, kind: MusicKind): List<MusicEntry> = withContext(Dispatchers.IO) {
        val filter = when (kind) {
            MusicKind.All, MusicKind.Song -> YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
            MusicKind.Video -> YoutubeSearchQueryHandlerFactory.MUSIC_VIDEOS
            MusicKind.Album -> YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS
            MusicKind.Artist -> YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS
            MusicKind.Playlist -> YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS
        }
        val extractor = service.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        extractor.initialPage.items.mapNotNull { parseEntry(it, kind) }.distinctBy(MusicEntry::id)
    }

    suspend fun collection(entry: MusicEntry): List<MusicEntry> = withContext(Dispatchers.IO) {
        if (entry.kind != MusicKind.Playlist) return@withContext emptyList()
        val id = entry.id.removePrefix("VL")
        val extractor = service.getPlaylistExtractor("https://www.youtube.com/playlist?list=$id")
        extractor.fetchPage()
        extractor.initialPage.items.mapNotNull { parseEntry(it, MusicKind.Song) }.distinctBy(MusicEntry::id)
    }

    suspend fun resolve(id: String): OnlineAudio = withContext(Dispatchers.IO) {
        require(videoId.matches(id))
        val extractor = service.getStreamExtractor("https://www.youtube.com/watch?v=$id")
        extractor.fetchPage()
        val audio = extractor.audioStreams.asSequence()
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .filter { it.format?.mimeType in setOf("audio/mp4", "audio/webm") }
            .sortedByDescending { it.averageBitrate }
            .firstOrNull { it.content.toHttpUrlOrNull()?.isHttps == true }
            ?: throw IOException("No hay audio directo disponible para esta pista.")
        OnlineAudio(audio.content, requireNotNull(audio.format).mimeType)
    }

    suspend fun bufferForPlayback(cache: File, id: String): File = withContext(Dispatchers.IO) {
        require(videoId.matches(id))
        val folder = File(cache, "online-playback")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("No se pudo preparar la caché.")
        val target = File(folder, "$id.audio")
        if (target.isFile && target.length() > 0) {
            target.setLastModified(System.currentTimeMillis())
            return@withContext target
        }
        val stream = resolve(id)
        download(stream, target) { _, _ -> }
        val clips = folder.listFiles { file -> file.extension == "audio" }.orEmpty()
        var size = clips.sumOf(File::length)
        for (clip in clips.sortedBy(File::lastModified)) {
            if (size <= 160L * 1024 * 1024) break
            if (clip == target) continue
            val bytes = clip.length()
            if (clip.delete()) size -= bytes
        }
        target
    }

    suspend fun download(audio: OnlineAudio, target: File, progress: suspend (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        val pending = File.createTempFile("audio-", ".part", target.parentFile)
        try {
            mediaHttp.newCall(okhttp3.Request.Builder().url(audio.url).build()).execute().use { response ->
                val body = response.body ?: throw IOException("La descarga no devolvió audio.")
                if (!response.isSuccessful || response.code == 206 ||
                    response.header("Content-Type")?.startsWith("text/", ignoreCase = true) == true) {
                    throw IOException("No se pudo descargar el archivo de audio completo.")
                }
                val length = body.contentLength()
                if (length > maxDownload) throw IOException("El archivo supera el límite de 128 MB.")
                body.byteStream().use { input ->
                    pending.outputStream().buffered().use { output ->
                        val buffer = ByteArray(32_768)
                        var total = 0L
                        var nextReport = 0L
                        while (true) {
                            ensureActive()
                            val size = input.read(buffer)
                            if (size < 0) break
                            total += size
                            if (total > maxDownload) throw IOException("El archivo supera el límite de 128 MB.")
                            output.write(buffer, 0, size)
                            if (total >= nextReport) {
                                progress(total, length)
                                nextReport = total + 262_144
                            }
                        }
                        require(total > 0 && (length < 0 || total == length)) { "La descarga quedó incompleta." }
                    }
                }
            }
            if (!pending.renameTo(target)) throw IOException("No se pudo guardar el audio descargado.")
        } finally {
            pending.delete()
        }
    }

    private fun parseEntry(item: InfoItem, kind: MusicKind): MusicEntry? {
        val url = item.url.toHttpUrlOrNull() ?: return null
        val title = item.name?.take(500).orEmpty()
        if (title.isBlank()) return null
        val artwork = item.thumbnails.firstOrNull { it.url.startsWith("https://") }?.url
        return when (item) {
            is StreamInfoItem -> {
                val id = url.queryParameter("v") ?: url.pathSegments.lastOrNull().orEmpty()
                if (!videoId.matches(id)) return null
                val seconds = item.duration
                val duration = if (seconds > 0) java.lang.String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60) else null
                MusicEntry(id, title, item.uploaderName.orEmpty(), if (kind == MusicKind.Video) kind else MusicKind.Song,
                    artwork, duration)
            }
            is PlaylistInfoItem -> {
                val id = url.queryParameter("list") ?: return null
                if (!listId.matches(id)) return null
                MusicEntry("VL$id", title, item.uploaderName.orEmpty(), if (kind == MusicKind.Album) kind else MusicKind.Playlist, artwork)
            }
            is ChannelInfoItem -> {
                val id = url.pathSegments.lastOrNull().orEmpty()
                if (!channelId.matches(id)) return null
                MusicEntry(id, title, "", MusicKind.Artist, artwork)
            }
            else -> null
        }
    }
}
