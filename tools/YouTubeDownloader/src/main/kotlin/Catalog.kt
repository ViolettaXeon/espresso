// SPDX-License-Identifier: GPL-3.0-only
package espresso.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.models.YouTubeClient
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.*

private val videoId = Regex("[A-Za-z0-9_-]{11}")
private val artistId = Regex("UC[A-Za-z0-9_-]{22}")
private val collectionId = Regex("(VL[A-Za-z0-9_-]{2,128}|MPRE[A-Za-z0-9_-]{2,128})")
private val searchFilters = mapOf(
    "song" to "EgWKAQIIAWoKEAkQChAFEAMQBA==",
    "video" to "EgWKAQIQAWoKEAkQChAFEAMQBA==",
    "artist" to "EgWKAQIgAWoKEAkQChAFEAMQBA==",
    "album" to "EgWKAQIYAWoKEAkQChAFEAMQBA==",
    "playlist" to "EgWKAQIoAWoKEAkQChAFEAMQBA==",
)

private data class Result(val id: String, val title: String, val subtitle: String, val kind: String, val thumbnail: String = "") {
    fun json() = buildJsonObject {
        put("id", id)
        put("title", title)
        put("subtitle", subtitle)
        put("kind", kind)
        put("thumbnail", thumbnail)
    }
}

private fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonElement?.array() = (this as? JsonArray).orEmpty()
private fun JsonElement?.label() = get("runs").array().joinToString("") { it.get("text").text() }.ifEmpty { get("simpleText").text() }

private fun JsonElement?.valuesOf(key: String): Sequence<JsonElement> = sequence {
    when (val node = this@valuesOf) {
        is JsonObject -> for ((name, child) in node) {
            if (name == key) yield(child)
            else yieldAll(child.valuesOf(key))
        }
        is JsonArray -> for (child in node) yieldAll(child.valuesOf(key))
        else -> Unit
    }
}

private fun parseRow(row: JsonElement, kind: String): Result? {
    val columns = row.get("flexColumns").array()
        .map { it.get("musicResponsiveListItemFlexColumnRenderer").get("text") }
    val first = columns.firstOrNull() ?: row.get("title")
    val title = first.label()
    if (title.isBlank() || title.length > 500) return null
    val subtitle = (columns.getOrNull(1) ?: row.get("subtitle")).label().take(500)
    val endpoints = listOf(
        row.get("navigationEndpoint"),
        first.get("runs").array().firstOrNull().get("navigationEndpoint"),
        row.get("overlay").get("musicItemThumbnailOverlayRenderer").get("content")
            .get("musicPlayButtonRenderer").get("playNavigationEndpoint"),
    )
    val id = if (kind in setOf("song", "video")) {
        row.get("playlistItemData").get("videoId").text().ifEmpty {
            endpoints.firstNotNullOfOrNull { endpoint ->
                endpoint.get("watchEndpoint").get("videoId").text().takeIf(videoId::matches)
            }.orEmpty()
        }.takeIf(videoId::matches)
    } else {
        endpoints.firstNotNullOfOrNull { endpoint ->
            endpoint.get("browseEndpoint").get("browseId").text().takeIf {
                if (kind == "artist") artistId.matches(it) else collectionId.matches(it)
            }
        }
            ?.takeIf { when (kind) { "artist" -> artistId.matches(it); "album" -> it.startsWith("MPRE"); else -> it.startsWith("VL") } }
    } ?: return null
    return Result(id, title, subtitle, kind, row.valuesOf("thumbnails").firstOrNull().array().lastOrNull().get("url").text())
}

internal suspend fun catalog(client: InnerTube, args: Array<String>): JsonArray {
    val model = YouTubeClient.WEB_REMIX
    if (args.firstOrNull() == "--charts") {
        val response = client.browse(model, browseId = "FEmusic_charts", setLogin = false)
        check(response.status.value == 200)
        val root = Json.parseToJsonElement(response.bodyAsText())
        check(root.get("error") == null)
        val rows = root.valuesOf("musicResponsiveListItemRenderer") + root.valuesOf("musicTwoRowItemRenderer")
        return JsonArray(rows.mapNotNull { parseRow(it, "playlist") ?: parseRow(it, "video") }
            .distinctBy { it.id }.take(30).map(Result::json).toList())
    }
    if (args.firstOrNull() == "--search") {
        val kind = args.getOrNull(1) ?: error("Missing search kind")
        val filter = if (kind == "all") null else searchFilters[kind] ?: error("Invalid search kind")
        val query = args.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 }
            ?: error("Invalid search")
        val response = client.search(model, query = query, params = filter, setLogin = false)
        check(response.status.value == 200)
        return parseCatalogResponse(response.bodyAsText(), kind)
    }

    if (args.firstOrNull() == "--artist") {
        val id = args.getOrNull(1)?.takeIf(artistId::matches) ?: error("Invalid artist")
        val response = client.browse(model, browseId = id, setLogin = false)
        check(response.status.value == 200)
        return parseArtistResponse(response.bodyAsText())
    }

    val id = args.getOrNull(1)?.takeIf(collectionId::matches) ?: error("Invalid collection")
    val tracks = mutableListOf<Result>()
    val seen = mutableSetOf<String>()
    var continuation: String? = null
    do {
        val response = client.browse(model, browseId = if (continuation == null) id else null,
            continuation = continuation, setLogin = false)
        check(response.status.value == 200)
        val root = Json.parseToJsonElement(response.bodyAsText())
        check(root.get("error") == null)
        val shelf = root.valuesOf("musicPlaylistShelfRenderer").firstOrNull()
            ?: root.valuesOf("musicPlaylistShelfContinuation").firstOrNull()
            ?: root.valuesOf("musicShelfContinuation").firstOrNull()
            ?: root.valuesOf("musicShelfRenderer").firstOrNull()
            ?: root.valuesOf("appendContinuationItemsAction").firstOrNull()
            ?: break
        tracks += shelf.valuesOf("musicResponsiveListItemRenderer").mapNotNull { parseRow(it, "song") }
        continuation = shelf.valuesOf("nextContinuationData").firstOrNull().get("continuation").text().ifEmpty {
            shelf.valuesOf("continuationCommand").firstOrNull().get("token").text()
        }.takeIf { it.isNotEmpty() && seen.add(it) }
    } while (continuation != null)
    return JsonArray(tracks.map(Result::json))
}

internal fun parseCatalogResponse(body: String, kind: String): JsonArray {
    require(kind == "all" || kind in searchFilters)
    val root = Json.parseToJsonElement(body)
    check(root.get("error") == null)
    val rows = root.valuesOf("musicResponsiveListItemRenderer") + root.valuesOf("musicTwoRowItemRenderer")
    return JsonArray(rows.mapNotNull { row ->
        if (kind != "all") parseRow(row, kind) else {
            val mediaType = row.valuesOf("musicVideoType").firstOrNull().text()
            val audioKind = if (mediaType in setOf("MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC")) "video" else "song"
            parseRow(row, "artist") ?: parseRow(row, "album") ?: parseRow(row, "playlist") ?: parseRow(row, audioKind)
        }
    }.distinctBy { it.id }.take(100).map(Result::json).toList())
}

internal fun parseArtistResponse(body: String): JsonArray {
    val root = Json.parseToJsonElement(body)
    check(root.get("error") == null)
    val content = root.get("contents") ?: return JsonArray(emptyList())
    val rows = content.valuesOf("musicResponsiveListItemRenderer") + content.valuesOf("musicTwoRowItemRenderer")
    return JsonArray(rows.mapNotNull { parseRow(it, "album") ?: parseRow(it, "song") }
        .distinctBy { it.id }.take(100).map(Result::json).toList())
}

internal suspend fun privateCatalog(client: InnerTube, args: Array<String>): JsonElement {
    val bytes = System.`in`.readNBytes(65537)
    require(bytes.size in 1..65536)
    val session = Json.parseToJsonElement(bytes.decodeToString())
    val cookie = session.get("Cookie").text()
    require(cookie.isNotBlank() && !cookie.contains('\r') && !cookie.contains('\n'))
    client.cookie = cookie
    client.visitorData = session.get("VisitorData").text().ifBlank { null }
    client.dataSyncId = session.get("DataSyncId").text().ifBlank { null }
    client.authUser = session.get("AuthUser").text().ifBlank { "0" }
    client.useLoginForBrowse = true
    val model = YouTubeClient.WEB_REMIX
    val account = client.accountMenu(model)
    check(account.status.value == 200)
    val accountRoot = Json.parseToJsonElement(account.bodyAsText())
    val header = accountRoot.valuesOf("activeAccountHeaderRenderer").firstOrNull()
        ?: error("Account not authenticated")
    if (args[0] == "--private-browse") return catalog(client, arrayOf("--browse", args[1]))
    val results = mutableListOf<JsonElement>()
    val seen = mutableSetOf<String>()
    var continuation: String? = null
    do {
        val response = client.browse(model, browseId = if (continuation == null) "FEmusic_liked_playlists" else null,
            continuation = continuation, setLogin = true)
        check(response.status.value == 200)
        val body = response.bodyAsText()
        val root = Json.parseToJsonElement(body)
        results.addAll(parseCatalogResponse(body, "playlist").toList())
        continuation = root.valuesOf("nextContinuationData").firstOrNull().get("continuation").text().ifEmpty {
            root.valuesOf("continuationCommand").firstOrNull().get("token").text()
        }.takeIf { it.isNotEmpty() && seen.add(it) }
    } while (continuation != null && seen.size < 100)
    return buildJsonObject {
        put("account", header.get("accountName").label())
        put("items", JsonArray(results.distinctBy { it.get("id").text() }))
    }
}
