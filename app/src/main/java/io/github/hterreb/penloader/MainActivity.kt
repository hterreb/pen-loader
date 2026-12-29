package io.github.hterreb.penloader

import android.annotation.SuppressLint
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
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** The one running pen or network operation. [bytes] says whether done/total are bytes or a count. */
data class Op(val label: String, val done: Long = 0, val total: Long = 0, val cancellable: Boolean = false, val bytes: Boolean = true)

/** Result of an update check for one pen file: a status or an error text. */
data class Check(val status: Status? = null, val error: String? = null, val found: Match.Found? = null)

/** At least this long between two page requests to the catalog server (the pause that a typical robots.txt asks for). */
internal const val PAGE_GAP_MS = 5_000L

/** After a round with failed pages, the fill waits this long before it tries them again. */
private const val RETRY_ROUND_MS = 60_000L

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

/** The message for files that the pen does not support. */
internal fun refusedText(names: List<String>) =
    "Not added: ${names.joinToString()}. Supported file types: ${PEN_EXTENSIONS.joinToString { ".$it" }}"

/** A file that the user picked on the phone. */
class Picked(val uri: Uri, val name: String)

/** A pick that waits for the answer "replace files on the pen?". */
class AddAsk(val files: List<Picked>, val clash: List<String>, val refused: List<String>)

private fun mb(b: Long) = "%.0f MB".format(b / 1_000_000.0)
private fun size(b: Long) = if (b >= 1_000_000_000L) "%.1f GB".format(b / 1_000_000_000.0) else mb(b)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val pen = Pen(app)
    private val catalog = Catalog(File(app.filesDir, "catalog.json"))
    private val cacheDir = app.cacheDir
    private val resolver = app.contentResolver

    private companion object { val transferLock = Any() }

    var connected by mutableStateOf(false)
    var penFiles by mutableStateOf<List<PenFile>>(emptyList())
    var freeBytes by mutableStateOf<Long?>(null)
    var catalogEntries by mutableStateOf<List<CatalogEntry>>(emptyList())
    var matches by mutableStateOf<Map<String, Match>>(emptyMap())
    var onPen by mutableStateOf<Map<String, String>>(emptyMap()) // catalog file URL -> pen file name
    val checks = mutableStateMapOf<String, Check>()
    var op by mutableStateOf<Op?>(null)
    var refreshing by mutableStateOf(false)
    var filling by mutableStateOf(false) // the background fill of catalog pages runs
    var catalogAddress by mutableStateOf<String?>(null) // null = the user has not chosen a catalog
    var choosing by mutableStateOf(false) // shows the catalog choice although a catalog is loaded
    var searching by mutableStateOf<String?>(null) // the text of the open web search ("" = default query), null = closed
    var finding by mutableStateOf(false) // the catalog list loads
    var listed by mutableStateOf<List<ListedCatalog>>(emptyList()) // the loaded catalog list
    var addAsk by mutableStateOf<AddAsk?>(null)
    var message by mutableStateOf<String?>(null)
    val busy get() = op != null

    @Volatile private var cancelled = false
    private var lastTick = 0L
    private val net = Mutex() // held by a user operation, a refresh or one fill step: they never run together
    private var fillJob: Job? = null
    private var foreground = false
    private var lastPage = 0L // SystemClock.elapsedRealtime() at the end of the last request to the catalog server

    init {
        viewModelScope.launch {
            // The lock keeps this from deleting the part file of a transfer that an older ViewModel still runs.
            withContext(Dispatchers.IO) {
                synchronized(transferLock) { cacheDir.listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() } }
            }
            catalogEntries = withContext(Dispatchers.IO) { catalog.load() }
            catalogAddress = withContext(Dispatchers.IO) { catalog.address }
            recompute()
            // No network access before the user has chosen a catalog.
            catalogAddress?.let { if (withContext(Dispatchers.IO) { catalog.isStale() }) refreshCatalog(it) else startFillIfForeground() }
        }
    }

    private fun recompute() {
        val m = penFiles.associate { it.name to matchPenFile(it, catalogEntries) }
        matches = m
        onPen = m.entries.mapNotNull { (n, v) -> (v as? Match.Found)?.let { it.file.url to n } }.toMap()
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
                net.withLock { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = if (cancelled) "Cancelled" else errMsg(e)
            } finally {
                lastPage = SystemClock.elapsedRealtime()
                if (reload) {
                    try { connect(true) } catch (e: Exception) { if (message == null) message = "Pen: ${errMsg(e)}" }
                }
                op = null
            }
        }
    }

    /**
     * Waits until no operation runs. For the answer of a system picker: it arrives together with onResume, whose pen
     * check would make [launchOp] drop the choice of the user.
     */
    private suspend fun idle() { while (op != null) delay(50) }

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
        viewModelScope.launch {
            idle()
            launchOp("Connecting to pen") {
                withContext(Dispatchers.IO) { pen.select(uri) }
                checks.clear()
                connect(true)
                if (!connected) message = "The selected folder is not usable as a pen"
            }
        }
    }

    /** Loads the catalog list. Runs only after a tap on "Find catalogs". */
    fun findCatalogs() {
        if (finding) return
        finding = true
        message = null
        viewModelScope.launch {
            try {
                listed = net.withLock { withContext(Dispatchers.IO) { loadCatalogList() } }
                if (listed.isEmpty()) message = "The catalog list is empty. Search the web instead."
            } catch (e: IOException) {
                message = "The catalog list could not be loaded: ${errMsg(e)}. Try again, or search the web."
            } finally {
                finding = false
            }
        }
    }

    /** Loads the catalog at [address]. A failure keeps the old catalog and its address. */
    fun refreshCatalog(address: String) {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            try {
                net.withLock {
                    catalogEntries = withContext(Dispatchers.IO) { catalog.refresh(address) }
                    lastPage = SystemClock.elapsedRealtime()
                }
                catalogAddress = address
                choosing = false
                searching = null
                checks.clear()
                recompute()
            } catch (e: CancellationException) {
                throw e
            } catch (e: CatalogStructureException) {
                message = e.message
            } catch (e: Exception) {
                message = if (searching != null) "${errMsg(e)}. Tap another result." else "Catalog refresh failed: ${errMsg(e)}"
            } finally {
                refreshing = false
            }
            startFillIfForeground()
        }
    }

    /** Called by the activity on start and stop: the fill runs only while the app is in the foreground. */
    fun setForeground(on: Boolean) {
        foreground = on
        if (on) startFillIfForeground() else fillJob?.cancel()
    }

    private fun startFillIfForeground() {
        if (!foreground || fillJob?.isActive == true) return
        val old = fillJob // cancelled, but it can still wait for a network answer
        fillJob = viewModelScope.launch { old?.join(); fill() }
    }

    /**
     * Reads the unresolved catalog pages one at a time, [PAGE_GAP_MS] apart, while the app is in the foreground.
     * The state is in the catalog cache, so a restart goes on where this stopped. A failed page is skipped and comes
     * again in the next round, after [RETRY_ROUND_MS]. ponytail: no back-off by the kind of failure.
     */
    private suspend fun fill() {
        filling = true
        try {
            while (true) {
                var failed = 0
                for (e in withContext(Dispatchers.IO) { catalog.unresolved() }) {
                    delay(PAGE_GAP_MS - (SystemClock.elapsedRealtime() - lastPage))
                    while (op != null || refreshing || !net.tryLock()) delay(500) // the user comes first
                    try {
                        // A refresh or the user can have resolved or removed the page while this waited.
                        if (withContext(Dispatchers.IO) { catalog.unresolved() }.none { it.pageId == e.pageId }) continue
                        withContext(Dispatchers.IO) { catalog.resolve(e, flush = false) }
                        catalogEntries = catalog.load()
                        recompute()
                    } catch (x: CancellationException) {
                        throw x
                    } catch (x: Exception) {
                        failed++
                    } finally {
                        lastPage = SystemClock.elapsedRealtime()
                        net.unlock()
                    }
                }
                if (failed == 0) return
                delay(RETRY_ROUND_MS)
            }
        } finally {
            filling = false
            withContext(NonCancellable + Dispatchers.IO) { catalog.flush() }
        }
    }

    fun checkUpdates() = launchOp("Checking for updates", cancellable = true) {
        if (catalogAddress == null) { message = "Updates come from a catalog. Choose a catalog on the Search tab first."; return@launchOp }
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
                                var found: Match.Found? = null
                                Check(status = checkPenFile(f, catalogEntries, { catalog.resolve(it) }, { found = it }), found = found)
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
        catalogEntries = catalog.load() // a 404 can have resolved entries again
        recompute()
        if (cancelled) message = "Cancelled"
        else if (checks.values.any { it.error != null }) message = "Some files could not be checked: ${checks.values.firstNotNullOf { it.error }}"
    }

    /** Live size, space check, download, copy under [penName], cache cleanup. Blocks. */
    private fun transfer(entry: CatalogEntry, file: CatalogFile, penName: String, prefix: String = "") =
        synchronized(transferLock) {
            with404Retry(entry, file, { catalog.resolve(it) }) { transferLocked(it.url, it.filename, penName, prefix) }
        }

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
            installChecked(f, penName, prefix)
        } finally {
            f.delete()
        }
    }

    /** Refuses a different book under the same name (by product ID), then copies [f] to the pen. */
    private fun installChecked(f: File, penName: String, prefix: String) {
        val newId = f.inputStream().use { ins ->
            val b = ByteArray(GME_HEADER_BYTES); var n = 0
            while (n < b.size) { val r = ins.read(b, n, b.size - n); if (r < 0) break; n += r }
            b.copyOf(n)
        }.let(::parseGmeHeader)?.productId
        val onPenId = penFiles.firstOrNull { filenameKey(it.name) == filenameKey(penName) }?.header?.productId
        if (newId != null && onPenId != null && newId != onPenId) {
            throw IOException("$penName on the pen is a different book (product ID $onPenId) than the new file (ID $newId). The pen was not changed.")
        }
        setOp("${prefix}Copying $penName to pen")
        pen.install(f, penName, progress)
    }

    private fun pickedName(uri: Uri): String =
        (resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "").substringAfterLast('/')

    /** Called with the files from the system picker. Refuses unsupported types and asks before replacing. */
    fun addFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val picked = try {
                withContext(Dispatchers.IO) { uris.map { Picked(it, pickedName(it)) } }
            } catch (e: Exception) {
                message = "Could not read the selected files: ${errMsg(e)}"; return@launch
            }
            val (good, bad) = picked.partition { isPenFile(it.name) }
            val refused = bad.map { it.name }
            if (good.isEmpty()) { message = refusedText(refused); return@launch }
            idle() // from here to startAdd nothing suspends, and the pen list is current
            val clash = good.map { it.name }.filter { n -> penFiles.any { filenameKey(it.name) == filenameKey(n) } }
            if (clash.isEmpty()) startAdd(good, refused) else addAsk = AddAsk(good, clash, refused)
        }
    }

    fun confirmAdd() {
        val a = addAsk ?: return
        addAsk = null
        startAdd(a.files, a.refused)
    }

    fun cancelAdd() { addAsk = null }

    /** Copy to the cache, space check, product ID check, copy to the pen, cache cleanup. Blocks. */
    private fun addLocal(p: Picked, prefix: String) = synchronized(transferLock) {
        val f = File(cacheDir, "add.part") // ".part" files are removed at the next start
        try {
            setOp("${prefix}Reading ${p.name}")
            resolver.openInputStream(p.uri)?.use { ins ->
                FileOutputStream(f).use { out ->
                    val buf = ByteArray(256 * 1024)
                    var done = 0L
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress(done, 0)
                    }
                }
            } ?: throw IOException("Cannot open ${p.name}")
            val free = pen.freeBytes()
            if (free != null && free < f.length()) {
                throw IOException("Not enough space for ${p.name}: needs ${mb(f.length())}, free ${mb(free)}")
            }
            installChecked(f, p.name, prefix)
        } finally {
            f.delete()
        }
    }

    private fun startAdd(files: List<Picked>, refused: List<String>) = launchOp("Adding", cancellable = true, reload = true) {
        val failed = mutableListOf<String>()
        var ok = 0
        for ((i, p) in files.withIndex()) {
            try {
                withContext(Dispatchers.IO) { addLocal(p, if (files.size > 1) "(${i + 1} of ${files.size}) " else "") }
                ok++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cancelled) { failed += "cancelled"; break }
                failed += "${p.name} (${errMsg(e)})"
                if (!withContext(Dispatchers.IO) { pen.isConnected() }) { failed += "pen disconnected, stopped"; break }
            }
        }
        val result = if (failed.isEmpty()) "Added $ok of ${files.size} files" else "Added $ok of ${files.size}. Failed: ${failed.joinToString("; ")}"
        message = if (refused.isEmpty()) result else "$result. ${refusedText(refused)}"
    }

    fun update(file: PenFile) = launchOp("Updating ${file.name}", cancellable = true, reload = true) {
        val m = foundFor(file.name) ?: throw IOException("No catalog match for ${file.name}")
        withContext(Dispatchers.IO) { transfer(m.entry, m.file, file.name) }
        catalogEntries = catalog.load()
        checks[file.name] = Check(Status.UP_TO_DATE)
        message = "Updated ${file.name}"
    }

    fun updateAll() = launchOp("Updating", cancellable = true, reload = true) {
        val todo = penFiles.filter { checks[it.name]?.status == Status.UPDATE_AVAILABLE }
        val failed = mutableListOf<String>()
        var ok = 0
        for ((i, f) in todo.withIndex()) {
            try {
                val m = foundFor(f.name) ?: throw IOException("no catalog match")
                withContext(Dispatchers.IO) { transfer(m.entry, m.file, f.name, "(${i + 1} of ${todo.size}) ") }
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
        catalogEntries = catalog.load()
        message = if (failed.isEmpty()) "Updated $ok of ${todo.size} files" else "Updated $ok of ${todo.size}. Failed: ${failed.joinToString("; ")}"
    }

    /** The catalog match of a pen file: from the catalog, or from the probe of the last update check. */
    private fun foundFor(name: String) = matches[name] as? Match.Found ?: checks[name]?.found

    /** Adding never replaces a file on the pen. An update or a delete is a separate choice of the user. */
    private fun refuseSameName(name: String) {
        penFiles.firstOrNull { filenameKey(it.name) == filenameKey(name) }?.let {
            throw IOException("${it.name} is already on the pen. To replace it, delete it first.")
        }
    }

    fun add(entry: CatalogEntry, file: CatalogFile) = launchOp("Adding ${file.filename}", cancellable = true, reload = true) {
        refuseSameName(file.filename)
        withContext(Dispatchers.IO) { transfer(entry, file, file.filename) }
        catalogEntries = catalog.load()
        message = "Added ${file.filename}"
    }

    /** The user taps an entry whose page was not read yet: read it at once, add the file when there is one. */
    fun add(entry: CatalogEntry) = launchOp("Reading catalog page", cancellable = true, reload = true) {
        val r = withContext(Dispatchers.IO) { catalog.resolve(entry) }
        catalogEntries = catalog.load()
        recompute()
        when (r.files.size) {
            0 -> message = "No audio files on this page"
            1 -> {
                refuseSameName(r.files[0].filename)
                withContext(Dispatchers.IO) { transfer(r, r.files[0], r.files[0].filename) }
                message = "Added ${r.files[0].filename}"
            }
            else -> message = "This page has ${r.files.size} files. Choose one."
        }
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
                val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.addFiles(it) }
                val keepOn = vm.op?.cancellable == true
                LaunchedEffect(keepOn) {
                    if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                MainScreen(vm, onSelectPen = { picker.launch(null) }, onAddFiles = { filePicker.launch(arrayOf("*/*")) })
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
        vm.setForeground(true)
    }

    override fun onStop() {
        vm.setForeground(false)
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
fun MainScreen(vm: MainViewModel, onSelectPen: () -> Unit, onAddFiles: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(title = { Text("Pen Loader") }, actions = {
                TextButton(onClick = { menu = true }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "More options" }) { Text("\u22EE") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Refresh catalog") }, enabled = !vm.refreshing && vm.catalogAddress != null,
                        onClick = { menu = false; vm.catalogAddress?.let { vm.refreshCatalog(it) } },
                    )
                    DropdownMenuItem(text = { Text("Change catalog") }, enabled = !vm.refreshing, onClick = { menu = false; vm.choosing = true; tab = 1 })
                    DropdownMenuItem(text = { Text("Select pen") }, enabled = !vm.busy, onClick = { menu = false; onSelectPen() })
                    DropdownMenuItem(text = { Text("Privacy policy") }, onClick = {
                        menu = false
                        try {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL)))
                        } catch (e: Exception) {
                            vm.message = "No browser found. The privacy policy is at $PRIVACY_URL"
                        }
                    })
                    DropdownMenuItem(text = { Text("About") }, onClick = { menu = false; about = true })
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
            if (vm.refreshing || vm.finding) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(if (vm.finding) "Finding catalogs" else "Refreshing catalog")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            } else {
                val open = vm.catalogEntries.count { !it.resolved }
                if (vm.filling && open > 0) {
                    Text(
                        "Reading catalog pages: ${vm.catalogEntries.size - open} of ${vm.catalogEntries.size}",
                        Modifier.padding(horizontal = 12.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (tab == 0) PenScreen(vm, onSelectPen, onAddFiles, onFind = { tab = 1 }) else SearchScreen(vm, onSelectPen)
        }
    }
    vm.addAsk?.let { a ->
        AlertDialog(
            onDismissRequest = { vm.cancelAdd() },
            title = { Text("Replace files on the pen?") },
            text = { Text("These files are already on the pen and will be replaced: ${a.clash.joinToString()}") },
            confirmButton = { TextButton(onClick = { vm.confirmAdd() }, enabled = !vm.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Replace") } },
            dismissButton = { TextButton(onClick = { vm.cancelAdd() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") } },
        )
    }
    if (about) {
        val version = remember { try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { null } ?: "" }
        AlertDialog(
            onDismissRequest = { about = false },
            title = { Text("About Pen Loader") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Version $version")
                    Text("Developer: chaser studios")
                    Text("Pen Loader is an independent app. It is not affiliated with any pen maker or publisher. Files from a catalog come from the servers of that catalog.")
                }
            },
            confirmButton = { TextButton(onClick = { about = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("OK") } },
        )
    }
}

private const val PRIVACY_URL = "https://hterreb.github.io/pen-loader/privacy.html"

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
@OptIn(ExperimentalLayoutApi::class)
fun PenScreen(vm: MainViewModel, onSelectPen: () -> Unit, onAddFiles: () -> Unit, onFind: () -> Unit) {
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
            FlowRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onAddFiles, enabled = vm.connected && !vm.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Add files") }
                Button(onClick = { vm.checkUpdates() }, enabled = vm.connected && !vm.busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("Check for updates") }
                Button(onClick = { vm.updateAll() }, enabled = vm.connected && !vm.busy && updatable > 0, modifier = Modifier.heightIn(min = 48.dp)) { Text("Update all ($updatable)") }
            }
        }
        if (vm.catalogAddress == null) item(key = "catalog") {
            Column(Modifier.padding(12.dp)) {
                Text("No catalog chosen yet. Find catalogs, then tap one.")
                FindCatalogsButton(vm, onFind)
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
                        chk?.status != null -> Badge(chk.status.label, error = chk.status == Status.NAME_ID_MISMATCH || chk.status == Status.SEVERAL_MATCHES, good = chk.status == Status.UP_TO_DATE)
                        vm.catalogAddress == null -> {} // no catalog chosen: no status
                        m is Match.NotInCatalog -> Badge((if (vm.catalogEntries.any { !it.resolved }) Status.NOT_FOUND_YET else Status.NOT_IN_CATALOG).label)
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
fun CatalogRow(title: String, note: String?, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (!note.isNullOrBlank()) Text(note, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun FindCatalogsButton(vm: MainViewModel, onFind: () -> Unit = {}) {
    Button(onClick = { vm.findCatalogs(); onFind() }, enabled = !vm.refreshing && !vm.finding, modifier = Modifier.heightIn(min = 48.dp)) { Text("Find catalogs") }
    Text("Loads a list from pen.chaser.page and the title of each page in it. These servers see your IP address.", style = MaterialTheme.typography.bodySmall)
}

/** The catalog choice: the catalog list, then a web search and one text field for another search text or an address. */
@Composable
fun CatalogChooser(vm: MainViewModel) {
    var text by rememberSaveable { mutableStateOf("") }
    val typed = if (text.isBlank()) null else normalizeAddress(text)?.takeIf { '.' in it }
    val free = !vm.refreshing && !vm.finding
    vm.searching?.let { q ->
        // The result page stays open until a catalog is loaded, so that a wrong result costs only one more tap.
        WebSearch(searchUrl(q), onPick = { vm.message = null; vm.refreshCatalog(it) }, onClose = { vm.searching = null })
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "intro") {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text("Find catalogs, then tap one.")
                FindCatalogsButton(vm)
            }
        }
        items(vm.listed, key = { it.address }) { c -> CatalogRow(c.label, if (c.supported) "Tap to use this catalog" else "Not supported yet", free && c.supported) { vm.message = null; vm.refreshCatalog(c.address) } }
        item(key = "other") { Text("Other catalogs", Modifier.padding(start = 12.dp, end = 12.dp, top = 24.dp), style = MaterialTheme.typography.titleSmall) }
        item(key = "field") {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                label = { Text("Web address, or a search text") },
                modifier = Modifier.fillMaxWidth().padding(8.dp),
            )
        }
        if (typed != null) item(key = "typed") { CatalogRow("Use $typed", null, free) { vm.refreshCatalog(typed) } }
        else item(key = "web") {
            Column(Modifier.padding(horizontal = 12.dp)) {
                OutlinedButton(onClick = { vm.message = null; vm.searching = text }, enabled = free, modifier = Modifier.heightIn(min = 48.dp)) { Text("Search the web") }
                Text("Tap a result to use that page. The search text and your IP address go to the search engine.", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (vm.catalogAddress != null) item(key = "keep") {
            TextButton(onClick = { vm.choosing = false }, modifier = Modifier.padding(horizontal = 4.dp).heightIn(min = 48.dp)) { Text("Keep the current catalog") }
        }
    }
}

private fun clearWebData(web: WebView?) {
    web?.run { clearCache(true); clearHistory(); clearFormData() }
    CookieManager.getInstance().removeAllCookies(null)
    WebStorage.getInstance().deleteAllData()
}

/**
 * The result page of the search engine in a WebView. A tap on a result does not open the page: [searchNavigation]
 * takes its address and [onPick] loads it as the catalog. JavaScript is on, because the search engine can ask the user
 * to pass a check that needs it. No file or content access, no JavaScript interface, no location, no third-party
 * cookies. Cookies and cache go when it closes, and when it opens, in case Android stopped the app before the last close.
 */
@Composable
fun WebSearch(url: String, onPick: (String) -> Unit, onClose: () -> Unit) {
    var failed by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val pick by rememberUpdatedState(onPick)
    val close by rememberUpdatedState(onClose)
    var gone by remember { mutableStateOf(false) } // the web process died: only destroy() is allowed
    val web = remember {
        WebView(ctx).apply {
            @SuppressLint("SetJavaScriptEnabled")
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setGeolocationEnabled(false)
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    return when (val n = searchNavigation(request.url.toString())) {
                        SearchNav.Stay -> false
                        SearchNav.Block -> true
                        is SearchNav.Pick -> { pick(n.address); true }
                    }
                }
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) failed = true
                }
                // Without this, Android stops the whole app when the web process dies.
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { gone = true; close(); return true }
                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    // 4xx: the search engine shows its own page, for example a check that the user can pass.
                    if (request.isForMainFrame && response.statusCode >= 500) failed = true
                }
            }
            clearWebData(this)
            loadUrl(url)
        }
    }
    DisposableEffect(web) {
        onDispose {
            if (!gone) web.stopLoading()
            (web.parent as? ViewGroup)?.removeView(web)
            clearWebData(if (gone) null else web)
            web.destroy()
        }
    }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) { Text("Close") }
            Text("Tap a page with audio files")
        }
        if (failed) Text("The search page could not be loaded. Check the network, then close and try again.", Modifier.padding(12.dp))
        AndroidView(factory = { web }, modifier = Modifier.weight(1f).fillMaxWidth())
    }
}

@Composable
fun SearchScreen(vm: MainViewModel, onSelectPen: () -> Unit) {
    if (vm.catalogAddress == null || vm.choosing) { CatalogChooser(vm); return }
    var query by rememberSaveable { mutableStateOf("") }
    val all = remember(query, vm.catalogEntries) {
        if (query.isBlank()) emptyList() else searchCatalog(vm.catalogEntries.filter { !it.resolved || it.files.isNotEmpty() }, query)
    }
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
                Text("The catalog is empty. Use the menu: Refresh catalog.", Modifier.padding(12.dp))
            } else if (query.isNotBlank() && results.isEmpty()) item(key = "none") { Text("No results", Modifier.padding(12.dp)) }
            if (all.size > 100) item(key = "cut") { Text("First 100 of ${all.size} results", Modifier.padding(horizontal = 12.dp)) }
            items(results, key = { it.pageId }) { e ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(e.title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        (if (e.articleNumbers.isNotEmpty()) "Art. ${e.articleNumbers.joinToString(", ")} - " else "") + e.category,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!e.resolved && e.files.isEmpty()) Button(
                        onClick = { vm.add(e) }, enabled = vm.connected && !vm.busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("Add to pen") }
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
                                onClick = { vm.add(e, f) }, enabled = vm.connected && !vm.busy,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Add to pen" + (f.size?.let { " (${mb(it)})" } ?: "")) }
                        }
                    }
                }
            }
        }
    }
}
