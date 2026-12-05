package app.espresso.mixer

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal object Network {
    private val fallback by lazy {
        DnsOverHttps.Builder()
            .client(OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).build())
            .url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)),
                InetAddress.getByAddress(byteArrayOf(8, 8, 4, 4))
            )
            .includeIPv6(false)
            .build()
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(fallbackDns(Dns.SYSTEM) { fallback })
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    fun failureMessage(error: Throwable, service: String): String? =
        if (generateSequence(error) { it.cause }.take(12).any { it is UnknownHostException })
            "La red no pudo encontrar $service. Comprueba la conexión y vuelve a intentar."
        else null
}

private val fallbackHosts = setOf("api.github.com", "github.com", "youtubei.googleapis.com",
    "music.youtube.com", "www.youtube.com", "i.ytimg.com", "youtube.com")

internal fun fallbackDns(system: Dns, alternate: () -> Dns): Dns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> = try {
        system.lookup(hostname)
    } catch (error: UnknownHostException) {
        if (hostname !in fallbackHosts && !hostname.endsWith(".githubusercontent.com") &&
            !hostname.endsWith(".googlevideo.com")) throw error
        try {
            alternate().lookup(hostname).takeIf { it.isNotEmpty() } ?: throw error
        } catch (alternateError: UnknownHostException) {
            if (alternateError !== error) error.addSuppressed(alternateError)
            throw error
        }
    }
}
