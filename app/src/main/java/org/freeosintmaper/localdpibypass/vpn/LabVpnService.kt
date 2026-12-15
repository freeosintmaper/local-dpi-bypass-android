package org.freeosintmaper.localdpibypass.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import org.freeosintmaper.localdpibypass.MainActivity
import org.freeosintmaper.localdpibypass.network.NativeSocksProxy
import hev.htproxy.TProxyService
import java.io.File
import java.util.UUID

class LabVpnService : VpnService() {
    private var tunInterface: ParcelFileDescriptor? = null
    private var tunnelStarted = false
    private var proxyStarted = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                publishState(false, "Лабораторный VPN остановлен")
                stopSelf(startId)
            }

            ACTION_START -> {
                startForegroundCompat()
                try {
                    startTunnel(intent)
                    publishState(true, "VPN активен: выбраны только указанные приложения")
                } catch (error: Exception) {
                    stopTunnel()
                    publishState(false, error.message ?: error.javaClass.simpleName)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
            }

            else -> {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(intent: Intent) {
        stopTunnel()

        val allowedPackages = intent.getStringArrayListExtra(EXTRA_PACKAGES)
            ?.distinct()
            ?.filter { it.isNotBlank() }
            .orEmpty()

        require(allowedPackages.isNotEmpty()) {
            "Сначала выберите хотя бы одно приложение."
        }
        require(packageName !in allowedPackages) {
            "Само приложение Local DPI Bypass нельзя включать в список тестируемых."
        }

        val splitOffset = intent.getIntExtra(EXTRA_SPLIT_OFFSET, 0).coerceIn(0, 16384)
        val targetHosts = intent.getStringArrayListExtra(EXTRA_TARGET_HOSTS)
            ?.map(::normalizeHost)
            ?.filter { it.isNotBlank() }
            ?.distinct()
            .orEmpty()

        require(splitOffset == 0 || targetHosts.isNotEmpty()) {
            "Для профиля фрагментации добавьте тестовые домены SNI."
        }

        val builder = Builder()
            .setSession("Local DPI Bypass — Per-App Lab")
            .setMtu(TUN_MTU)
            .addAddress(TUN_IPV4, 32)
            .addAddress(TUN_IPV6, 128)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .addDnsServer(MAPPED_DNS)

        for (appPackage in allowedPackages) {
            @Suppress("DEPRECATION")
            packageManager.getApplicationInfo(appPackage, 0)
            builder.addAllowedApplication(appPackage)
        }

        val establishedTun = builder.establish()
            ?: throw IllegalStateException("Android не создал TUN-интерфейс. Проверьте VPN-разрешение.")

        tunInterface = establishedTun

        val username = UUID.randomUUID().toString().replace("-", "")
        val password = UUID.randomUUID().toString().replace("-", "")

        val nativeStarted = NativeSocksProxy.nativeStart(
            vpnService = this,
            port = SOCKS_PORT,
            splitOffset = splitOffset,
            targetHosts = targetHosts.toTypedArray(),
            username = username,
            password = password
        )
        check(nativeStarted) {
            "Не удалось запустить локальный SOCKS5-сервер на 127.0.0.1:$SOCKS_PORT."
        }
        proxyStarted = true

        val configFile = File(filesDir, "hev-socks5-tunnel.yml")
        configFile.writeText(
            """
            tunnel:
              name: tun0
              mtu: $TUN_MTU
              ipv4: $TUN_IPV4
              ipv6: '$TUN_IPV6'
              icmp: 'off'

            socks5:
              address: 127.0.0.1
              port: $SOCKS_PORT
              username: $username
              password: $password
              udp: 'udp'

            mapdns:
              address: $MAPPED_DNS
              port: 53
              network: 198.18.0.0
              netmask: 255.255.0.0
              cache-size: 4096

            misc:
              connect-timeout: 10000
              tcp-read-write-timeout: 300000
              udp-read-write-timeout: 60000
              log-level: warn
            """.trimIndent()
        )

        val started = TProxyService.TProxyStartService(configFile.absolutePath, establishedTun.fd)
        check(started) {
            "hev-socks5-tunnel не смог запуститься. Посмотрите журнал Android."
        }
        tunnelStarted = true
    }

    private fun normalizeHost(host: String): String =
        host.trim()
            .lowercase()
            .removePrefix("*. ")
            .removePrefix("*.")
            .trim('.')

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Лабораторный VPN",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Состояние локального VPN для выбранных приложений"
                }
            )
        }

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Local DPI Bypass — лаборатория")
            .setContentText("Маршрутизируются только выбранные приложения")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopTunnel() {
        if (tunnelStarted) {
            runCatching { TProxyService.TProxyStopService() }
            tunnelStarted = false
        }
        if (proxyStarted) {
            runCatching { NativeSocksProxy.nativeStop() }
            proxyStarted = false
        }
        runCatching { tunInterface?.close() }
        tunInterface = null
        getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_ACTIVE, false)
            .apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun publishState(active: Boolean, message: String) {
        getSharedPreferences(PREFERENCES, MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_ACTIVE, active)
            .apply()

        sendBroadcast(
            Intent(ACTION_STATE)
                .setPackage(packageName)
                .putExtra(EXTRA_STATE_ACTIVE, active)
                .putExtra(EXTRA_STATE_MESSAGE, message)
        )
    }

    override fun onRevoke() {
        stopTunnel()
        publishState(false, "Android отозвал VPN-разрешение")
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "org.freeosintmaper.localdpibypass.vpn.START"
        const val ACTION_STOP = "org.freeosintmaper.localdpibypass.vpn.STOP"
        const val ACTION_STATE = "org.freeosintmaper.localdpibypass.vpn.STATE"

        const val EXTRA_PACKAGES = "allowed_packages"
        const val EXTRA_SPLIT_OFFSET = "split_offset"
        const val EXTRA_TARGET_HOSTS = "target_hosts"
        const val EXTRA_STATE_ACTIVE = "state_active"
        const val EXTRA_STATE_MESSAGE = "state_message"

        const val PREFERENCES = "local_dpi_preferences"
        const val PREF_ACTIVE = "vpn_active"

        private const val CHANNEL_ID = "local_dpi_lab_vpn"
        private const val NOTIFICATION_ID = 4210
        private const val TUN_MTU = 1500
        private const val SOCKS_PORT = 1080
        private const val TUN_IPV4 = "198.18.0.1"
        private const val TUN_IPV6 = "fc00::1"
        private const val MAPPED_DNS = "198.18.0.2"
    }
}
