package com.adbpusher.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.os.LocaleListCompat
import android.text.format.Formatter
import com.adbpusher.app.net.DeviceSource
import androidx.core.content.IntentCompat
import com.adbpusher.app.adb.AdbConnection
import com.adbpusher.app.adb.AdbKeys
import com.adbpusher.app.adb.installApk
import com.adbpusher.app.adb.push
import com.adbpusher.app.net.FoundDevice
import com.adbpusher.app.net.MdnsDiscovery
import com.adbpusher.app.net.NetworkScanner
import com.adbpusher.app.ui.AdbPusherTheme
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    /** Файлы, присланные через «Поделиться» / «Открыть с помощью»; экран забирает их в очередь. */
    private val sharedUris = mutableStateListOf<Uri>()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        L10n.update(this)
        if (savedInstanceState == null) collectShared(intent)
        setContent { AdbPusherTheme { AdbPusherScreen(sharedUris) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        collectShared(intent)
    }

    private fun collectShared(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { sharedUris.add(it) }
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { sharedUris.addAll(it) }
            Intent.ACTION_VIEW -> intent.data?.let { sharedUris.add(it) }
        }
    }
}

// ───────────────────────────── Модель ─────────────────────────────

private enum class ItemState { Pending, Running, Done, Failed, Cancelled }

/** Элемент очереди: локальная копия файла в cacheDir/staging/<id>/ и его состояние. */
private class QueueItem(val id: Long, val file: File) {
    val name: String = file.name
    val size: Long = file.length()
    val isApk: Boolean = name.endsWith(".apk", ignoreCase = true)
    var state by mutableStateOf(ItemState.Pending)
    var progress by mutableFloatStateOf(0f)
    var message by mutableStateOf<String?>(null)
}

private enum class LogLevel { Info, Success, Error }

private class LogLine(val time: String, val text: String, val level: LogLevel)

private enum class ConnState { Unknown, Connected, Failed }

// ───────────────────────────── Утилиты ─────────────────────────────

/** "192.168.1.5" -> (host, 5555); "host:port" -> (host, port). */
private fun parseTarget(raw: String): Pair<String, Int> {
    val value = raw.trim()
    val separator = value.lastIndexOf(':')
    if (separator > 0) {
        value.substring(separator + 1).toIntOrNull()?.let { port ->
            if (port in 1..65535) return value.substring(0, separator) to port
        }
    }
    return value to 5555
}

private fun queryDisplayName(uri: Uri, context: Context): String? =
    try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    } catch (_: Exception) {
        null
    } ?: uri.lastPathSegment?.substringAfterLast('/')

/** Модель устройства из баннера CNXN ("device::ro.product.model=Pixel 7;..."). */
private fun bannerModel(banner: String): String? =
    Regex("ro\\.product\\.model=([^;]+)").find(banner)?.groupValues?.get(1)?.trim()

private fun formatSize(context: Context, bytes: Long): String =
    Formatter.formatShortFileSize(context, bytes)


private fun normalizeDir(raw: String): String {
    val dir = raw.trim().ifEmpty { "/sdcard/Download/" }
    return if (dir.endsWith("/")) dir else "$dir/"
}

// ───────────────────────────── Экран ─────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdbPusherScreen(sharedUris: SnapshotStateList<Uri>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }

    var target by remember { mutableStateOf(prefs.getString("target", null) ?: "192.168.1.100:5555") }
    var destDir by remember { mutableStateOf(prefs.getString("destDir", null) ?: "/sdcard/Download/") }
    var installApks by remember { mutableStateOf(prefs.getBoolean("installApks", true)) }

    var connState by remember { mutableStateOf(ConnState.Unknown) }
    var deviceLabel by remember { mutableStateOf<String?>(null) }

    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var queueRunning by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var importing by remember { mutableIntStateOf(0) }
    var logExpanded by remember { mutableStateOf(false) }

    val cancelRequested = remember { AtomicBoolean(false) }
    val activeConnection = remember { AtomicReference<AdbConnection?>(null) }
    val nextId = remember { AtomicLong(System.currentTimeMillis()) }

    val devices = remember { mutableStateListOf<FoundDevice>() }
    val queue = remember { mutableStateListOf<QueueItem>() }
    var runIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val logs = remember { mutableStateListOf<LogLine>() }

    LaunchedEffect(target) { prefs.edit().putString("target", target).apply() }
    LaunchedEffect(destDir) { prefs.edit().putString("destDir", destDir).apply() }
    LaunchedEffect(installApks) { prefs.edit().putBoolean("installApks", installApks).apply() }

    // Остатки прошлого запуска в staging не нужны.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { File(context.cacheDir, "staging").deleteRecursively() }
    }

    // Экран не гаснет, пока идёт передача.
    val window = (context as? Activity)?.window
    DisposableEffect(busy) {
        if (busy) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    fun str(id: Int, vararg args: Any): String = context.getString(id, *args)

    fun log(line: String, level: LogLevel = LogLevel.Info) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logs.add(0, LogLine(time, line, level))
        while (logs.size > 300) logs.removeAt(logs.size - 1)
    }

    fun logAsync(line: String, level: LogLevel = LogLevel.Info) {
        scope.launch { log(line, level) }
    }

    /** Запуск фоновой операции; результат — в журнал на главном потоке. */
    fun runOp(
        name: String,
        onDone: (String) -> Unit = { log(it, LogLevel.Success) },
        block: suspend () -> String,
    ) {
        if (busy) return
        scope.launch {
            busy = true
            busyLabel = name
            cancelRequested.set(false)
            cancelling = false
            try {
                val result = withContext(Dispatchers.IO) { block() }
                onDone(result)
            } catch (e: Exception) {
                if (cancelRequested.get()) {
                    log(str(R.string.log_cancelled, name))
                } else {
                    log("$name: ${e.message ?: e.javaClass.simpleName}", LogLevel.Error)
                }
            } finally {
                activeConnection.set(null)
                busy = false
                scanning = false
                queueRunning = false
                cancelling = false
                cancelRequested.set(false)
            }
        }
    }

    /** Прерывание: закрываем соединение — чтение/запись немедленно упадут. */
    fun cancelOp() {
        if (!busy || cancelRequested.get()) return
        cancelRequested.set(true)
        cancelling = true
        log(str(R.string.log_cancel_requested))
        activeConnection.get()?.let { conn ->
            scope.launch(Dispatchers.IO) { runCatching { conn.close() } }
        }
    }

    /** Новое соединение + хэндшейк. Вызывается в фоне. */
    suspend fun openConnection(host: String, port: Int): AdbConnection {
        val connection = AdbConnection(host, port, AdbKeys.getOrCreate(context))
        activeConnection.set(connection)
        connection.onLog = { msg -> logAsync(msg) }
        try {
            connection.connect()
            if (cancelRequested.get()) throw IOException(str(R.string.item_cancelled))
        } catch (e: Exception) {
            runCatching { connection.close() }
            withContext(Dispatchers.Main) { connState = ConnState.Failed }
            throw e
        }
        val model = bannerModel(connection.deviceBanner)
        withContext(Dispatchers.Main) {
            connState = ConnState.Connected
            deviceLabel = listOfNotNull(model, "$host:$port").joinToString(" · ")
        }
        return connection
    }

    fun addDevice(device: FoundDevice) {
        if (devices.none { it.host == device.host && it.port == device.port }) {
            devices.add(device)
            log(str(R.string.log_device_found, sourceLabel(context, device.source), "${device.host}:${device.port}"))
        }
    }

    val mdns = remember {
        MdnsDiscovery(context) { device -> scope.launch { addDevice(device) } }
    }
    DisposableEffect(Unit) {
        mdns.start()
        onDispose { mdns.stop() }
    }

    /** Копирование выбранных файлов во внутренний staging (в фоне, по одному). */
    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        importing += uris.size
        scope.launch {
            for (uri in uris) {
                try {
                    val item = withContext(Dispatchers.IO) {
                        val name = (queryDisplayName(uri, context) ?: "file_${System.currentTimeMillis()}")
                            .replace('/', '_')
                        val id = nextId.getAndIncrement()
                        val dir = File(context.cacheDir, "staging/$id").apply { mkdirs() }
                        val destination = File(dir, name)
                        val input = context.contentResolver.openInputStream(uri)
                            ?: throw IOException(str(R.string.err_open_file, name))
                        input.use { source -> destination.outputStream().use { source.copyTo(it) } }
                        QueueItem(id, destination)
                    }
                    queue.add(item)
                    log(str(R.string.log_added, item.name, formatSize(context, item.size)))
                } catch (e: Exception) {
                    log(str(R.string.err_read_file, e.message ?: ""), LogLevel.Error)
                } finally {
                    importing--
                }
            }
        }
    }

    LaunchedEffect(sharedUris.size) {
        if (sharedUris.isNotEmpty()) {
            val incoming = sharedUris.toList()
            sharedUris.clear()
            importUris(incoming)
        }
    }

    fun removeItem(item: QueueItem) {
        queue.remove(item)
        scope.launch(Dispatchers.IO) { item.file.parentFile?.deleteRecursively() }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> importUris(uris) }

    fun connectOp() = runOp(str(R.string.op_connect)) {
        val (host, port) = parseTarget(target)
        val connection = openConnection(host, port)
        val banner = connection.deviceBanner
        runCatching { connection.close() }
        str(R.string.log_connected, "$host:$port", banner)
    }

    fun scanOp() {
        if (busy) return
        devices.clear()
        scanning = true
        log(str(R.string.log_scan_start))
        val found = AtomicInteger(0)
        runOp(str(R.string.op_scan)) {
            NetworkScanner().sweep { device ->
                found.incrementAndGet()
                scope.launch { addDevice(device) }
            }
            str(R.string.log_scan_done, found.get())
        }
    }

    /**
     * Обработка очереди: все незавершённые файлы по порядку через одно соединение.
     * Ошибка одного файла не останавливает остальные (соединение переоткрывается);
     * если не удалось подключиться — остальные файлы пропускаются.
     */
    fun runQueue() {
        if (busy) return
        val todo = queue.filter { it.state != ItemState.Done }
        if (todo.isEmpty()) return
        val dir = normalizeDir(destDir)
        val install = installApks
        todo.forEach {
            it.state = ItemState.Pending
            it.progress = 0f
            it.message = null
        }
        runIds = todo.map { it.id }.toSet()
        queueRunning = true

        var hadErrors = false
        runOp(str(R.string.op_transfer), onDone = { summary ->
            log(summary, if (hadErrors) LogLevel.Error else LogLevel.Success)
        }) {
            val (host, port) = parseTarget(target)
            var connection: AdbConnection? = null
            var ok = 0
            var failed = 0
            try {
                for ((index, item) in todo.withIndex()) {
                    if (cancelRequested.get()) break
                    withContext(Dispatchers.Main) {
                        busyLabel = str(R.string.busy_file_progress, index + 1, todo.size)
                        item.state = ItemState.Running
                    }
                    var lastPercent = -1
                    val onProgress: (Long, Long) -> Unit = { sent, total ->
                        if (total > 0) {
                            val percent = (sent * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                scope.launch { item.progress = percent / 100f }
                            }
                        }
                    }
                    var connecting = true
                    try {
                        val conn = connection ?: openConnection(host, port).also { connection = it }
                        connecting = false
                        val result = if (item.isApk && install) {
                            logAsync(str(R.string.log_installing, item.name))
                            conn.installApk(
                                item.file,
                                onProgress = onProgress,
                                onStage = { logAsync(it) },
                                isCancelled = { cancelRequested.get() },
                            )
                            str(R.string.item_installed)
                        } else {
                            logAsync(str(R.string.log_pushing, item.name))
                            str(R.string.item_pushed, conn.push(item.file, dir + item.name, onProgress = onProgress))
                        }
                        withContext(Dispatchers.Main) {
                            item.state = ItemState.Done
                            item.progress = 1f
                            item.message = result
                            log("✓ ${item.name}: $result", LogLevel.Success)
                        }
                        ok++
                    } catch (e: Exception) {
                        connection?.let { runCatching { it.close() } }
                        connection = null
                        if (cancelRequested.get()) {
                            withContext(Dispatchers.Main) {
                                item.state = ItemState.Cancelled
                                item.message = str(R.string.item_cancelled)
                            }
                            break
                        }
                        val reason = e.message ?: e.javaClass.simpleName
                        withContext(Dispatchers.Main) {
                            item.state = ItemState.Failed
                            item.message = reason
                            log("✗ ${item.name}: $reason", LogLevel.Error)
                        }
                        failed++
                        if (connecting) {
                            logAsync(str(R.string.log_no_connection_skip, "$host:$port"), LogLevel.Error)
                            break
                        }
                    }
                }
            } finally {
                connection?.let { runCatching { it.close() } }
            }
            val skipped = todo.size - ok - failed
            hadErrors = failed > 0
            buildString {
                append(str(R.string.summary_done, ok, todo.size))
                if (failed > 0) append(str(R.string.summary_failed, failed))
                if (skipped > 0) append(str(R.string.summary_skipped, skipped))
            }
        }
    }

    // ─────────────── Разметка ───────────────

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("ADB Pusher", fontWeight = FontWeight.SemiBold)
                        ConnectionStatus(connState, deviceLabel)
                    }
                },
                actions = { LanguageMenu(enabled = !busy) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AnimatedVisibility(visible = busy) {
                BusyBanner(
                    label = busyLabel,
                    progress = if (queueRunning) {
                        val items = queue.filter { it.id in runIds }
                        if (items.isEmpty()) null else items.sumOf { item ->
                            when (item.state) {
                                ItemState.Running -> item.progress.toDouble()
                                ItemState.Pending -> 0.0
                                else -> 1.0
                            }
                        }.toFloat() / items.size
                    } else null,
                    cancelling = cancelling,
                    onCancel = { cancelOp() },
                )
            }

            // ── Устройство ──
            SectionCard(title = stringResource(R.string.section_device), icon = Icons.Filled.Phone) {
                OutlinedTextField(
                    value = target,
                    onValueChange = {
                        target = it
                        connState = ConnState.Unknown
                    },
                    label = { Text(stringResource(R.string.target_label)) },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { scanOp() },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.btn_scan))
                    }
                    Button(
                        onClick = { connectOp() },
                        enabled = !busy && target.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.btn_check))
                    }
                }

                if (devices.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        devices.forEach { device ->
                            DeviceRow(
                                device = device,
                                selected = parseTarget(target) == (device.host to device.port),
                                enabled = !busy && !device.tls,
                                onClick = {
                                    target = "${device.host}:${device.port}"
                                    connState = ConnState.Unknown
                                },
                            )
                        }
                    }
                } else if (!scanning) {
                    Hint(stringResource(R.string.devices_hint))
                }
            }

            // ── Файлы ──
            val todo = queue.filter { it.state != ItemState.Done }
            val toInstall = todo.count { it.isApk && installApks }
            val toPush = todo.size - toInstall
            val hasApk = queue.any { it.isApk }
            val needsDir = queue.any { !it.isApk || !installApks }

            SectionCard(
                title = stringResource(R.string.section_files),
                icon = Icons.AutoMirrored.Filled.Send,
                badge = if (queue.isNotEmpty()) queue.size.toString() else null,
                action = {
                    if (queue.isNotEmpty()) {
                        TextButton(onClick = {
                            queue.toList().forEach { removeItem(it) }
                            runIds = emptySet()
                        }, enabled = !busy) { Text(stringResource(R.string.btn_clear)) }
                    }
                },
            ) {
                if (queue.isEmpty() && importing == 0) {
                    EmptyQueue()
                }
                queue.forEach { item ->
                    QueueRow(
                        item = item,
                        install = item.isApk && installApks,
                        canRemove = !busy,
                        onRemove = { removeItem(item) },
                    )
                }
                if (importing > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            context.resources.getQuantityString(R.plurals.importing_files, importing, importing),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                OutlinedButton(
                    onClick = { picker.launch(arrayOf("*/*")) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.btn_add_files))
                }

                if (hasApk) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !busy) { installApks = !installApks }
                            .padding(vertical = 4.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.install_apks_title), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(if (installApks) R.string.install_apks_on else R.string.install_apks_off),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = installApks, onCheckedChange = { installApks = it }, enabled = !busy)
                    }
                }

                if (needsDir) {
                    OutlinedTextField(
                        value = destDir,
                        onValueChange = { destDir = it },
                        label = { Text(stringResource(R.string.dest_dir_label)) },
                        singleLine = true,
                        enabled = !busy,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (queue.isNotEmpty()) {
                    val retry = todo.any { it.state == ItemState.Failed || it.state == ItemState.Cancelled }
                    if (todo.isNotEmpty()) {
                        Text(
                            buildList {
                                if (toInstall > 0) add(stringResource(R.string.summary_to_install, toInstall))
                                if (toPush > 0) add(stringResource(R.string.summary_to_push, toPush))
                            }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = { runQueue() },
                        enabled = !busy && todo.isNotEmpty() && target.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                    ) {
                        Icon(
                            if (retry) Icons.Filled.Refresh else Icons.Filled.PlayArrow,
                            contentDescription = null,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                when {
                                    todo.isEmpty() -> R.string.run_all_done
                                    retry -> R.string.btn_retry
                                    else -> R.string.btn_start
                                }
                            ),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }
            }

            // ── Журнал ──
            LogCard(
                logs = logs,
                expanded = logExpanded,
                onToggle = { logExpanded = !logExpanded },
                onClear = { logs.clear() },
            )

            Spacer(Modifier.padding(bottom = 8.dp))
        }
    }
}

// ───────────────────────────── Компоненты ─────────────────────────────

@Composable
private fun ConnectionStatus(state: ConnState, label: String?) {
    val (color, text) = when (state) {
        ConnState.Connected -> MaterialTheme.colorScheme.primary to (label ?: stringResource(R.string.status_connected))
        ConnState.Failed -> MaterialTheme.colorScheme.error to stringResource(R.string.status_failed)
        ConnState.Unknown -> MaterialTheme.colorScheme.outline to stringResource(R.string.status_unknown)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    icon: ImageVector,
    badge: String? = null,
    action: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            badge,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                action()
            }
            content()
        }
    }
}

@Composable
private fun BusyBanner(label: String, progress: Float?, cancelling: Boolean, onCancel: () -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (cancelling) stringResource(R.string.busy_cancelling) else label,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (progress != null) {
                    Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
                }
                TextButton(onClick = onCancel, enabled = !cancelling) { Text(stringResource(R.string.btn_cancel)) }
            }
            Box(Modifier.padding(end = 8.dp)) {
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().clip(CircleShape),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(CircleShape))
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(device: FoundDevice, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Icon(
                if (device.tls) Icons.Filled.Lock else Icons.Filled.Phone,
                contentDescription = null,
                tint = if (device.tls) colors.outline else colors.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "${device.host}:${device.port}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (device.tls) colors.outline else colors.onSurface,
                )
                Text(
                    sourceLabel(LocalContext.current, device.source).let { source ->
                        if (device.tls) stringResource(R.string.device_tls_note, source) else source
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(Icons.Filled.CheckCircle, contentDescription = stringResource(R.string.cd_selected), tint = colors.primary)
            }
        }
    }
}

@Composable
private fun EmptyQueue() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(vertical = 20.dp, horizontal = 16.dp),
    ) {
        Icon(
            Icons.Filled.Add,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(32.dp),
        )
        Spacer(Modifier.padding(top = 6.dp))
        Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.empty_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun QueueRow(item: QueueItem, install: Boolean, canRemove: Boolean, onRemove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val extension = item.name.substringAfterLast('.', "").uppercase().take(4).ifEmpty { "FILE" }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (item.isApk) colors.primaryContainer else colors.tertiaryContainer),
                ) {
                    Text(
                        extension,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (item.isApk) colors.onPrimaryContainer else colors.onTertiaryContainer,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val action = stringResource(if (install) R.string.item_action_install else R.string.item_action_push)
                    val detail = when (item.state) {
                        ItemState.Pending -> action
                        ItemState.Running -> "${(item.progress * 100).toInt()}% · $action"
                        else -> item.message ?: ""
                    }
                    Text(
                        "${formatSize(LocalContext.current, item.size)} · $detail",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (item.state == ItemState.Failed) colors.error else colors.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                when (item.state) {
                    ItemState.Running -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    }
                    ItemState.Done -> StateIcon(Icons.Filled.CheckCircle, colors.primary, stringResource(R.string.cd_done))
                    ItemState.Failed -> StateIcon(Icons.Filled.Warning, colors.error, stringResource(R.string.cd_failed))
                    ItemState.Cancelled -> StateIcon(Icons.Filled.Info, colors.outline, stringResource(R.string.cd_cancelled))
                    ItemState.Pending -> {}
                }
                if (item.state != ItemState.Running) {
                    IconButton(onClick = onRemove, enabled = canRemove) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cd_remove))
                    }
                }
            }
            if (item.state == ItemState.Running) {
                LinearProgressIndicator(
                    progress = { item.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, end = 8.dp)
                        .clip(CircleShape),
                )
            }
        }
    }
}

@Composable
private fun StateIcon(icon: ImageVector, tint: Color, description: String) {
    Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.padding(start = 4.dp).size(22.dp))
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LogCard(logs: List<LogLine>, expanded: Boolean, onToggle: () -> Unit, onClear: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.animateContentSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Icon(Icons.Filled.Info, contentDescription = null, tint = colors.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.section_log), style = MaterialTheme.typography.titleMedium)
                    if (!expanded && logs.isNotEmpty()) {
                        Text(
                            logs.first().text,
                            style = MaterialTheme.typography.bodySmall,
                            color = logColor(logs.first().level),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (expanded && logs.isNotEmpty()) {
                    IconButton(onClick = onClear) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.cd_clear_log))
                    }
                }
                IconButton(onClick = onToggle) {
                    Icon(
                        if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(if (expanded) R.string.cd_collapse else R.string.cd_expand),
                    )
                }
            }
            if (expanded) {
                HorizontalDivider(color = colors.outlineVariant)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    if (logs.isEmpty()) Hint(stringResource(R.string.log_empty))
                    logs.forEach { line ->
                        Row(Modifier.padding(vertical = 2.dp)) {
                            Text(
                                line.time,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = colors.outline,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                line.text,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = logColor(line.level),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun logColor(level: LogLevel): Color = when (level) {
    LogLevel.Info -> MaterialTheme.colorScheme.onSurfaceVariant
    LogLevel.Success -> MaterialTheme.colorScheme.primary
    LogLevel.Error -> MaterialTheme.colorScheme.error
}

private fun sourceLabel(context: Context, source: DeviceSource): String = context.getString(
    when (source) {
        DeviceSource.Scan -> R.string.device_source_scan
        DeviceSource.Mdns -> R.string.device_source_mdns
    }
)

/** Языки интерфейса; названия — на самих языках, поэтому не переводятся. */
private val APP_LANGUAGES = listOf(
    "en" to "English",
    "ru" to "Русский",
    "de" to "Deutsch",
    "es" to "Español",
    "fr" to "Français",
    "pt-BR" to "Português (Brasil)",
    "zh-CN" to "简体中文",
)

/**
 * Выбор языка приложения. Через AppCompat per-app locales: на Android 13+ это тот же
 * параметр, что «Настройки → Приложения → ADB Pusher → Язык»; на старых версиях
 * выбор сохраняется самим AppCompat (autoStoreLocales).
 */
@Composable
private fun LanguageMenu(enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
    Box {
        IconButton(onClick = { open = true }, enabled = enabled) {
            Icon(painterResource(R.drawable.ic_language), contentDescription = stringResource(R.string.cd_language))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val options = listOf("" to stringResource(R.string.lang_system)) + APP_LANGUAGES
            options.forEach { (tag, name) ->
                val selected = if (tag.isEmpty()) current.isEmpty() else current.equals(tag, ignoreCase = true)
                DropdownMenuItem(
                    text = { Text(name, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
                    trailingIcon = if (selected) {
                        { Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
                    } else null,
                    onClick = {
                        open = false
                        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
                    },
                )
            }
        }
    }
}
