package org.freeosintmaper.localdpibypass.network

import android.net.VpnService

/**
 * JNI bridge to the loopback-only SOCKS5 server.
 *
 * Every outbound destination socket is passed to VpnService.protect(fd)
 * before connect(), preventing the proxy's own socket from re-entering TUN.
 */
internal object NativeSocksProxy {
    init {
        System.loadLibrary("localdpi")
    }

    external fun nativeStart(
        vpnService: VpnService,
        port: Int,
        splitOffset: Int,
        targetHosts: Array<String>,
        username: String,
        password: String
    ): Boolean

    external fun nativeStop(): Boolean

    external fun nativeIsRunning(): Boolean
}
