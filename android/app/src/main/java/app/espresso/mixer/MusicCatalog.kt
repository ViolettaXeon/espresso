package app.espresso.mixer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal enum class MusicKind(val label: String, val filter: String? = null) {
    All("Todo"), Song("Canciones", "EgWKAQIIAWoKEAkQChAFEAMQBA=="),
    Video("Videos", "EgWKAQIQAWoKEAkQChAFEAMQBA=="),
    Album("Álbumes", "EgWKAQIYAWoKEAkQChAFEAMQBA=="),
    Artist("Artistas", "EgWKAQIgAWoKEAkQChAFEAMQBA=="),
    Playlist("Playlists", "EgWKAQIoAWoKEAkQChAFEAMQBA==")
}

internal data class MusicEntry(val id: String, val title: String, val subtitle: String, val kind: MusicKind, val artwork: String? = null,
    val duration: String? = null, val trackNumber: Int? = null, val explicit: Boolean = false) {
    val link: String
        get() = when (kind) {
            MusicKind.Playlist -> "https://music.youtube.com/playlist?list=${id.removePrefix("VL")}"
            MusicKind.Album -> if (id.startsWith("VL"))
                "https://music.youtube.com/playlist?list=${id.removePrefix("VL")}" else "https://music.youtube.com/browse/$id"
            MusicKind.Artist -> "https://music.youtube.com/browse/$id"
            else -> "https://music.youtube.com/watch?v=$id"
        }
    val playable get() = kind == MusicKind.Song || kind == MusicKind.Video
}

internal data class Discovery(val quick: List<MusicEntry>, val mixes: List<MusicEntry>,
    val community: List<MusicEntry>, val trending: List<MusicEntry>, val recent: List<MusicEntry>) {
    val empty get() = quick.isEmpty() && mixes.isEmpty() && community.isEmpty() && trending.isEmpty() && recent.isEmpty()
}

internal object MusicCatalog {
    private const val fallbackClientVersion = "1.20260707.12.00"
    private val durationPattern = Regex("(?:[0-9]+:)?[0-9]{1,2}:[0-9]{2}")
    private val videoTypes = setOf("MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC", "MUSIC_VIDEO_TYPE_LIVE")
    private val audioTypes = setOf("MUSIC_VIDEO_TYPE_ATV", "MUSIC_VIDEO_TYPE_AUDIO")
    private val idPattern = Regex("[A-Za-z0-9_-]{11}")
    private val collectionPattern = Regex("(VL|MPRE|UC)[A-Za-z0-9_-]{2,128}")

    suspend fun search(query: String, kind: MusicKind): List<MusicEntry> {
        val body = JSONObject().put("query", query)
        kind.filter?.let { body.put("params", it) }
        return withFallback({ rows(request("search", body), kind)
            .filter { (it.kind == MusicKind.Video) == (kind == MusicKind.Video) } }) {
            YouTubePlayback.search(query, kind)
                .filter { (it.kind == MusicKind.Video) == (kind == MusicKind.Video) }
        }
    }

    suspend fun suggestions(query: String): List<String> {
        if (query.length < 2) return emptyList()
        val root = request("music/get_search_suggestions", JSONObject().put("input", query))
        return root.find("searchSuggestionRenderer").mapNotNull {
            it.obj()?.optJSONObject("suggestion").label().trim().takeIf(String::isNotEmpty)
        }.distinct().take(8).toList()
    }

    suspend fun browse(entry: MusicEntry): List<MusicEntry> =
        if (entry.kind == MusicKind.Album) browseMusic(entry)
        else withFallback({ browseMusic(entry) }) { YouTubePlayback.collection(entry) }

    private suspend fun withFallback(primary: suspend () -> List<MusicEntry>,
        alternate: suspend () -> List<MusicEntry>): List<MusicEntry> {
        val failure = try {
            val result = primary()
            if (result.isNotEmpty()) return result
            null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            error
        }
        return try {
            alternate()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (failure != null) throw IOException("No se pudo consultar YouTube Music.", failure)
            emptyList()
        }
    }

    suspend fun coverTracks(entry: MusicEntry): List<MusicEntry> {
        if (!collectionPattern.matches(entry.id)) return emptyList()
        return rows(request("browse", JSONObject().put("browseId", entry.id)), MusicKind.Song).take(4)
    }

    private suspend fun browseMusic(entry: MusicEntry): List<MusicEntry> {
        require(collectionPattern.matches(entry.id))
        val items = mutableListOf<MusicEntry>()
        val seen = mutableSetOf<String>()
        var token: String? = null
        var browseId = entry.id
        repeat(10) {
            val body = JSONObject()
            if (token == null) body.put("browseId", browseId) else body.put("continuation", token)
            val root = request("browse", body)
            val kind = if (entry.kind == MusicKind.Artist) MusicKind.All else MusicKind.Song
            val pageRoot = if (entry.kind == MusicKind.Album) albumTrackShelf(root) else root
            val page = if (entry.kind == MusicKind.Album) albumRows(pageRoot)
                else rows(pageRoot, kind).filter { it.id != entry.id && it.kind != MusicKind.Video }
            if (entry.kind == MusicKind.Album && browseId != entry.id && token == null && page.isNotEmpty()) items.clear()
            items += page
            if (entry.kind == MusicKind.Album && page.size <= 1 && browseId == entry.id && token == null) {
                val playlist = albumPlaylistId(root)
                if (playlist != null && playlist != browseId) {
                    browseId = playlist
                    token = null
                    return@repeat
                }
            }
            token = pageRoot.find("nextContinuationData").firstOrNull().obj()?.optString("continuation")
                ?.takeIf { it.isNotBlank() }
                ?: pageRoot.find("continuationCommand").firstOrNull().obj()?.optString("token")?.takeIf { it.isNotBlank() }
            if (token == null || !seen.add(token.orEmpty())) return items.distinctBy(MusicEntry::id)
        }
        return items.distinctBy(MusicEntry::id)
    }

    private fun albumPlaylistId(root: JSONObject): String? =
        (root.find("watchPlaylistEndpoint").mapNotNull { it.obj()?.optString("playlistId") } +
            root.find("watchEndpoint").mapNotNull { it.obj()?.optString("playlistId") } +
            root.find("browseEndpoint").mapNotNull { it.obj()?.optString("browseId") })
            .map { it.removePrefix("VL") }
            .firstOrNull { it.startsWith("OLAK5uy_") && collectionPattern.matches("VL$it") }
            ?.let { "VL$it" }

    private fun albumRows(shelf: JSONObject?): List<MusicEntry> {
        val contents = shelf?.optJSONArray("contents") ?: shelf?.optJSONArray("continuationItems")
            ?: return emptyList()
        return (0 until contents.length()).mapNotNull { index ->
            val row = contents.optJSONObject(index)?.optJSONObject("musicResponsiveListItemRenderer")
                ?: return@mapNotNull null
            // Use the album's registered item ID. Overlay endpoints can refer to a companion video.
            val registered = row.optJSONObject("playlistItemData")?.optString("videoId")
                ?.takeIf(idPattern::matches)
            parse(row, MusicKind.Song, albumItemId = registered)
        }
    }

    private fun albumTrackShelf(root: JSONObject): JSONObject? {
        val trackShelves = sequenceOf("musicShelfRenderer", "musicPlaylistShelfRenderer", "musicShelfContinuation",
            "musicPlaylistShelfContinuation", "appendContinuationItemsAction")
            .flatMap { root.find(it) }.mapNotNull { it.obj() }.mapNotNull { shelf ->
                val contents = shelf.optJSONArray("contents") ?: shelf.optJSONArray("continuationItems")
                    ?: return@mapNotNull null
                val trackCount = (0 until contents.length()).count {
                    contents.optJSONObject(it)?.optJSONObject("musicResponsiveListItemRenderer") != null
                }
                (shelf to trackCount).takeIf { trackCount > 0 }
            }
        return trackShelves.maxByOrNull { it.second }?.first
    }

    suspend fun discover(): Discovery = supervisorScope {
        val home = async { loadShelf("FEmusic_home") }
        val recent = async { loadShelf("FEmusic_new_releases_albums") }
        val charts = async {
            val root = loadShelf("FEmusic_charts", worldwide = true)
            val direct = rows(root, MusicKind.Song)
            val lists = rows(root, MusicKind.Playlist).take(4)
            val expanded = lists.map { list ->
                async { try { browse(list) } catch (_: IOException) { emptyList() } }
            }.flatMap { it.await() }
            (direct + expanded).distinctBy(MusicEntry::id).take(100)
        }
        val root = home.await()
        val playlists = rows(root, MusicKind.Playlist)
        val mixes = rows(root, MusicKind.Song)
        val community = root.find("musicCarouselShelfRenderer").filter { shelf ->
            shelf.obj()?.optJSONObject("header").find("title").any { it.obj().label().contains("community", ignoreCase = true) }
        }.flatMap { rows(it.obj(), MusicKind.Playlist) }.distinctBy(MusicEntry::id).take(24).toList()
        val quick = (playlists + mixes).take(24).ifEmpty {
            try { search("music mixes", MusicKind.Playlist).take(24) }
            catch (_: IOException) { emptyList() }
        }
        val trending = charts.await()
        val songs = mixes.ifEmpty { trending.filter(MusicEntry::playable) }
        Discovery(quick, songs.take(24), community, trending, rows(recent.await(), MusicKind.Album).take(24))
    }

    private suspend fun loadShelf(id: String, worldwide: Boolean = false): JSONObject? = try {
        val body = JSONObject().put("browseId", id)
        if (worldwide) body.put("formData", JSONObject().put("selectedValues", JSONArray().put("ZZ")))
        request("browse", body)
    } catch (_: IOException) {
        null
    }

    private suspend fun request(operation: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        try {
            requestOnHost("youtubei.googleapis.com", operation, body, fallbackClientVersion, emptyMap())
        } catch (_: IOException) {
            ensureActive()
            val profile = YouTubePlayback.clientProfile()
            requestOnHost("music.youtube.com", operation, body, profile?.first ?: fallbackClientVersion,
                profile?.second.orEmpty())
        }
    }

    private fun requestOnHost(host: String, operation: String, body: JSONObject, version: String,
        headers: Map<String, List<String>>): JSONObject {
        val origin = "https://music.youtube.com"
        val request = Request.Builder().url("https://$host/youtubei/v1/$operation?prettyPrint=false")
        headers.forEach { (name, values) -> values.forEach { request.addHeader(name, it) } }
        body.put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX")
            .put("clientVersion", version).put("hl", "en").put("gl", "US")))
        request.header("Origin", origin)
            .header("Referer", "$origin/")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", version)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        return Network.client.newCall(request.build()).execute().use { response ->
            val payload = response.body
            if (!response.isSuccessful || payload == null) throw IOException("YouTube Music devolvió HTTP ${response.code}.")
            if (payload.source().request(4L * 1024 * 1024 + 1)) throw IOException("La respuesta de YouTube Music es demasiado grande.")
            val root = try { JSONObject(payload.string()) } catch (error: org.json.JSONException) {
                throw IOException("YouTube Music devolvió datos inválidos.", error)
            }
            if (root.has("error")) throw IOException("YouTube Music devolvió un error.")
            root
        }
    }

    private fun rows(root: JSONObject?, kind: MusicKind): List<MusicEntry> =
        (root.find("musicResponsiveListItemRenderer") + root.find("musicTwoRowItemRenderer"))
            .mapNotNull { parse(it.obj(), kind) }.distinctBy(MusicEntry::id).take(100).toList()

    private fun parse(row: JSONObject?, wanted: MusicKind, albumItemId: String? = null): MusicEntry? {
        if (row == null) return null
        val columns = row.optJSONArray("flexColumns")
        val title = columns?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text") ?: row.optJSONObject("title")
        val subtitle = columns?.optJSONObject(1)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text") ?: row.optJSONObject("subtitle")
        val name = title.label().take(500)
        if (name.isBlank()) return null
        val firstEndpoint = title?.optJSONArray("runs")?.optJSONObject(0)?.optJSONObject("navigationEndpoint")
        val endpoints = listOfNotNull(row.optJSONObject("navigationEndpoint"), firstEndpoint,
            row.find("playNavigationEndpoint").firstOrNull().obj())
        val browse = endpoints.firstNotNullOfOrNull { endpoint ->
            endpoint.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf(collectionPattern::matches)
        }
        val track = row.optJSONObject("playlistItemData")?.optString("videoId")?.takeIf(idPattern::matches)
            ?: endpoints.firstNotNullOfOrNull { endpoint ->
                endpoint.optJSONObject("watchEndpoint")?.optString("videoId")?.takeIf(idPattern::matches)
            }
        val videoType = endpoints.asSequence().mapNotNull { endpoint -> endpoint.optJSONObject("watchEndpoint") }
            .filter { it.optString("videoId") == track }
            .mapNotNull { it.find("musicVideoType").firstOrNull() as? String }
            .firstOrNull { it in audioTypes || it in videoTypes }
        val isVideo = videoType in videoTypes
        if (track != null && (wanted == MusicKind.Song && isVideo && albumItemId == null ||
                wanted == MusicKind.Video && videoType in audioTypes)) return null
        val kind = when {
            wanted != MusicKind.All -> wanted
            browse?.startsWith("VL") == true -> MusicKind.Playlist
            browse?.startsWith("MPRE") == true -> MusicKind.Album
            browse?.startsWith("UC") == true -> MusicKind.Artist
            isVideo -> MusicKind.Video
            else -> MusicKind.Song
        }
        val id = when (kind) {
            MusicKind.Playlist -> browse?.takeIf { it.startsWith("VL") }
            MusicKind.Album -> browse?.takeIf { it.startsWith("MPRE") }
            MusicKind.Artist -> browse?.takeIf { it.startsWith("UC") }
            else -> track
        } ?: return null
        val artwork = (row.optJSONObject("thumbnail").find("thumbnails") + row.find("thumbnails"))
            .filterIsInstance<JSONArray>().firstOrNull()?.let { thumbnails ->
                (0 until thumbnails.length()).asSequence().mapNotNull(thumbnails::optJSONObject)
                    .filter { it.optString("url").startsWith("https://") || it.optString("url").startsWith("//") }
                    .minByOrNull { kotlin.math.abs(it.optInt("width", 240) - if (kind == MusicKind.Album) 900 else 480) }
                    ?.optString("url")?.let { if (it.startsWith("//")) "https:$it" else it }
            }
        val duration = row.optJSONArray("fixedColumns")?.optJSONObject(0)
            ?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")?.optJSONObject("text").label()
            .takeIf { it.matches(durationPattern) }
            ?: subtitle.label().split('•').lastOrNull()?.trim()?.takeIf(durationPattern::matches)
        val artist = subtitle?.optJSONArray("runs")?.let { runs ->
            (0 until runs.length()).mapNotNull { index ->
                val run = runs.optJSONObject(index) ?: return@mapNotNull null
                val artistId = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")
                run.optString("text").takeIf { artistId?.startsWith("UC") == true }
            }.joinToString(", ")
        }.orEmpty()
        val number = (row.optJSONObject("index").label().toIntOrNull()
            ?: row.optInt("index")).takeIf { it > 0 }
        val explicit = row.find("iconType").any { it == "MUSIC_EXPLICIT_BADGE" }
        val details = if (kind == MusicKind.Song && artist.isNotBlank()) artist
            else subtitle.label().let { if (duration == null) it else it.removeSuffix(duration).trimEnd(' ', '•') }
        return MusicEntry(id, name, details.take(500), kind, artwork, duration, number, explicit)
    }

    private fun Any?.obj() = this as? JSONObject

    private fun JSONObject?.label(): String {
        val runs = this?.optJSONArray("runs")
        return if (runs == null) this?.optString("simpleText").orEmpty()
        else (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
    }

    private fun Any?.find(key: String, depth: Int = 0): Sequence<Any> = sequence {
        if (depth >= 50) return@sequence
        when (val node = this@find) {
            is JSONObject -> for (name in node.keys()) {
                val child = node.get(name)
                if (name == key) yield(child) else yieldAll(child.find(key, depth + 1))
            }
            is JSONArray -> for (index in 0 until node.length()) yieldAll(node.get(index).find(key, depth + 1))
        }
    }
}
