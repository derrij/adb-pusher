package com.adbpusher.app.adb

import com.adbpusher.app.R
import com.adbpusher.app.L10n
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Операции поверх ADB-соединения: запись файла (adb push) и установка APK (adb install).
 *
 * Форматы сверены с AOSP file_sync_client.cpp / file_sync_service.cpp / adb_install.cpp:
 *  - push: SEND "path,mode" → DATA(≤64КБ)... → DONE(mtime) → статус OKAY/FAIL (8 байт);
 *  - install (стриминг, основной путь): сервис "exec:cmd package install -r -t -S <size>",
 *    APK стримится в транспортных пакетах WRTE, ответ читается до CLSE и должен
 *    начинаться с "Success";
 *  - install (fallback, как INSTALL_PUSH в adb_install.cpp): push в /data/local/tmp
 *    + "exec:cmd package install -r -t <path>" — для устройств, не отвечающих на стриминг.
 *
 * Закрытие потока (CLSE) отправляется только после успешного ответа устройства.
 * При ошибке/таймауте соединение закрывает вызывающий код (AdbConnection.close),
 * поэтому мы не рискуем зависнуть в finally на отправке CLSE в забитый буфер.
 */

/** Фрейм sync-сообщения: id (4) + длина (4) + payload. */
private fun syncMessage(id: Int, payload: ByteArray, length: Int = payload.size): ByteArray {
    val buffer = ByteBuffer.allocate(8 + length).order(ByteOrder.LITTLE_ENDIAN)
    buffer.putInt(id)
    buffer.putInt(length)
    buffer.put(payload, 0, length)
    return buffer.array()
}

/** Фрейм DONE: id + mtime (в поле length, как в req_done->path_length = mtime). */
private fun syncDone(mtime: Int): ByteArray =
    ByteBuffer.allocate(8)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(AdbProtocol.ID_DONE)
        .putInt(mtime)
        .array()

/** «Устройство не ответило» — сигнал попробовать fallback-установку. */
private class NoResponseException(message: String) : IOException(message)

/**
 * Запись файла на устройство (аналог `adb push local remote`).
 *
 * @param remotePath абсолютный путь, например "/sdcard/Download/file.bin"
 * @return фактически записанный путь
 */
fun AdbConnection.push(
    file: File,
    remotePath: String,
    mode: Int = AdbProtocol.MODE_FILE,
    onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> },
): String {
    if (!file.exists()) throw IOException(L10n.str(R.string.op_err_file_not_found, file.name))
    val stream = openService("sync:")

    // SEND: в v1 полезная нагрузка — строка "path,mode" (mode десятично)
    stream.write(syncMessage(AdbProtocol.ID_SEND, "$remotePath,$mode".toByteArray(Charsets.UTF_8)))

    val total = file.length()
    var sent = 0L
    var writeError: IOException? = null
    try {
        file.inputStream().use { input ->
            val chunk = ByteArray(AdbProtocol.SYNC_DATA_MAX)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                stream.write(syncMessage(AdbProtocol.ID_DATA, chunk, n))
                sent += n
                onProgress(sent, total)
            }
        }
        val mtime = (file.lastModified() / 1000).toInt()
        stream.write(syncDone(mtime))
    } catch (e: IOException) {
        // Устройство могло ответить FAIL и перестать читать — статус ниже ещё можно получить.
        writeError = e
    }

    val status = try {
        stream.readFully(8)
    } catch (e: IOException) {
        throw writeError ?: e
    }
    val buffer = ByteBuffer.wrap(status).order(ByteOrder.LITTLE_ENDIAN)
    val id = buffer.int
    val messageLength = buffer.int
    when (id) {
        AdbProtocol.ID_OKAY -> {
            if (messageLength != 0) throw IOException("Unexpected OKAY format")
        }
        AdbProtocol.ID_FAIL -> {
            val reason = String(stream.readFully(messageLength), Charsets.UTF_8)
            throw IOException(L10n.str(R.string.op_err_write_rejected, reason))
        }
        else -> throw IOException("Unexpected sync status: 0x${id.toString(16)}")
    }
    // Устройство ответило — значит, оно живо, и CLSE не заблокирует запись.
    stream.closeQuietly()
    writeError?.let { throw it }
    return remotePath
}

/**
 * Установка APK на устройство (аналог `adb install -r file.apk`).
 *
 * Основной путь — стриминг (`exec:cmd package install -r -t -S <size>`).
 * Если устройство не ответило (таймаут/пустой ответ), автоматически выполняется
 * fallback: push APK в /data/local/tmp и установка по пути к файлу —
 * ровно то, что делает официальный adb в режиме INSTALL_PUSH.
 *
 * @return текст ответа пакетного менеджера (должен начинаться с "Success")
 */
fun AdbConnection.installApk(
    apk: File,
    onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> },
    onStage: (String) -> Unit = {},
    isCancelled: () -> Boolean = { false },
): String {
    if (!apk.isFile || apk.length() == 0L) throw IOException(L10n.str(R.string.op_err_apk_empty))

    return try {
        streamingInstall(apk, onProgress, onStage, isCancelled)
    } catch (e: NoResponseException) {
        if (isCancelled()) throw IOException(L10n.str(R.string.op_err_install_cancelled))
        onStage(L10n.str(R.string.op_stage_stream_fallback, e.message ?: ""))
        try {
            pushInstall(apk, onProgress, onStage, isCancelled)
        } catch (e2: NoResponseException) {
            throw IOException(noResponseMessage(e2.message))
        }
    }
}

private fun noResponseMessage(detail: String?): String =
    L10n.str(R.string.op_err_no_response, detail?.let { " ($it)" } ?: "")

private fun AdbConnection.streamingInstall(
    apk: File,
    onProgress: (Long, Long) -> Unit,
    onStage: (String) -> Unit,
    isCancelled: () -> Boolean,
): String {
    val size = apk.length()
    val service = "exec:cmd package install -r -t -S $size"
    val stream = openService(service)
    onStage(L10n.str(R.string.op_stage_service_opened, service))

    var sent = 0L
    apk.inputStream().use { input ->
        val chunk = ByteArray(minOf(maxData, 128 * 1024))
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            if (isCancelled()) throw IOException(L10n.str(R.string.op_err_install_cancelled))
            stream.write(if (n == chunk.size) chunk else chunk.copyOf(n))
            sent += n
            onProgress(sent, size)
        }
    }
    if (sent != size) throw IOException(L10n.str(R.string.op_err_sent_mismatch, sent, size))
    onStage(L10n.str(R.string.op_stage_apk_sent, size))

    val text = readInstallResult(stream)
    // После ответа устройство обычно уже закрыло поток (CLSE) — иначе закроем сами.
    stream.closeQuietly()
    requireSuccess(text)
    return text
}

private fun AdbConnection.pushInstall(
    apk: File,
    onProgress: (Long, Long) -> Unit,
    onStage: (String) -> Unit,
    isCancelled: () -> Boolean,
): String {
    val safeName = apk.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val remote = "/data/local/tmp/$safeName"
    onStage(L10n.str(R.string.op_stage_push_1, remote))
    push(apk, remote, onProgress = onProgress)
    if (isCancelled()) throw IOException(L10n.str(R.string.op_err_install_cancelled))

    val service = "exec:cmd package install -r -t $remote"
    onStage(L10n.str(R.string.op_stage_push_2, service))
    val stream = openService(service)

    val text = readInstallResult(stream)
    stream.closeQuietly()
    requireSuccess(text)
    onStage(L10n.str(R.string.op_stage_apk_left, remote))
    return text
}

/** Чтение ответа установки до CLSE. Пусто/таймаут = NoResponseException (без ответа). */
private fun readInstallResult(stream: AdbStream): String = try {
    String(stream.readAll(), Charsets.UTF_8).trim()
} catch (e: SocketTimeoutException) {
    throw NoResponseException(L10n.str(R.string.op_nr_timeout, AdbConnection.IO_TIMEOUT_MS / 1000))
} catch (e: EOFException) {
    throw NoResponseException(L10n.str(R.string.op_nr_closed))
}

private fun requireSuccess(text: String) {
    if (!text.startsWith("Success")) {
        throw IOException(text.ifEmpty { L10n.str(R.string.op_err_no_result) })
    }
}
