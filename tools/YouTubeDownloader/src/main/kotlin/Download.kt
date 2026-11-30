// SPDX-License-Identifier: GPL-3.0-only
package espresso.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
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
import okhttp3.Request
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--version"))) {
        println("Espresso YouTube Downloader 1.0")
        return
    }
    val catalogRequest = args.firstOrNull() in setOf("--search", "--browse")
    if (!catalogRequest && (args.size != 2 || !Regex("[A-Za-z0-9_-]{11}").matches(args[0]))) exitProcess(2)
    try {
        runBlocking {
            HttpClient(OkHttp) {
                install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            }.use { http ->
                val client = InnerTube(httpClient = http)
                try {
                    if (catalogRequest) {
                        println(catalog(client, args))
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
                        .withStreamCapabilities(allowHls = false, allowSabr = false, allowBoundedRange = false)
                    val stream = extractor.extract(id, hints, audioQuality = AudioQuality.HIGH)
                        ?: error("No direct audio stream")
                    check(stream.mediaMetadata?.isLive != true)
                    val extension = when (stream.mimeType?.substringBefore(';')) {
                        "audio/mp4" -> "m4a"
                        "audio/webm" -> "webm"
                        else -> error("Unsupported audio")
                    }
                    val request = Request.Builder().url(stream.audioUrl)
                    stream.headers.forEach { (key, value) -> request.header(key, value) }
                    val media = OkHttpClient.Builder().callTimeout(120, TimeUnit.SECONDS)
                        .followRedirects(false).build()
                    media.newCall(request.build()).execute().use { response ->
                        check(response.code == 200)
                        val body = response.body ?: error("Empty audio")
                        val contentType = body.contentType()
                        check(contentType == null || contentType.type == "audio" ||
                            contentType.type == "video" || contentType.toString() == "application/octet-stream")
                        val file = destination.resolve("audio.$extension")
                        body.byteStream().use { input -> Files.copy(input, file) }
                        val size = Files.size(file)
                        check(size > 0 && (body.contentLength() < 0 || size == body.contentLength()))
                        check(stream.contentLengthBytes == null || size == stream.contentLengthBytes)
                    }
                    println(buildJsonObject {
                        put("extension", extension)
                        put("title", stream.mediaMetadata?.title ?: id)
                        put("artist", stream.mediaMetadata?.author ?: "")
                    })
                } finally {
                    client.close()
                }
            }
        }
    } catch (_: Exception) {
        // Resolver exceptions can contain signed URLs and request headers.
        System.err.println("No se pudo descargar una pista completa.")
        exitProcess(1)
    }
}
