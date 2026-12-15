package com.adbpusher.app.net

import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Найденное устройство с открытым ADB-портом. */
enum class DeviceSource { Scan, Mdns }

data class FoundDevice(
    val host: String,
    val port: Int,
    val source: DeviceSource,
    val tls: Boolean = false, // true = wireless debugging (TLS, пока не поддерживается)
)

/**
 * Поиск устройств с ADB по Wi-Fi:
 *  1. Быстрый скан локальной подсети на открытом порту (по умолчанию 5555)
 *     с активной проверкой — отправляем CNXN и ждём ответный CNXN.
 *  2. (см. MdnsDiscovery) — обнаружение через mDNS.
 */
class NetworkScanner(private val port: Int = 5555) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val concurrency = Semaphore(64)
    private val maxHostsPerSubnet = 512

    /** Сканирует подсеть; [onFound] вызывается из фоновых потоков — публикуйте результат в UI безопасно. @return число найденных устройств */
    suspend fun sweep(onFound: (FoundDevice) -> Unit): Int {
        val targets = localHosts()
        val found = AtomicInteger(0)
        val jobs = targets.map { ip ->
            scope.launch {
                concurrency.withPermit {
                    if (probe(ip, port)) {
                        found.incrementAndGet()
                        onFound(FoundDevice(ip, port, DeviceSource.Scan))
                    }
                }
            }
        }
        jobs.forEach { it.join() }
        return found.get()
    }

    /**
     * Активный пробник: подключаемся и выполняем минимальный ADB-хэнддейк.
     * Возвращает true только если на том конце действительно adbd.
     */
    fun probe(host: String, port: Int): Boolean = try {
        Socket().use { socket ->
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), 400)
            socket.soTimeout = 1000

            val banner = "host::".toByteArray(Charsets.US_ASCII)
            // data_check = простая сумма байтов (старые adbd отбрасывают пакеты с нулевой)
            var checksum = 0
            for (b in banner) checksum += b.toInt() and 0xFF
            val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(AdbConstants.CNXN)
                .putInt(AdbConstants.VERSION)
                .putInt(AdbConstants.MAX_PAYLOAD)
                .putInt(banner.size)
                .putInt(checksum)
                .putInt(AdbConstants.CNXN.inv())
            socket.getOutputStream().apply {
                write(header.array())
                write(banner)
                flush()
            }

            val response = ByteArray(24)
            var offset = 0
            while (offset < 24) {
                val n = socket.getInputStream().read(response, offset, 24 - offset)
                if (n < 0) break
                offset += n
            }
            if (offset < 24) return false
            val buffer = ByteBuffer.wrap(response).order(ByteOrder.LITTLE_ENDIAN)
            val command = buffer.int
            buffer.int
            buffer.int
            val length = buffer.int
            buffer.int
            val magic = buffer.int
            if (magic != command.inv()) return false
            // adbd отвечает CNXN, либо AUTH (если требуется авторизация) — оба варианты = это ADB.
            (command == AdbConstants.CNXN || command == AdbConstants.AUTH) &&
                length in 0..1_048_576
        }
    } catch (e: Exception) {
        false
    }

    /** Адреса хостов в локальных IPv4-подсетях (ограничено [maxHostsPerSubnet] на подсеть). */
    private fun localHosts(): List<String> {
        val result = linkedSetOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (networkInterface in interfaces) {
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                for (address in networkInterface.inetAddresses) {
                    if (address !is Inet4Address) continue
                    if (address.isLoopbackAddress || address.isLinkLocalAddress) continue
                    val ifAddress = networkInterface.interfaceAddresses
                        .find { it.address == address } ?: continue
                    val prefix = ifAddress.networkPrefixLength.toInt()
                    if (prefix !in 16..30) continue

                    val ipInt = ByteBuffer.wrap(address.address)
                        .order(ByteOrder.BIG_ENDIAN).int
                    val mask = 0xFFFFFFFF.toInt() shl (32 - prefix)
                    val network = ipInt and mask
                    val total = 1 shl (32 - prefix)
                    val hosts = minOf(total - 2, maxHostsPerSubnet)
                    for (i in 1..hosts) {
                        val candidate = network + i
                        if (candidate == ipInt) continue
                        result += intToIp(candidate)
                    }
                }
            }
        } catch (_: Exception) {
            // нет доступа к сетевым интерфейсам — просто пустой список
        }
        return result.toList()
    }

    private fun intToIp(value: Int): String =
        "${(value ushr 24) and 0xFF}." +
            "${(value ushr 16) and 0xFF}." +
            "${(value ushr 8) and 0xFF}." +
            "${value and 0xFF}"
}

/** Локальная копия констант, чтобы не тянуть весь AdbProtocol в сетевой слой. */
private object AdbConstants {
    const val CNXN = 0x4e584e43
    const val AUTH = 0x48545541
    const val VERSION = 0x01000001
    const val MAX_PAYLOAD = 256 * 1024
}
