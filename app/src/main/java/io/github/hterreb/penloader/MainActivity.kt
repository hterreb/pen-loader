package io.github.hterreb.penloader

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** The one running pen or network operation. [bytes] says whether done/total are bytes or a count. */
data class Op(val label: String, val done: Long = 0, val total: Long = 0, val cancellable: Boolean = false, val bytes: Boolean = true)

/** Result of an update check for one pen file: a status or an error text. */
data class Check(val status: Status? = null, val error: String? = null)

private class UserCancel : IOException("Cancelled")

private fun errMsg(e: Throwable): String {
    var t: Throwable? = e
    while (t != null) {
        if (t is UnknownHostException || t is ConnectException || t is SocketTimeoutException || t is NoRouteToHostException) {
            return "No network connection"
        }
        t = t.cause
    }
    return e.message ?: e.javaClass.simpleName
}

private fun mb(b: Long) = "%.0f MB".format(b / 1_000_000.0)
private fun size(b: Long) = if (b >= 1_000_000_000L) "%.1f GB".format(b / 1_000_000_000.0) else mb(b)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val pen = Pen(app)
    private val catalog = Catalog(File(app.filesDir, "catalog.json"))
    private val cacheDir = app.cacheDir

    private companion object { val transferLock = Any() }

    var connected by mutableStateOf(false)
    var penFiles by mutableStateOf<List<PenFile>>(emptyList())
    var freeBytes by mutableStateOf<Long?>(null)
    var catalogEntries by mutableStateOf<List<CatalogEntry>>(emptyList())
    var matches by mutableStateOf<Map<String, Match>>(emptyMap())
    var onPen by mutableStateOf<Map<String, String>>(emptyMap()) // catalog file URL -> pen file name
    var penNameKeys by mutableStateOf<Set<String>>(emptySet())
    val checks = mutableStateMapOf<String, Check>()
    var op by mutableStateOf<Op?>(null)
    var catalogProgress by mutableStateOf<Pair<Int, Int>?>(null)
    var message by mutableStateOf<String?>(null)
    val busy get() = op != null

    @Volatile private var cancelled = false
    private var lastTick = 0L

    init {
        viewModelScope.launch {
            // The lock keeps this from deleting the part file of a transfer that an older ViewModel still runs.
            withContext(Dispatchers.IO) {
                synchronized(transferLock) { cacheDir.listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() } }
            }
            catalogEntries = withContext(Dispatchers.IO) { catalog.load() }
            recompute()
            if (withContext(Dispatchers.IO) { catalog.isStale() }) refreshCatalog()
        }
    }

    private fun recompute() {
        val m = penFiles.associate { it.name to matchPenFile(it, catalogEntries) }
        matches = m
        onPen = m.entries.mapNotNull { (n, v) -> (v as? Match.Found)?.let { it.file.url to n } }.toMap()
        penNameKeys = penFiles.map { filenameKey(it.name) }.toSet()
    }

    private fun setOp(label: String, bytes: Boolean = true) {
        op = op?.copy(label = label, done = 0, total = 0, bytes = bytes)
    }

    private val progress: (Long, Long) -> Unit = { d, t ->
        if (cancelled) throw UserCancel()
        val now = SystemClock.uptimeMillis()
        if (now - lastTick > 100 || d == t) {
            lastTick = now
            op = op?.copy(done = d, total = t)
        }
    }

    /** Runs one operation at a time. Everything else is disabled while [op] is set. */
    private fun launchOp(label: String, cancellable: Boolean = false, reload: Boolean = false, block: suspend () -> Unit) {
        if (op != null) return
        cancelled = false
        op = Op(label, cancellable = cancellable)
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = if (cancelled) "Cancelled" else errMsg(e)
            } finally {
                if (reload) {
                    try { connect(true) } catch (e: Exception) { if (message == null) message = "Pen: ${errMsg(e)}" }
                }
                op = null
            }
        }
    }

    fun cancel() { cancelled = true }

    override fun onCleared() { cancelled = true }

    private suspend fun connect(force: Boolean) {
        val c = withContext(Dispatchers.IO) { pen.isConnected() }
        if (!c) {
            connected = false; penFiles = emptyList(); freeBytes = null; checks.clear(); recompute()
        } else if (force || !connected) {
            val leftErr = withContext(Dispatchers.IO) { runCatching { pen.deleteLeftovers() }.exceptionOrNull() }
            val (files, free) = withContext(Dispatchers.IO) { pen.list() to pen.freeBytes() }
            if (leftErr != null) message = "Could not remove leftover files: ${errMsg(leftErr)}"
            connected = true; freeBytes = free; penFiles = files
            val keep = files.associateBy { it.name }
            checks.keys.toList().forEach { k -> if (keep[k] == null) checks.remove(k) }
            recompute()
        }
    }

    /** Called on start, onResume, USB and media broadcasts, and by the Retry button. */
    fun recheck(force: Boolean = false) {
        launchOp("Checking pen") { connect(force) }
    }

    fun recheckLater(delayMs: Long) {
        viewModelScope.launch { delay(delayMs); recheck() }
    }

    fun selectPen(uri: Uri?) {
        if (uri == null) { message = "No pen selected"; return }
        launchOp("Connecting to pen") {
            withContext(Dispatchers.IO) { pen.select(uri) }
            checks.clear()
            connect(true)
            if (!connected) message = "The selected folder is not usable as a pen"
        }
    }

    fun refreshCatalog() {
        if (catalogProgress != null) return
        catalogProgress = 0 to 0
        viewModelScope.launch {
            try {
                catalogEntries = withContext(Dispatchers.IO) { catalog.refresh { d, t -> catalogProgress = d to t } }
                recompute()
            } catch (e: CancellationException) {
                throw e
            } catch (e: CatalogStructureException) {
                message = e.message
            } catch (e: Exception) {
                message = "Catalog refresh failed: ${errMsg(e)}"
            } finally {
                catalogProgress = null
            }
        }
    }

    fun checkUpdates() = launchOp("Checking for updates", cancellable = true) {
        if (catalogEntries.isEmpty()) { message = "The catalog is not loaded yet. Use Refresh catalog."; return@launchOp }
        connect(true) // re-read the pen: the headers must be current (SPEC section 7, step 1)
        if (!connected) { message = "Pen not connected"; return@launchOp }
        checks.clear()
        val files = penFiles
        setOp("Checking for updates", bytes = false)
        val done = java.util.concurrent.atomic.AtomicInteger()
        withContext(Dispatchers.IO) {
            val sem = Semaphore(4)
            coroutineScope {
                files.map { f ->
                    async {
                        sem.withPermit {
                            if (cancelled) return@withPermit
                            val r = try {
                                Check(status = checkPenFile(f, catalogEntries))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Check(error = errMsg(e))
                            }
                            checks[f.name] = r
                            val n = done.incrementAndGet().toLong()
                            withContext(Dispatchers.Main) { op = op?.copy(done = n, total = files.size.toLong()) }
                        }
                    }
                }.awaitAll()
            }
        }
        if (cancelled) message = "Cancelled"
        else if (checks.values.any { it.error != null }) message = "Some files could not be checked: ${checks.values.firstNotNullOf { it.error }}"
    }

    /** Live size, space check, download, copy under [penName], cache cleanup. Blocks. */
    private fun transfer(url: String, catalogName: String, penName: String, prefix: String = "") =
        synchronized(transferLock) { transferLocked(url, catalogName, penName, prefix) }

    private fun transferLocked(url: String, catalogName: String, penName: String, prefix: String) {
        setOp("${prefix}Checking $penName")
        val needed = fetchRemoteGme(url).size
        val free = pen.freeBytes()
        if (free != null && free < needed) {
            throw IOException("Not enough space for $penName: needs ${mb(needed)}, free ${mb(free)}")
        }
        setOp("${prefix}Downloading $penName")
        val f = downloadGme(url, cacheDir, catalogName, progress)
        try {
            val remoteId = f.inputStream().use { ins ->
                val b = ByteArray(GME_HEADER_BYTES); var n = 0
                while (n < b.size) { val r = ins.read(b, n, b.size - n); if (r < 0) break; n += r }
                b.copyOf(n)
            }.let(::parseGmeHeader)?.productId
            val onPenId = penFiles.firstOrNull { filenameKey(it.name) == filenameKey(penName) }?.header?.productId
            if (remoteId != null && onPenId != null && remoteId != onPenId) {
                throw IOException("$penName on the pen is a different book (product ID $onPenId) than the download (ID $remoteId). The pen was not changed.")
            }
            setOp("${prefix}Copying $penName to pen")
            pen.install(f, penName, progress)
        } finally {
            f.delete()
        }
    }

    fun update(file: PenFile) = launchOp("Updating ${file.name}", cancellable = true, reload = true) {
        val m = matches[file.name] as? Match.Found ?: throw IOException("No catalog match for ${file.name}")
        withContext(Dispatchers.IO) { transfer(m.file.url, m.file.filename, file.name) }
        checks[file.name] = Check(Status.UP_TO_DATE)
        message = "Updated ${file.name}"
    }

    fun updateAll() = launchOp("Updating", cancellable = true, reload = true) {
        val todo = penFiles.filter { checks[it.name]?.status == Status.UPDATE_AVAILABLE }
        val failed = mutableListOf<String>()
        var ok = 0
        for ((i, f) in todo.withIndex()) {
            try {
                val m = matches[f.name] as? Match.Found ?: throw IOException("no catalog match")
                withContext(Dispatchers.IO) { transfer(m.file.url, m.file.filename, f.name, "(${i + 1} of ${todo.size}) ") }
                checks[f.name] = Check(Status.UP_TO_DATE)
                ok++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cancelled) { failed += "cancelled"; break }
                failed += "${f.name} (${errMsg(e)})"
                if (!withContext(Dispatchers.IO) { pen.isConnected() }) { failed += "pen disconnected, stopped"; break }
            }
        }
        message = if (failed.isEmpty()) "Updated $ok of ${todo.size} files" else "Updated $ok of ${todo.size}. Failed: ${failed.joinToString("; ")}"
    }

    fun add(file: CatalogFile) = launchOp("Adding ${file.filename}", cancellable = true, reload = true) {
        withContext(Dispatchers.IO) { transfer(file.url, file.filename, file.filename) }
        message = "Added ${file.filename}"
    }

    fun delete(file: PenFile) = launchOp("Deleting ${file.name}", reload = true) {
        withContext(Dispatchers.IO) { pen.delete(file.name) }
        checks.remove(file.name)
    }
}

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // A USB drive needs a moment to mount after attach. After detach the check can run at once.
            vm.recheckLater(if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED || intent.action == Intent.ACTION_MEDIA_MOUNTED) 2500 else 300)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PenLoaderTheme {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { vm.selectPen(it) }
                val keepOn = vm.op?.cancellable == true
                LaunchedEffect(keepOn) {
                    if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                MainScreen(vm) { picker.launch(null) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val usb = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        val media = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED); addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT); addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(this, receiver, usb, ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(this, receiver, media, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onStop() {
        unregisterReceiver(receiver)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        vm.recheck()
    }
}

@Composable
fun PenLoaderTheme(content: @Composable () -> Unit) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel, onSelectPen: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(title = { Text("Pen Loader") }, actions = {
                TextButton(onClick = { menu = true }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "More options" }) { Text("\u22EE") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Refresh catalog") }, enabled = vm.catalogProgress == null, onClick = { menu = false; vm.refreshCatalog() })
                    DropdownMenuItem(text = { Text("Select pen") }, enabled = !vm.busy, onClick = { menu = false; onSelectPen() })
                }
            })
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Text("\u25A4") }, label = { Text("Pen") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Text("\u2315") }, label = { Text("Search") })
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            vm.message?.let { m ->
                Card(Modifier.fillMaxWidth().padding(8.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.secondaryContainer)) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(m, Modifier.weight(1f))
                        TextButton(onClick = { vm.message = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("OK") }
                    }
                }
            }
            vm.op?.let { o ->
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    val unit = if (o.bytes) "MB" else "files"
                    val div = if (o.bytes) 1_000_000.0 else 1.0
                    val fmt = "%.0f"
                    Text(
                        if (o.total > 0) "${o.label}: ${fmt.format(o.done / div)} of ${fmt.format(o.total / div)} $unit" else o.label,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (o.total > 0) LinearProgressIndicator(progress = { (o.done.toFloat() / o.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (o.cancellable) TextButton(onClick = { vm.cancel() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                }
            }
            vm.catalogProgress?.let { (d, t) ->
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(if (t > 0) "Refreshing catalog: $d of $t" else "Refreshing catalog")
                    if (t > 0) LinearProgressIndicator(progress = { d.toFloat() / t }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            if (tab == 0) PenScreen(vm, onSelectPen) else SearchScreen(vm, onSelectPen)
        }
    }
}

@Composable
fun Badge(text: String, error: Boolean = false, good: Boolean = false) {
    val c = when {
        error -> MaterialTheme.colorScheme.errorContainer
        good -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    Surface(color = c, shape = RoundedCornerShape(8.dp)) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun NotConnectedBanner(vm: MainViewModel, onSelectPen: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(8.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(12.dp)) {
            Text("Pen not connected. Plug in the pen with the USB-C cable, then tap Retry. If it still fails, select the pen again.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onSelectPen, enabled = !vm.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Select pen") }
                OutlinedButton(onClick = { vm.recheck(true) }, enabled = !vm.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Retry") }
            }
        }
    }
}

@Composable
fun PenScreen(vm: MainViewModel, onSelectPen: () -> Unit) {
    var toDelete by remember { mutableStateOf<PenFile?>(null) }
    val updatable = vm.penFiles.count { vm.checks[it.name]?.status == Status.UPDATE_AVAILABLE }
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "status") {
            if (!vm.connected) NotConnectedBanner(vm, onSelectPen)
            else Text(
                "Pen connected" + (vm.freeBytes?.let { " - ${size(it)} free" } ?: "") + " - ${vm.penFiles.size} files",
                Modifier.padding(12.dp), style = MaterialTheme.typography.titleSmall,
            )
        }
        item(key = "buttons") {
            Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.checkUpdates() }, enabled = vm.connected && !vm.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Check for updates") }
                Button(onClick = { vm.updateAll() }, enabled = vm.connected && !vm.busy && updatable > 0, modifier = Modifier.heightIn(min = 48.dp)) { Text("Update all ($updatable)") }
            }
        }
        items(vm.penFiles, key = { it.name }) { f ->
            val m = vm.matches[f.name]
            val title = (m as? Match.Found)?.entry?.title ?: f.name
            val chk = vm.checks[f.name]
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${f.name} - ${size(f.size)}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        chk?.error != null -> Badge("Check failed: ${chk.error}", error = true)
                        chk?.status != null -> Badge(chk.status.label, error = chk.status != Status.UP_TO_DATE && chk.status != Status.UPDATE_AVAILABLE, good = chk.status == Status.UP_TO_DATE)
                        m is Match.NotInCatalog -> Badge(Status.NOT_IN_CATALOG.label, error = true)
                        m is Match.NameIdMismatch -> Badge(Status.NAME_ID_MISMATCH.label, error = true)
                        m is Match.SeveralMatches -> Badge(Status.SEVERAL_MATCHES.label, error = true)
                        else -> Badge("Not checked")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (chk?.status == Status.UPDATE_AVAILABLE) {
                        Button(onClick = { vm.update(f) }, enabled = vm.connected && !vm.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Update") }
                    }
                    TextButton(
                        onClick = { toDelete = f }, enabled = vm.connected && !vm.busy,
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Delete $title" },
                    ) { Text("Delete") }
                }
            }
        }
    }
    toDelete?.let { f ->
        val title = (vm.matches[f.name] as? Match.Found)?.entry?.title ?: f.name
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Delete from pen?") },
            text = { Text("\"$title\" (${f.name}) will be removed from the pen.") },
            confirmButton = { TextButton(onClick = { toDelete = null; vm.delete(f) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
fun SearchScreen(vm: MainViewModel, onSelectPen: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val all = remember(query, vm.catalogEntries) { if (query.isBlank()) emptyList() else searchCatalog(vm.catalogEntries, query) }
    val results = all.take(100)
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            label = { Text("Title or article number") },
            modifier = Modifier.fillMaxWidth().padding(8.dp),
        )
        LazyColumn(Modifier.fillMaxSize()) {
            if (!vm.connected) item(key = "banner") { NotConnectedBanner(vm, onSelectPen) }
            if (vm.catalogEntries.isEmpty()) item(key = "empty") {
                Text("The catalog is not loaded. Use the menu: Refresh catalog.", Modifier.padding(12.dp))
            } else if (query.isNotBlank() && results.isEmpty()) item(key = "none") { Text("No results", Modifier.padding(12.dp)) }
            if (all.size > 100) item(key = "cut") { Text("First 100 of ${all.size} results", Modifier.padding(horizontal = 12.dp)) }
            items(results, key = { it.pageId }) { e ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(e.title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        (if (e.articleNumbers.isNotEmpty()) "Art. ${e.articleNumbers.joinToString(", ")} - " else "") + e.category,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    for (f in e.files) {
                        val penName = vm.onPen[f.url]
                        val sameName = if (penName == null) vm.penFiles.firstOrNull { filenameKey(it.name) == filenameKey(f.filename) } else null
                        val mm = sameName?.let { vm.matches[it.name] }
                        Text(f.filename, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        when {
                            penName != null -> Badge("On pen", good = true)
                            mm is Match.SeveralMatches -> Badge(Status.SEVERAL_MATCHES.label, error = true)
                            sameName != null -> Badge("Name/ID mismatch: the pen has a different book under this name", error = true)
                            else -> Button(
                                onClick = { vm.add(f) }, enabled = vm.connected && !vm.busy,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Add to pen" + (f.size?.let { " (${mb(it)})" } ?: "")) }
                        }
                    }
                }
            }
        }
    }
}
