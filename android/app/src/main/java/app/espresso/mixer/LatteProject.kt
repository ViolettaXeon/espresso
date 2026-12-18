package app.espresso.mixer

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

internal data class ProjectTrack(val id: String, val filename: String)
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
    .put("effectLevel", effectLevel)
    .put("echoFeedback", echoFeedback)
    .put("echoRepeats", echoRepeats)
    .put("reverbSeconds", reverbSeconds)
    .put("matchLevels", matchLevels)
    .put("extraMs", extraMs)
    .put("bars", bars)
    .put("loopBeats", loopBeats)
    .put("outgoingOffset", outgoingOffset)
    .put("incomingOffset", incomingOffset)
    .put("curve", curve.name)
    .put("syncTempo", syncTempo)
    .put("eq", eq.name)
    .put("filter", filter.name)
    .put("effect", effect.name)

internal fun JSONObject.mixSettings() = MixSettings(
    optInt("seconds", 8).coerceIn(1, 30),
    optInt("outgoingOffset").coerceIn(0, 30),
    optInt("incomingOffset").coerceIn(0, 30),
    MixCurve.entries.find { it.name == optString("curve") } ?: MixCurve.Smooth,
    optBoolean("syncTempo", true),
    MixEq.entries.find { it.name == optString("eq") } ?: MixEq.None,
    MixFilter.entries.find { it.name == optString("filter") } ?: MixFilter.None,
    MixEffect.entries.find { it.name == optString("effect") } ?: MixEffect.None,
    optInt("bars").takeIf { it in listOf(1, 2, 4, 8, 16) } ?: 0,
    optInt("loopBeats").takeIf { it in listOf(1, 2, 4) } ?: 0,
    optInt("extraMs").coerceIn(0, 999),
    optInt("effectLevel", 30).coerceIn(0, 100),
    optInt("echoFeedback", 50).coerceIn(0, 85),
    optInt("echoRepeats", 4).coerceIn(1, 8),
    optDouble("reverbSeconds", 1.6).takeIf { it in .4..3.0 } ?: 1.6,
    optBoolean("matchLevels", true)
)

internal fun LatteProject.encode() = JSONObject()
    .put("Format", androidFormat)
    .put("Version", 1)
    .put("Playlist", JSONObject()
        .put("Name", title)
        .put("Tracks", JSONArray(tracks.map { JSONObject().put("Id", it.id).put("Filename", it.filename) }))
        .put("Mixes", JSONArray(mixes.map {
            JSONObject().put("From", it.from).put("To", it.to).put("Settings", it.settings.toJson())
        })))
    .toString(2)

internal fun decodeLatteProject(json: String): LatteProject {
    val root = JSONObject(json)
    val android = root.optString("Format") == androidFormat
    val version = root.getInt("Version")
    require(if (android) version == 1 else version in 2..3) { "La versión de este proyecto no es compatible." }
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
        require(filename.isNotBlank()) { "Hay una pista sin nombre de archivo." }
        ProjectTrack(UUID.fromString(track.getString("Id")).toString(), filename)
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
        effectLevel = settings.optInt("EffectLevel", 30).coerceIn(0, 100),
        echoFeedback = settings.optInt("EchoFeedback", 50).coerceIn(0, 85),
        echoRepeats = settings.optInt("EchoRepeats", 4).coerceIn(1, 8),
        reverbSeconds = settings.optDouble("ReverbSeconds", 1.6).takeIf { it in .4..3.0 } ?: 1.6,
        matchLevels = settings.optBoolean("MatchLevels", true),
        seconds = seconds?.toInt()?.coerceIn(1, 30) ?: 8,
        extraMs = if (seconds != null && seconds >= 1 && seconds < 30) ((seconds % 1) * 1000).roundToInt().coerceAtMost(999) else 0,
        bars = if (seconds == null) settings.optInt("Bars").takeIf { it in listOf(1, 2, 4, 8, 16) } ?: 0 else 0,
        loopBeats = settings.optInt("LoopBeats").takeIf { it in listOf(1, 2, 4) } ?: 0,
        incomingOffset = incoming?.roundToInt()?.coerceIn(0, 30) ?: 0,
        curve = when (settings.optInt("Volume")) {
            1 -> MixCurve.Overlap
            4, 7 -> MixCurve.RampCut
            5 -> MixCurve.Cut
            else -> MixCurve.Smooth
        },
        syncTempo = settings.optBoolean("Sync", true),
        eq = when (settings.optInt("Eq")) {
            3 -> MixEq.BassStart
            4 -> MixEq.ThreeBands
            1, 2, 5, 6 -> MixEq.BassSwap
            else -> MixEq.None
        },
        filter = when (settings.optInt("Filter")) {
            1 -> MixFilter.LowOutgoing
            2 -> MixFilter.LowIncoming
            3 -> MixFilter.LowBoth
            4, 8 -> MixFilter.Split
            7 -> MixFilter.HighBoth
            5, 9 -> MixFilter.HighOutgoing
            6 -> MixFilter.HighIncoming
            else -> MixFilter.None
        },
        effect = when (settings.optInt("Effect")) {
            in 1..3 -> MixEffect.Reverb
            6, 7, 11 -> MixEffect.EchoThreeQuarters
            4, 5, 8, 9, 10 -> MixEffect.Echo
            else -> MixEffect.None
        }
    )
}
