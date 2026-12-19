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

private fun Envelope.json() = JSONObject().put("Start", start).put("Middle", middle).put("End", end)
private fun MixEnvelopes.json() = JSONObject().put("A", outgoing.json()).put("B", incoming.json())

private fun JSONObject.envelope(fallback: Envelope) = Envelope(
    optDouble("Start", fallback.start.toDouble()).toFloat().finiteGain(fallback.start),
    optDouble("Middle", fallback.middle.toDouble()).toFloat().finiteGain(fallback.middle),
    optDouble("End", fallback.end.toDouble()).toFloat().finiteGain(fallback.end),
)

private fun Float.finiteGain(fallback: Float) = if (isFinite()) coerceIn(0f, 1f) else fallback

private fun JSONObject.curves(key: String, fallback: MixEnvelopes): MixEnvelopes {
    val value = optJSONObject(key) ?: return fallback
    return MixEnvelopes(
        value.optJSONObject("A")?.envelope(fallback.outgoing) ?: fallback.outgoing,
        value.optJSONObject("B")?.envelope(fallback.incoming) ?: fallback.incoming,
    )
}

private fun JSONObject.advanced(windows: Boolean = false) = AdvancedTransition(
    bars = if (windows && !isNull("MixSeconds")) 0 else optInt("Bars").takeIf { it in listOf(1, 2, 4, 8, 16) } ?: 0,
    overlapLimit = optDouble("OverlapLimit", 0.0).toFloat().takeIf { it.isFinite() && it in 0f..120f } ?: 0f,
    targetBpm = optInt("TargetBpm").takeIf { it in 40..179 } ?: 0,
    loopBeats = optInt("LoopBeats").takeIf { it in listOf(1, 2, 4, 8, 16) } ?: 0,
    startA = optDouble("StartA").toFloat().takeIf { it.isFinite() && it in 0f..86_400f },
    startB = optDouble("StartB").toFloat().takeIf { it.isFinite() && it in 0f..86_400f },
    volume = curves("VolumeCurve", MixEnvelopes.Crossfade),
    eq = curves("EqCurve", MixEnvelopes.Bass),
    filter = curves("FilterCurve", MixEnvelopes.Filter),
    bpmA = optInt("BpmA").takeIf { it in 40..240 } ?: 0,
    bpmB = optInt("BpmB").takeIf { it in 40..240 } ?: 0,
    mixSeconds = optDouble("MixSeconds").takeIf { it.isFinite() && it in .1..60.0 },
)

private fun AdvancedTransition.json() = JSONObject()
    .put("Bars", bars)
    .put("OverlapLimit", overlapLimit)
    .put("TargetBpm", targetBpm)
    .put("LoopBeats", loopBeats)
    .put("StartA", startA)
    .put("StartB", startB)
    .put("VolumeCurve", volume.json())
    .put("EqCurve", eq.json())
    .put("FilterCurve", filter.json())
    .put("BpmA", bpmA)
    .put("BpmB", bpmB)
    .put("MixSeconds", mixSeconds)

internal fun MixSettings.toJson() = JSONObject()
    .put("seconds", seconds)
    .put("outgoingOffset", outgoingOffset)
    .put("incomingOffset", incomingOffset)
    .put("curve", curve.name)
    .put("syncTempo", syncTempo)
    .put("eq", eq.name)
    .put("filter", filter.name)
    .put("effect", effect.name)
    .put("effectLevel", effectLevel)
    .put("echoFeedback", echoFeedback)
    .put("echoRepeats", echoRepeats)
    .put("reverbSeconds", reverbSeconds)
    .put("matchLevels", matchLevels)
    .put("advanced", advanced.json())
    .put("automatic", automatic)

internal fun JSONObject.mixSettings() = MixSettings(
    optInt("seconds", 8).coerceIn(1, 60),
    optInt("outgoingOffset").coerceIn(0, 60),
    optInt("incomingOffset").coerceIn(0, 60),
    MixCurve.entries.find { it.name == optString("curve") } ?: MixCurve.Smooth,
    optBoolean("syncTempo", true),
    MixEq.entries.find { it.name == optString("eq") } ?: MixEq.None,
    MixFilter.entries.find { it.name == optString("filter") } ?: MixFilter.None,
    MixEffect.entries.find { it.name == optString("effect") } ?: MixEffect.None,
    optJSONObject("advanced")?.advanced() ?: AdvancedTransition(
        bars = optInt("bars").takeIf { it in listOf(1, 2, 4, 8, 16) } ?: 0,
        loopBeats = optInt("loopBeats").takeIf { it in listOf(1, 2, 4) } ?: 0,
        mixSeconds = optInt("extraMs").takeIf { it in 1..999 && optInt("bars") == 0 }
            ?.let { optInt("seconds", 8).coerceIn(1, 59) + it / 1000.0 },
    ),
    effectLevel = optInt("effectLevel", 30).coerceIn(0, 100),
    echoFeedback = optInt("echoFeedback", 50).coerceIn(0, 85),
    echoRepeats = optInt("echoRepeats", 4).coerceIn(1, 8),
    reverbSeconds = optDouble("reverbSeconds", 1.6).takeIf { it in .4..3.0 } ?: 1.6,
    matchLevels = optBoolean("matchLevels", true),
    automatic = optBoolean("automatic"),
).let { mix ->
    // The earlier Auto preset was saved without an identifier. Recognize its untouched defaults.
    val advanced = mix.advanced
    val legacyAuto = !has("automatic") && mix.curve == MixCurve.Overlap && mix.eq == MixEq.BassSwap &&
        mix.filter == MixFilter.LowIncoming && mix.effect == MixEffect.None && mix.syncTempo &&
        mix.outgoingOffset == 0 && mix.incomingOffset == 0 && advanced.bars == 8 &&
        advanced.targetBpm == 0 && advanced.overlapLimit == 0f && advanced.loopBeats == 0 &&
        advanced.startA == null && advanced.startB == null && advanced.mixSeconds == null
    if (legacyAuto) mix.copy(automatic = true) else mix
}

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
        curve = if (settings.optInt("Preset", -1) == 11) MixCurve.None else when (settings.optInt("Volume")) {
            1 -> MixCurve.Overlap
            2 -> MixCurve.FadeInOut
            3 -> MixCurve.CutFadeOut
            4 -> MixCurve.CutFadeIn
            5 -> MixCurve.Cut
            6 -> MixCurve.Custom
            7 -> MixCurve.RampCut
            else -> MixCurve.Smooth
        },
        syncTempo = settings.optBoolean("Sync", true),
        eq = when (settings.optInt("Eq")) {
            1 -> MixEq.BassSwap
            4 -> MixEq.ThreeBands
            7 -> MixEq.Custom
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
            9 -> MixFilter.HighMidOutgoing
            10 -> MixFilter.NoiseOut
            11 -> MixFilter.Custom
            6 -> MixFilter.HighIncoming
            else -> MixFilter.None
        },
        effect = when (settings.optInt("Effect")) {
            1 -> MixEffect.ReverbMid
            2 -> MixEffect.ReverbCut
            3 -> MixEffect.Reverb
            4 -> MixEffect.EchoHalfCut
            5 -> MixEffect.Echo
            6 -> MixEffect.EchoThreeQuartersCut
            7 -> MixEffect.EchoThreeQuarters
            8 -> MixEffect.EchoBeatCut
            9 -> MixEffect.EchoBeat
            10 -> MixEffect.DelayHalfCut
            11 -> MixEffect.DelayThreeQuartersCut
            else -> MixEffect.None
        },
        effectLevel = settings.optInt("EffectLevel", 30).coerceIn(0, 100),
        echoFeedback = settings.optInt("EchoFeedback", 50).coerceIn(0, 85),
        echoRepeats = settings.optInt("EchoRepeats", 4).coerceIn(1, 8),
        reverbSeconds = settings.optDouble("ReverbSeconds", 1.6).takeIf { it in .4..3.0 } ?: 1.6,
        matchLevels = settings.optBoolean("MatchLevels", true),
        advanced = settings.advanced(windows = true),
    )
}
