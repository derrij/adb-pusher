package com.adbpusher.app.adb

/**
 * Константы ADB-протокола.
 *
 * Значения сверены с исходниками AOSP (packages/modules/adb):
 *  - adb.h            — A_CNXN/A_AUTH/A_OPEN/A_OKAY/A_WRTE/A_CLSE, A_VERSION
 *  - file_sync_protocol.h — ID_SEND/ID_DATA/ID_DONE/ID_OKAY/ID_FAIL, SYNC_DATA_MAX
 */
object AdbProtocol {
    // Пакеты транспортного уровня (заголовок: cmd, arg0, arg1, len, crc, magic)
    const val CNXN = 0x4e584e43 // 'CNXN'
    const val AUTH = 0x48545541 // 'AUTH'
    const val OPEN = 0x4e45504f // 'OPEN'
    const val OKAY = 0x59414b4f // 'OKAY'
    const val CLSE = 0x45534c43 // 'CLSE'
    const val FAIL = 0x4c494146 // 'FAIL'
    // WRITE — команда транспортного уровня для данных потока.
    // НЕ путать с sync-командой ID_DATA ('DATA' ниже): она живёт ВНУТРИ полезной
    // нагрузки WRTE, а пакет с транспортным кодом 'DATA' adbd отбрасывает как неизвестный.
    const val WRTE = 0x45545257 // 'WRTE'

    const val VERSION = 0x01000001 // A_VERSION / A_VERSION_SKIP_CHECKSUM
    const val MAX_PAYLOAD = 256 * 1024

    // AUTH arg0 — из adb_auth.h: TOKEN=1, SIGNATURE=2, RSAPUBLICKEY=3
    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSA_PUBLIC_KEY = 3

    // Запрос TLS-перехода (устройство требует wireless debugging)
    const val STLS = 0x534c5453 // 'STLS'

    // Идентификаторы sync-протокола (MKID из file_sync_protocol.h)
    const val ID_SEND = 0x444e4553 // 'SEND'
    const val ID_DATA = 0x41544144 // 'DATA'
    const val ID_DONE = 0x454e4f44 // 'DONE'
    const val ID_OKAY = 0x59414b4f // 'OKAY'
    const val ID_FAIL = 0x4c494146 // 'FAIL'

    /** SYNC_DATA_MAX — максимальный размер одного sync-DATA блока. */
    const val SYNC_DATA_MAX = 64 * 1024

    /** Режим обычного файла0644 (в sync-спеке передаётся десятичным). */
    const val MODE_FILE = 0b110_100_100 // 420 = 0644
}
