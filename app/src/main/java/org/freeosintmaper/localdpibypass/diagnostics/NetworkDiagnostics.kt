package org.freeosintmaper.localdpibypass.diagnostics

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class DiagnosticReport(
    val networkName: String,
    val dnsStatus: String,
    val dnsElapsedMs: Long?,
    val ipv4Addresses: List<String>,
    val ipv6Addresses: List<String>,
    val httpsStatus: String,
    val httpsElapsedMs: Long?
)

object NetworkDiagnostics {
    private const val PROBE_HOST = "example.com"
    private const val PROBE_URL = "https://example.com/"

    suspend fun run(context: Context): DiagnosticReport = withContext(Dispatchers.IO) {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        val activeNetwork = connectivityManager.activeNetwork
        val capabilities = activeNetwork?.let {
            connectivityManager.getNetworkCapabilities(it)
        }
        val networkName = describeNetwork(capabilities)

        val dnsStartedAt = SystemClock.elapsedRealtime()
        val dnsResult = runCatching {
            InetAddress.getAllByName(PROBE_HOST).toList()
        }
        val dnsElapsed = if (dnsResult.isSuccess) {
            SystemClock.elapsedRealtime() - dnsStartedAt
        } else {
            null
        }
        val addresses = dnsResult.getOrDefault(emptyList())

        val ipv4 = addresses
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }

        val ipv6 = addresses
            .filterIsInstance<Inet6Address>()
            .mapNotNull { it.hostAddress }

        val dnsStatus = if (addresses.isNotEmpty()) {
            "Успешно"
        } else {
            "Ошибка: " + (dnsResult.exceptionOrNull()?.javaClass?.simpleName ?: "нет ответов")
        }

        val httpsStartedAt = SystemClock.elapsedRealtime()
        var httpsElapsed: Long? = null
        var httpsStatus: String
        var connection: HttpsURLConnection? = null

        try {
            connection = (URL(PROBE_URL).openConnection() as HttpsURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                requestMethod = "HEAD"
                instanceFollowRedirects = true
            }
            connection.connect()
            val responseCode = connection.responseCode
            httpsElapsed = SystemClock.elapsedRealtime() - httpsStartedAt
            httpsStatus = if (responseCode in 200..399) {
                "Успешно (HTTP " + responseCode + ")"
            } else {
                "Ответ HTTP " + responseCode
            }
        } catch (error: Exception) {
            httpsElapsed = SystemClock.elapsedRealtime() - httpsStartedAt
            httpsStatus = "Ошибка: " + error.javaClass.simpleName
        } finally {
            connection?.disconnect()
        }

        DiagnosticReport(
            networkName = networkName,
            dnsStatus = dnsStatus,
            dnsElapsedMs = dnsElapsed,
            ipv4Addresses = ipv4,
            ipv6Addresses = ipv6,
            httpsStatus = httpsStatus,
            httpsElapsedMs = httpsElapsed
        )
    }

    private fun describeNetwork(capabilities: NetworkCapabilities?): String {
        if (capabilities == null) return "Нет активной сети"

        val transports = buildList {
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("Wi-Fi")
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("Мобильная сеть")
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("Ethernet")
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("Bluetooth")
        }

        return transports.takeIf { it.isNotEmpty() }?.joinToString(" + ")
            ?: "Неизвестный тип сети"
    }
}
