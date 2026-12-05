package app.espresso.mixer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal object Network {
    private val fallback by lazy {
        val transport = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
        listOf(
            resolver(transport, "https://cloudflare-dns.com/dns-query",
                byteArrayOf(1, 1, 1, 1), byteArrayOf(1, 0, 0, 1)),
            resolver(transport, "https://dns.google/dns-query",
                byteArrayOf(8, 8, 8, 8), byteArrayOf(8, 8, 4, 4))
        )
    }

    private fun resolver(transport: OkHttpClient, url: String, vararg addresses: ByteArray): Dns =
        DnsOverHttps.Builder()
            .client(transport)
            .url(url.toHttpUrl())
            .bootstrapDnsHosts(addresses.map(InetAddress::getByAddress))
            .includeIPv6(false)
            .build()

    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(fallbackDns(Dns.SYSTEM) { fallback })
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    fun failureMessage(error: Throwable, service: String): String? =
        if (generateSequence(error) { it.cause }.take(12).any { it is UnknownHostException })
            "La red no pudo encontrar $service. Comprueba la conexión y vuelve a intentar."
        else null

    fun connectionMessage(context: Context): String? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val active = manager.activeNetwork ?: return "Android no tiene una red activa. Conecta el teléfono a Wi-Fi o datos móviles."
        val capabilities = manager.getNetworkCapabilities(active) ?: return null
        return when {
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) ->
                "La red requiere iniciar sesión antes de usar Internet."
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ->
                "Android no ha confirmado que esta red tenga Internet. Prueba con otra red."
            else -> null
        }
    }

}

private val fallbackHosts = setOf("api.github.com", "github.com", "youtubei.googleapis.com",
    "music.youtube.com", "www.youtube.com", "i.ytimg.com", "youtube.com")

internal fun fallbackDns(system: Dns, alternates: () -> List<Dns>): Dns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> = try {
        system.lookup(hostname)
    } catch (error: UnknownHostException) {
        if (hostname !in fallbackHosts && !hostname.endsWith(".githubusercontent.com") &&
            !hostname.endsWith(".googlevideo.com") && !hostname.endsWith(".googleusercontent.com") &&
            !hostname.endsWith(".ggpht.com")) throw error
        alternates().firstNotNullOfOrNull { alternate ->
            try {
                alternate.lookup(hostname).takeIf { it.isNotEmpty() }
            } catch (alternateError: UnknownHostException) {
                if (alternateError !== error) error.addSuppressed(alternateError)
                null
            }
        } ?: throw error
    }
}
