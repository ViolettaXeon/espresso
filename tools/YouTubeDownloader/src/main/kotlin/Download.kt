// SPDX-License-Identifier: GPL-3.0-only
package espresso.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.sabr.ExperimentalSabrApi
import kotlinx.coroutines.CancellationException
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

@OptIn(ExperimentalSabrApi::class)
fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--version"))) {
        println("Espresso YouTube Downloader 1.0")
        return
    }
    val catalogRequest = args.firstOrNull() in setOf("--search", "--browse", "--artist", "--library", "--private-browse", "--home")
    if (!catalogRequest && (args.size != 2 || !Regex("[A-Za-z0-9_-]{11}").matches(args[0]))) exitProcess(2)
    try {
        runBlocking {
            HttpClient(OkHttp) {
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            }.use { http ->
                val client = InnerTube(httpClient = http)
                try {
                    if (catalogRequest) {
                        println(if (args[0] in setOf("--library", "--private-browse")) privateCatalog(client, args) else catalog(client, args, http))
                        return@runBlocking
                    }
                    val id = args[0]
                    val destination = Path.of(args[1])
                    val config = RemotePlayerConfigStore(httpClient = http, repository = PlayerConfigRepository.disabled())
                    val cipher = YouTubeCipherService(http, config)
                    val extractor = InnerTubeExtractor(
                        configParser = YtConfigParserImpl(http, client, config, cipherService = cipher),
                        cipherService = cipher,
                        innerTube = client,
                    )
                    val hints = ContentHints(wantVideo = false)
                        .withStreamCapabilities(allowHls = false, allowSabr = true, allowBoundedRange = true)
                    val media = OkHttpClient.Builder().callTimeout(35, TimeUnit.SECONDS)
                        .followRedirects(false).build()
                    var failedProfile: String? = null
                    var failure: Exception? = null
                    repeat(2) { attempt ->
                        var file: Path? = null
                        try {
                            val stream = extractor.extract(id, hints.copy(sabrFirst = attempt > 0),
                                excludedClients = setOfNotNull(failedProfile), audioQuality = AudioQuality.HIGH)
                                ?: throw MediaFailure("NO_STREAM")
                            failedProfile = stream.profileId
                            if (stream.mediaMetadata?.isLive == true) throw MediaFailure("LIVE")
                            val mime = stream.sabrBootstrap?.mimeType ?: stream.mimeType
                            val extension = when (mime?.substringBefore(';')) {
                                "audio/mp4" -> "m4a"
                                "audio/webm" -> "webm"
                                else -> throw MediaFailure("FORMAT")
                            }
                            val target = destination.resolve("audio.$extension")
                            file = target
                            if (stream.sabrBootstrap != null) saveSabrAudio(http, stream, target)
                            else saveDirectAudio(media, stream.audioUrl, stream.headers, stream.contentLengthBytes,
                                stream.rangeChunkSizeBytes, target)
                            println(buildJsonObject {
                                put("extension", extension)
                                put("title", stream.mediaMetadata?.title ?: id)
                                put("artist", stream.mediaMetadata?.author ?: "")
                            })
                            return@runBlocking
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            if (file != null) Files.deleteIfExists(file)
                            if (error is StreamResolveException && error.reason in setOf(
                                    StreamResolveException.Reason.AGE_RESTRICTED, StreamResolveException.Reason.UNAVAILABLE))
                                throw error
                            failure = error
                        }
                    }
                    throw failure ?: MediaFailure("NO_STREAM")
                } finally {
                    client.close()
                }
            }
        }
    } catch (error: Exception) {
        // Report only stable categories; transport errors may contain signed URLs.
        val reason = when (error) {
            is MediaFailure -> error.code
            is StreamResolveException -> error.reason.name
            is java.io.IOException -> "NETWORK"
            else -> "TRANSPORT"
        }
        System.err.println("ESPRESSO_MEDIA:$reason")
        exitProcess(1)
    }
}
