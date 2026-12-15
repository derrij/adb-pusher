package com.adbpusher.app.adb

import com.adbpusher.app.R
import com.adbpusher.app.L10n
import android.util.Base64
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.util.zip.CRC32

/** Пакет ADB-протокола: 24-байтовый заголовок + полезная нагрузка. */
class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

/**
 * ADB-клиент поверх обычного TCP (режим `adb tcpip 5555`, НЕ TLS wireless debugging).
 *
 * Реализованы:
 *  - хэндшейк CNXN + авторизация AUTH (подпись токена PKCS#1 v1.5, затем
 *    публичный ключ в формате android_pubkey);
 *  - открытие сервисов (OPEN/OKAY/FAIL);
 *  - потоковая передача данных (WRTE/CLSE).
 */
class AdbConnection(
    private val host: String,
    private val port: Int,
    private val keyPair: KeyPair,
) : java.io.Closeable {
    companion object {
        const val HANDSHAKE_TIMEOUT_MS = 180_000 // ждём подтверждения на экране устройства
        const val IO_TIMEOUT_MS = 120_000

        /** android_pubkey: struct RSAPublicKey = 3*uint32 + 2*256 = 524 байт. */
        private const val ANDROID_PUBKEY_SIZE = 524
        private const val ANDROID_PUBKEY_MODULUS_SIZE = 256
    }

    private lateinit var socket: Socket
    private lateinit var input: BufferedInputStream
    private lateinit var output: BufferedOutputStream

    /** Максимальный размер полезной нагрузки одного WRTE-пакета (min нашего и устройства). */
    var maxData: Int = AdbProtocol.MAX_PAYLOAD
        private set

    var deviceBanner: String = ""
        private set

    private var nextLocalId = 1
    private val writeLock = Any()

    /**
     * Диагностический лог транспорта: каждый шаг хэндшейка и открытия сервисов.
     * Вызывается из рабочего потока — публикуйте результат в UI безопасно.
     */
    var onLog: ((String) -> Unit)? = null

    internal fun log(line: String) {
        try {
            onLog?.invoke(line)
        } catch (_: Exception) {
        }
    }

    /** Подключение + авторизация. Бросает IOException с понятным сообщением. */
    fun connect() {
        socket = Socket()
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(host, port), 10_000)
        input = BufferedInputStream(socket.getInputStream(), 128 * 1024)
        output = BufferedOutputStream(socket.getOutputStream(), 128 * 1024)
        socket.soTimeout = HANDSHAKE_TIMEOUT_MS

        writeMessage(
            AdbProtocol.CNXN, AdbProtocol.VERSION, AdbProtocol.MAX_PAYLOAD,
            "host::".toByteArray(Charsets.US_ASCII)
        )
        log("→ CNXN (version=0x01000001, maxdata=${AdbProtocol.MAX_PAYLOAD}, banner=host::)")

        var signatureSent = false
        var pubkeySent = false
        while (true) {
            val m = try {
                readMessage()
            } catch (e: EOFException) {
                log(L10n.str(R.string.adb_log_eof))
                throw IOException(L10n.str(R.string.adb_err_closed))
            } catch (e: java.net.SocketTimeoutException) {
                log(L10n.str(R.string.adb_log_timeout))
                throw IOException(L10n.str(R.string.adb_err_timeout, HANDSHAKE_TIMEOUT_MS / 1000))
            }
            when (m.command) {
                AdbProtocol.CNXN -> {
                    maxData = if (m.arg1 in 1..AdbProtocol.MAX_PAYLOAD) {
                        m.arg1
                    } else {
                        AdbProtocol.MAX_PAYLOAD
                    }
                    deviceBanner = String(m.payload, Charsets.US_ASCII).trim { it < ' ' }
                    log("← CNXN: maxdata=$maxData, banner=$deviceBanner")
                    socket.soTimeout = IO_TIMEOUT_MS
                    return
                }

                AdbProtocol.STLS -> {
                    log(L10n.str(R.string.adb_log_stls))
                    throw IOException(L10n.str(R.string.adb_err_stls))
                }

                AdbProtocol.AUTH -> when (m.arg0) {
                    AdbProtocol.AUTH_TOKEN -> when {
                        !signatureSent -> {
                            signatureSent = true
                            log(L10n.str(R.string.adb_log_auth_sign, m.payload.size))
                            writeMessage(
                                AdbProtocol.AUTH, AdbProtocol.AUTH_SIGNATURE, 0,
                                sign(m.payload)
                            )
                        }
                        !pubkeySent -> {
                            pubkeySent = true
                            log(L10n.str(R.string.adb_log_auth_pubkey))
                            writeMessage(
                                AdbProtocol.AUTH, AdbProtocol.AUTH_RSA_PUBLIC_KEY, 0,
                                publicKeyPayload()
                            )
                        }
                        else -> {
                            // Устройство всё ещё ждёт подтверждения — просто продолжаем читать.
                            log(L10n.str(R.string.adb_log_auth_wait))
                        }
                    }
                    else -> {
                        log("← unexpected AUTH type: arg0=${m.arg0}")
                        throw IOException(
                            "Unexpected AUTH type: arg0=${m.arg0}, " +
                                "payload=${m.payload.size} bytes (expected TOKEN=1)"
                        )
                    }
                }

                else -> {
                    log("← unexpected packet during handshake: 0x${m.command.toString(16)}")
                    throw IOException(
                        "Unexpected packet during handshake: 0x${m.command.toString(16)}"
                    )
                }
            }
        }
    }

    /** Открытие сервиса устройства ("sync:", "exec:cmd ..." и т.п.). */
    fun openService(name: String): AdbStream {
        val localId = nextLocalId++
        log("→ OPEN \"$name\"")
        writeMessage(
            AdbProtocol.OPEN, localId, 0,
            name.toByteArray(Charsets.US_ASCII) + 0
        )
        while (true) {
            val m = readMessage()
            when (m.command) {
                AdbProtocol.OKAY -> if (m.arg1 == localId) {
                    log("← OKAY (local=$localId, remote=${m.arg0})")
                    return AdbStream(this, localId, m.arg0)
                }
                AdbProtocol.FAIL -> if (m.arg0 == localId) {
                    val reason = String(m.payload, Charsets.UTF_8)
                    log("← FAIL: $reason")
                    throw IOException(L10n.str(R.string.adb_err_service_rejected, name, reason))
                }
                // Служебные/устаревшие пакеты других потоков — игнорируем.
            }
        }
    }

    override fun close() {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    internal fun writeMessage(
        command: Int,
        arg0: Int,
        arg1: Int,
        payload: ByteArray = ByteArray(0),
    ) {
        synchronized(writeLock) {
            val buffer = ByteBuffer.allocate(24 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(command)
            buffer.putInt(arg0)
            buffer.putInt(arg1)
            buffer.putInt(payload.size)
            buffer.putInt(payloadChecksum(payload)) // data_check — см. payloadChecksum()
            buffer.putInt(command.inv()) // magic = cmd xor 0xFFFFFFFF
            buffer.put(payload)
            output.write(buffer.array())
            output.flush()
        }
    }

    /**
     * data_check в ADB — НЕ CRC32, а простая сумма байтов полезной нагрузки
     * (см. check_data() в AOSP transport.cpp: `sum += *x`).
     *
     * Старые adbd (версия протокола 0x01000000) проверяют её на приёме и
     * отбрасывают пакеты с нулевой суммой — устройство молчит и не показывает
     * запрос подтверждения ключа. Современные adbd поле игнорируют, а официальный
     * клиент всегда считает сумму для CNXN/AUTH (см. send_packet в transport.cpp:
     * "compute a checksum for connection/auth packets for compatibility reasons").
     * Поэтому считаем сумму для всех пакетов — это безопасно в обе стороны.
     */
    private fun payloadChecksum(payload: ByteArray): Int {
        var sum = 0
        for (b in payload) {
            sum += b.toInt() and 0xFF
        }
        return sum
    }

    internal fun readMessage(): AdbMessage {
        val header = ByteArray(24)
        readFullyInto(header, 24)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.int
        val arg0 = buffer.int
        val arg1 = buffer.int
        val length = buffer.int
        buffer.int // crc
        val magic = buffer.int
        if (magic != command.inv()) throw IOException("ADB: bad header magic")
        if (length < 0 || length > 4 * 1024 * 1024) {
            throw IOException("ADB: suspicious packet length: $length")
        }
        val payload = if (length > 0) {
            ByteArray(length).also { readFullyInto(it, length) }
        } else {
            ByteArray(0)
        }
        return AdbMessage(command, arg0, arg1, payload)
    }

    private fun readFullyInto(dst: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val n = input.read(dst, offset, length - offset)
            if (n < 0) throw EOFException(L10n.str(R.string.adb_err_eof))
            offset += n
        }
    }

    /**
     * Подпись ADB-токена.
     *
     * adbd проверяет `RSA_verify(NID_sha1, token, 20, sig, …)` — то есть токен
     * используется как **готовый** SHA-1 дайджест, без повторного хеширования.
     * Поэтому строим PKCS#1 v1.5 блок с DigestInfo(SHA-1) вручную и делаем
     * «сырую» RSA-операцию, а не SHA1withRSA.
     */
    private fun sign(token: ByteArray): ByteArray {
        if (token.size != 20) {
            throw IOException("Unexpected ADB token length: ${token.size} (expected 20)")
        }
        // DER DigestInfo для SHA-1 (RFC 8017, сек. 9.2)
        val digestInfo = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )
        val t = digestInfo + token // 35 байт

        val modulusBits = (keyPair.private as java.security.interfaces.RSAPrivateKey)
            .modulus.bitLength()
        val k = (modulusBits + 7) / 8
        val psLength = k - 3 - t.size
        if (psLength < 8) throw IOException("RSA key is too small to sign")

        val block = ByteArray(k)
        block[0] = 0x00
        block[1] = 0x01
        java.util.Arrays.fill(block, 2, 2 + psLength, 0xFF.toByte())
        block[2 + psLength] = 0x00
        System.arraycopy(t, 0, block, 3 + psLength, t.size)

        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, keyPair.private)
        return cipher.doFinal(block)
    }

    /**
     * Публичный ключ в формате android_pubkey (struct RSAPublicKey из
     * crypto_utils/android_pubkey.cpp): 524 байта -> base64 + NUL.
     * Ровно то, что шлёт официальный клиент (client/auth.cpp: send_auth_publickey).
     */
    private fun publicKeyPayload(): ByteArray {
        val pub = keyPair.public as java.security.interfaces.RSAPublicKey
        val modulus = pub.modulus
        val exponent = pub.publicExponent

        // n0inv = -1 / n[0] mod 2^32  (как в android_pubkey_encode)
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(modulus.mod(r32).modInverse(r32))
        // rr = (2^2048)^2 mod n
        val rr = BigInteger.ONE.shiftLeft(4096).mod(modulus)

        val buffer = ByteBuffer.allocate(ANDROID_PUBKEY_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(ANDROID_PUBKEY_MODULUS_SIZE / 4) // modulus_size_words = 64
        buffer.putInt(n0inv.toInt())
        buffer.put(toLittleEndian(modulus, ANDROID_PUBKEY_MODULUS_SIZE))
        buffer.put(toLittleEndian(rr, ANDROID_PUBKEY_MODULUS_SIZE))
        buffer.putInt(exponent.toInt())

        val base64 = Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
        // adbd ожидает null-terminated строку (см. send_auth_publickey)
        return base64.toByteArray(Charsets.US_ASCII) + 0.toByte()
    }

    private fun toLittleEndian(value: BigInteger, size: Int): ByteArray {
        val big = value.toByteArray()
        val out = ByteArray(size)
        var length = big.size
        var offset = 0
        if (length > 0 && big[0] == 0.toByte()) { // знаковый байт BigInteger
            offset = 1
            length--
        }
        for (i in 0 until minOf(length, size)) {
            out[i] = big[offset + length - 1 - i]
        }
        return out
    }
}

/**
 * Логический поток внутри ADB-соединения (результат OPEN).
 * Данные потока передаются в пакетах WRTE, фреймирование потока — задача сервиса.
 */
class AdbStream internal constructor(
    private val conn: AdbConnection,
    val localId: Int,
    val remoteId: Int,
) {
    private var buffer = ByteArray(0)
    private var position = 0

    var closedByPeer = false
        private set

    /** Запись байт в поток (нарезается на WRTE-пакеты не больше maxData). */
    fun write(bytes: ByteArray, length: Int = bytes.size) {
        var offset = 0
        while (offset < length) {
            val n = minOf(conn.maxData, length - offset)
            val chunk = if (offset == 0 && n == length) bytes else bytes.copyOfRange(offset, offset + n)
            conn.writeMessage(AdbProtocol.WRTE, localId, remoteId, chunk)
            offset += n
        }
    }

    /** Чтение ровно [length] байт (ждёт, пока наберутся). */
    fun readFully(length: Int): ByteArray {
        while (buffer.size - position < length) fill()
        val result = buffer.copyOfRange(position, position + length)
        position += length
        if (position == buffer.size) {
            buffer = ByteArray(0)
            position = 0
        }
        return result
    }

    /** Чтение всех байт до закрытия потока устройством (CLSE). */
    fun readAll(): ByteArray {
        while (!closedByPeer) fill()
        val rest = if (buffer.size - position > 0) {
            buffer.copyOfRange(position, buffer.size)
        } else {
            ByteArray(0)
        }
        buffer = ByteArray(0)
        position = 0
        return rest
    }

    private var closedLocally = false

    /**
     * Закрытие потока: отправляем CLSE, только если устройство ещё не закрыло
     * поток само и мы ещё не закрывали его ранее. Иначе отправка могла бы
     * заблокироваться в finally на заполненном TCP-буфере.
     */
    fun closeQuietly() {
        if (closedByPeer || closedLocally) return
        closedLocally = true
        try {
            conn.writeMessage(AdbProtocol.CLSE, localId, remoteId)
        } catch (_: Exception) {
        }
    }

    private fun fill() {
        while (true) {
            if (closedByPeer && buffer.size - position == 0) {
                throw EOFException(L10n.str(R.string.adb_err_stream_closed))
            }
            val m = conn.readMessage()
            when (m.command) {
                AdbProtocol.WRTE -> if (m.arg0 == remoteId && m.arg1 == localId) {
                    append(m.payload)
                    return
                }
                AdbProtocol.CLSE -> if (m.arg0 == remoteId) {
                    conn.log(L10n.str(R.string.adb_log_clse))
                    closedByPeer = true
                    return
                }
                AdbProtocol.FAIL -> throw IOException(
                    L10n.str(R.string.adb_err_service, String(m.payload, Charsets.UTF_8))
                )
                // Служебные пакеты и пакеты чужих потоков — игнорируем.
            }
        }
    }

    private fun append(bytes: ByteArray) {
        if (position > 0) {
            buffer = buffer.copyOfRange(position, buffer.size)
            position = 0
        }
        buffer = if (buffer.isEmpty()) bytes else buffer + bytes
    }
}
