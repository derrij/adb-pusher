package com.adbpusher.app.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager

/**
 * Обнаружение ADB-устройств через mDNS/DNS-SD.
 *
 * Ищем два типа:
 *  - "_adb._tcp"              — классический adb по TCP (обычно порт 5555), подходит нам;
 *  - "_adb-tls-connect._tcp"  — Android 11+ wireless debugging (TLS + pairing), пока не поддерживается
 *                               и показывается помеченным как "TLS".
 */
class MdnsDiscovery(
    context: Context,
    private val onDevice: (FoundDevice) -> Unit,
) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(NsdManager::class.java)
    private val wifiManager = appContext.getSystemService(WifiManager::class.java)
    private var multicastLock: WifiManager.MulticastLock? = null
    private val seen = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private val resolveListener = object : NsdManager.ResolveListener {
        override fun onServiceResolved(info: NsdServiceInfo) {
            val host = info.host?.hostAddress ?: return
            val port = info.port
            if (port !in 1..65535) return
            val tls = info.serviceType?.contains("tls") == true
            if (!seen.add("$host:$port")) return
            onDevice(FoundDevice(host, port, DeviceSource.Mdns, tls))
        }

        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {
            // сервис мог исчезнуть между found и resolve — не страшно
        }
    }

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String?) {}
        override fun onServiceFound(info: NsdServiceInfo) {
            if (info.serviceType?.startsWith("_adb") != true) return
            try {
                nsdManager.resolveService(info, resolveListener)
            } catch (_: Exception) {
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) {}
        override fun onDiscoveryStopped(serviceType: String?) {}
        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
    }

    fun start() {
        try {
            multicastLock = wifiManager?.createMulticastLock("adb-pusher-mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
        for (type in listOf("_adb._tcp", "_adb-tls-connect._tcp")) {
            try {
                nsdManager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        try {
            nsdManager.stopServiceDiscovery(discoveryListener)
        } catch (_: Exception) {
        }
        try {
            multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
    }
}
