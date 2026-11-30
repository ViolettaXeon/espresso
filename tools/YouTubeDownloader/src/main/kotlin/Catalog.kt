// SPDX-License-Identifier: GPL-3.0-only
package espresso.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.models.YouTubeClient
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.*

private val videoId = Regex("[A-Za-z0-9_-]{11}")
private val collectionId = Regex("(VL[A-Za-z0-9_-]{2,128}|MPRE[A-Za-z0-9_-]{2,128})")
private val searchFilters = mapOf(
    "song" to "EgWKAQIIAWoKEAkQChAFEAMQBA==",
    "album" to "EgWKAQIYAWoKEAkQChAFEAMQBA==",
    "playlist" to "EgWKAQIoAWoKEAkQChAFEAMQBA==",
)

private data class Result(val id: String, val title: String, val subtitle: String, val kind: String) {
    fun json() = buildJsonObject {
        put("id", id)
        put("title", title)
        put("subtitle", subtitle)
        put("kind", kind)
    }
}

private fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonElement?.array() = (this as? JsonArray).orEmpty()
private fun JsonElement?.label() = get("runs").array().joinToString("") { it.get("text").text() }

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
    val id = if (kind == "song") {
        row.get("playlistItemData").get("videoId").text().ifEmpty {
            endpoints.firstNotNullOfOrNull { endpoint ->
                endpoint.get("watchEndpoint").get("videoId").text().takeIf(videoId::matches)
            }.orEmpty()
        }.takeIf(videoId::matches)
    } else {
        endpoints.firstNotNullOfOrNull { endpoint ->
            endpoint.get("browseEndpoint").get("browseId").text().takeIf(collectionId::matches)
        }
            ?.takeIf { if (kind == "album") it.startsWith("MPRE") else it.startsWith("VL") }
    } ?: return null
    return Result(id, title, subtitle, kind)
}

internal suspend fun catalog(client: InnerTube, args: Array<String>): JsonArray {
    val model = YouTubeClient.WEB_REMIX
    if (args.firstOrNull() == "--search") {
        val filter = searchFilters[args.getOrNull(1)] ?: error("Invalid search kind")
        val query = args.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 }
            ?: error("Invalid search")
        val response = client.search(model, query = query, params = filter, setLogin = false)
        check(response.status.value == 200)
        val root = Json.parseToJsonElement(response.bodyAsText())
        check(root.get("error") == null)
        val rows = root.valuesOf("musicResponsiveListItemRenderer") + root.valuesOf("musicTwoRowItemRenderer")
        return JsonArray(rows.mapNotNull { parseRow(it, args[1]) }.distinctBy { it.id }.take(100).map(Result::json).toList())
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
