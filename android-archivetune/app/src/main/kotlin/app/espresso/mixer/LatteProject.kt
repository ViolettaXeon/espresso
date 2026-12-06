package app.espresso.mixer

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

internal data class ProjectTrack(
    val id: String,
    val filename: String,
    val videoId: String? = null,
    val title: String = "",
    val artist: String = "",
    val duration: Int = -1,
)
internal val youtubeIdPattern = Regex("[A-Za-z0-9_-]{11}")
internal data class ProjectMix(val from: String, val to: String, val settings: MixSettings)
internal data class LatteProject(
    val title: String,
    val tracks: List<ProjectTrack>,
    val mixes: List<ProjectMix>,
    val windows: Boolean = false
)

private const val androidFormat = "Espresso Android"
internal const val maxProjectBytes = 2 * 1024 * 1024

internal fun MixSettings.toJson() = JSONObject()
    .put("seconds", seconds)
    .put("outgoingOffset", outgoingOffset)
    .put("incomingOffset", incomingOffset)
    .put("curve", curve.name)
    .put("syncTempo", syncTempo)
    .put("eq", eq.name)
    .put("filter", filter.name)
    .put("effect", effect.name)

internal fun JSONObject.mixSettings() = MixSettings(
    optInt("seconds", 8).coerceIn(1, 60),
    optInt("outgoingOffset").coerceIn(0, 60),
    optInt("incomingOffset").coerceIn(0, 60),
    MixCurve.entries.find { it.name == optString("curve") } ?: MixCurve.Smooth,
    optBoolean("syncTempo", true),
    MixEq.entries.find { it.name == optString("eq") } ?: MixEq.None,
    MixFilter.entries.find { it.name == optString("filter") } ?: MixFilter.None,
    MixEffect.entries.find { it.name == optString("effect") } ?: MixEffect.None
)

internal fun LatteProject.encode() = JSONObject()
    .put("Format", androidFormat)
    .put("Version", if (tracks.any { it.videoId != null }) 2 else 1)
    .put("Playlist", JSONObject()
        .put("Name", title)
        .put("Tracks", JSONArray(tracks.map { JSONObject().put("Id", it.id).put("Filename", it.filename).apply {
            it.videoId?.let { videoId ->
                put("VideoId", videoId).put("Title", it.title).put("Artist", it.artist).put("Duration", it.duration)
            }
        } }))
        .put("Mixes", JSONArray(mixes.map {
            JSONObject().put("From", it.from).put("To", it.to).put("Settings", it.settings.toJson())
        })))
    .toString(2)

internal fun decodeLatteProject(json: String): LatteProject {
    val root = JSONObject(json)
    val android = root.optString("Format") == androidFormat
    val version = root.getInt("Version")
    require(if (android) version in 1..2 else version in 2..3) { "La versión de este proyecto no es compatible." }
    val document = root.optJSONObject("Playlist") ?: error("El proyecto no contiene una playlist.")
    val title = document.getString("Name").trim()
    require(title.isNotEmpty() && title.length <= 250) { "El nombre de la playlist no es válido." }

    val entries = document.getJSONArray("Tracks")
    require(entries.length() <= 2_000) { "La playlist excede el límite de 2.000 pistas." }
    val tracks = List(entries.length()) { index ->
        val track = entries.getJSONObject(index)
        val filename = if (android) track.getString("Filename") else {
            require(track.isNull("Online")) { "Esta playlist contiene pistas de YouTube Music." }
            track.getString("Path").substringAfterLast('\\').substringAfterLast('/')
        }
        val videoId = if (android && version >= 2) track.optString("VideoId").ifBlank { null } else null
        require(videoId == null || youtubeIdPattern.matches(videoId)) { "Identificador de YouTube Music inválido." }
        require(videoId != null || filename.isNotBlank()) { "Hay una pista sin nombre de archivo." }
        ProjectTrack(UUID.fromString(track.getString("Id")).toString(), filename, videoId,
            track.optString("Title").take(500), track.optString("Artist").take(500), track.optInt("Duration", -1))
    }
    val ids = tracks.map(ProjectTrack::id).toSet()
    require(ids.size == tracks.size) { "El proyecto repite identificadores de pista." }
    if (!android) require(tracks.isNotEmpty() || (root.isNull("TrackA") && root.isNull("TrackB"))) {
        "Este archivo es un proyecto de dos pistas. Esta importación admite proyectos de playlist."
    }

    val options = document.getJSONArray("Mixes")
    require(options.length() <= 2_000) { "El proyecto contiene demasiadas transiciones." }
    val mixes = List(options.length()) { index ->
        val item = options.getJSONObject(index)
        val from = UUID.fromString(item.getString("From")).toString()
        val to = UUID.fromString(item.getString("To")).toString()
        require(from != to && from in ids && to in ids) { "Hay una transición con pistas inválidas." }
        val settings = item.getJSONObject("Settings")
        ProjectMix(from, to, if (android) settings.mixSettings() else adaptWindowsMix(settings))
    }
    require(mixes.distinctBy { it.from to it.to }.size == mixes.size) { "El proyecto repite transiciones." }
    return LatteProject(title, tracks, mixes, windows = !android)
}

private fun adaptWindowsMix(settings: JSONObject): MixSettings {
    val seconds = settings.optDouble("MixSeconds").takeIf(Double::isFinite)
    val incoming = settings.optDouble("StartB", 0.0).takeIf(Double::isFinite)
    return MixSettings(
        seconds = seconds?.roundToInt()?.coerceIn(1, 60) ?: 8,
        incomingOffset = incoming?.roundToInt()?.coerceIn(0, 60) ?: 0,
        curve = when (settings.optInt("Volume")) {
            1 -> MixCurve.Overlap
            2 -> MixCurve.FadeInOut
            3 -> MixCurve.CutFadeOut
            4 -> MixCurve.CutFadeIn
            5 -> MixCurve.Cut
            else -> MixCurve.Smooth
        },
        syncTempo = settings.optBoolean("Sync", true),
        eq = when (settings.optInt("Eq")) {
            1, 4 -> MixEq.BassSwap
            2 -> MixEq.BassEnd
            3 -> MixEq.BassStart
            5 -> MixEq.BassFast
            6 -> MixEq.BassLong
            else -> MixEq.None
        },
        filter = when (settings.optInt("Filter")) {
            1 -> MixFilter.LowOutgoing
            2 -> MixFilter.LowIncoming
            3 -> MixFilter.LowBoth
            4 -> MixFilter.Split
            5 -> MixFilter.HighOutgoing
            7 -> MixFilter.HighBoth
            8 -> MixFilter.ReverseSplit
            9, 10 -> MixFilter.HighMidOutgoing
            6 -> MixFilter.HighIncoming
            else -> MixFilter.None
        },
        effect = when (settings.optInt("Effect")) {
            1 -> MixEffect.ReverbMid
            2, 3 -> MixEffect.Reverb
            4, 5, 10 -> MixEffect.Echo
            6, 7, 11 -> MixEffect.EchoThreeQuarters
            8, 9 -> MixEffect.EchoBeat
            else -> MixEffect.None
        }
    )
}
