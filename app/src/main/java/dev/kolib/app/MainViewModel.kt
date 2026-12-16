@file:OptIn(kotlinx.coroutines.FlowPreview::class)

package dev.kolib.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.kolib.app.backup.DatabaseBackup
import dev.kolib.app.kobo.AfterConnect
import dev.kolib.app.kobo.KoboNotFoundException
import dev.kolib.app.kobo.KoboBook
import dev.kolib.app.kobo.KoboRepository
import dev.kolib.app.kobo.KoboSender
import dev.kolib.app.kobo.KoboDatabaseChangedException
import dev.kolib.app.kobo.KoboSyncRunner
import dev.kolib.app.kobo.KoboTagReader
import dev.kolib.app.kobo.KoboTagStore
import dev.kolib.app.kobo.KoboView
import dev.kolib.app.kobo.KoboSession
import dev.kolib.app.kobo.VolumeCandidate
import dev.kolib.app.kobo.WriteCheckResult
import dev.kolib.app.log.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

sealed interface Connection {
    /** No Kobo drive is mounted. [usb] says whether a Kobo is plugged in all the same, and what it's doing. */
    data class Waiting(val usb: UsbKobo = UsbKobo.NONE) : Connection

    /** A drive is mounted but we don't have permission for it yet. */
    data class NeedsAccess(val candidate: VolumeCandidate, val others: List<VolumeCandidate>) : Connection

    data class Working(val step: String) : Connection

    data class Connected(val session: KoboSession, val unplugged: Boolean = false) : Connection

    data class Failed(val message: String, val candidate: VolumeCandidate?) : Connection
}

data class UiState(
    val connection: Connection = Connection.Waiting(),
    val backups: List<DatabaseBackup> = emptyList(),
    /** The backup and health check that run after connecting: null while running. */
    val afterConnect: AfterConnect? = null,
    val afterConnectRunning: Boolean = false,
    val writeCheck: WriteCheckResult? = null,
    val writeCheckRunning: Boolean = false,
    val busyMessage: String? = null,
    val message: String? = null,
    /** What was on the Kobo the last time it was connected, for browsing while it's unplugged. */
    val lastSeen: KoboView? = null,
    /** Every Kobo the app has a saved copy of (someone may have two), the one seen last first. */
    val knownKobos: List<dev.kolib.app.kobo.KnownKobo> = emptyList(),
    /** Books deleted from the Kobo that it hasn't caught up with yet (it does once ejected). */
    val removedIds: Set<String> = emptySet(),
    /** The Kobo's database is being brought in line with the library. */
    val syncing: Boolean = false,
    /** Tags of the Kobo's books, read from their files (the Kobo's database has none), by path in lower case. */
    val koboTags: Map<String, KoboTagStore.Entry> = emptyMap(),
    /** While tags are being read from the Kobo's books: how many done, out of how many. */
    val readingTags: Pair<Int, Int>? = null,
    /** A Kobo plugged in over USB: being opened by Android, or unmounted and safe to unplug. */
    val usbKobo: UsbKobo = UsbKobo.NONE,
) {
    /** What the Kobo screens show: the live Kobo if connected, otherwise the last-seen copy. */
    val koboView: KoboView?
        get() = when (val c = connection) {
            is Connection.Connected -> KoboView.of(c.session, c.session.snapshot.without(removedIds))
            else -> lastSeen?.let { v -> KoboView(v.info, v.snapshot.without(removedIds), v.covers, v.readAtMillis, v.databaseBytes, v.databaseHadWal, null) }
        }
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    /** A paired device to choose books in the library for, asked from outside (the link's notification); null: none. */
    val booksForDevice = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    private val repo = KoboRepository(app)

    /** The reading done on the Kobo described by [info], day by day (from its saved copies; read off the main thread). */
    fun koboReadingDays(info: dev.kolib.app.kobo.KoboDeviceInfo): Map<String, Int> = repo.koboReadingDays(info)
    private val library = (app as KoLibApp).library
    private val sender = KoboSender(app)
    private val syncRunner = KoboSyncRunner(repo, library, (app as KoLibApp).pendingKoboRecords)
    private val readingRunner = dev.kolib.app.kobo.ReadingSyncRunner(repo, library, (app as KoLibApp).readingHere)
    private val readingQueue get() = getApplication<KoLibApp>().readingSyncQueue
    private val syncLock = Mutex()
    /** Work waiting for the next sync to be done (see [KoLibApp.koboSyncRequests]). */
    private val syncWaiters = mutableListOf<CompletableDeferred<Unit>>()
    private val removedPrefs = app.getSharedPreferences("kobo_removed", Context.MODE_PRIVATE)
    private var afterConnectJob: Job? = null
    private val _state = MutableStateFlow(UiState(backups = repo.backups.list()))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var connectJob: Job? = null
    private var pollJob: Job? = null
    private var foreground = false

    /** Drive uuids we already tried to open automatically since they were mounted (avoids retry loops). */
    private val autoTried = mutableSetOf<String>()

    private val usbKobo = UsbKoboTracker()
    private var unmountedNews: Job? = null

    /** Watches for another app (a file manager) taking the screen from KoLib when the Kobo connects. */
    private val takeover = dev.kolib.app.kobo.UsbTakeover()
    /** Counts the checks for such apps, so one overtaken by events says nothing. */
    @Volatile private var usbChecks = 0
    private val usbPrefs = app.getSharedPreferences("usb", Context.MODE_PRIVATE)

    /** Apps that may have opened over KoLib when the Kobo connected: KoLib says how to stop them. */
    val takenOverBy = MutableStateFlow<List<dev.kolib.app.kobo.UsbApp>>(emptyList())

    private val volumeCallback: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        object : StorageManager.StorageVolumeCallback() {
            override fun onStateChanged(volume: StorageVolume) {
                AppLog.d("Drive", "Drive '${volume.getDescription(app)}' is now ${volume.state}.")
                refresh(auto = true)
            }
        }.also { cb ->
            app.getSystemService(StorageManager::class.java)
                .registerStorageVolumeCallback(ContextCompat.getMainExecutor(app), cb)
        }
    } else null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            AppLog.d("USB", "USB event: ${intent.action?.substringAfterLast('.')}")
            if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
                androidx.core.content.IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, android.hardware.usb.UsbDevice::class.java)
                    ?.takeIf { it.vendorId == dev.kolib.app.kobo.KoboModels.USB_VENDOR_ID }
                    ?.let { takeover.attached(dev.kolib.app.kobo.UsbHandlers.describe(it), SystemClock.elapsedRealtime()) }
            }
            refresh(auto = true)
        }
    }

    init {
        _state.update { it.copy(removedIds = removedPrefs.getStringSet("ids", emptySet()).orEmpty().toSet()) }
        viewModelScope.launch {
            val seen = withContext(Dispatchers.IO) { repo.loadLastSeen() }
            if (seen != null) _state.update { it.copy(lastSeen = seen) }
            refreshKnownKobos()
            // A Kobo known from before this was remembered: covers are made for its screen.
            if (!dev.kolib.app.kobo.CoverScreen.fromKobo) {
                seen?.info?.screen?.let { dev.kolib.app.kobo.CoverScreen.remember(getApplication(), it) }
            }
            val tags = withContext(Dispatchers.IO) { repo.bookTags.load() }
            _state.update { it.copy(koboTags = tags) }
        }
        viewModelScope.launch {
            // Another device saw a Kobo after this one did: its copy is the one shown (while no Kobo's plugged in).
            (app as KoLibApp).koboCopyTaken.collect {
                refreshKnownKobos()
                val c = _state.value.connection
                if (c is Connection.Connected && !c.unplugged) return@collect
                val seen = withContext(Dispatchers.IO) { repo.loadLastSeen() } ?: return@collect
                _state.update { it.copy(lastSeen = seen) }
                if (!dev.kolib.app.kobo.CoverScreen.fromKobo) {
                    seen.info.screen?.let { dev.kolib.app.kobo.CoverScreen.remember(getApplication(), it) }
                }
            }
        }
        viewModelScope.launch {
            // Several requests close together (a send finishing, a quick edit) make one sync.
            (app as KoLibApp).koboSyncRequests
                .onEach { done -> if (done != null) synchronized(syncWaiters) { syncWaiters += done } }
                .debounce(500)
                .collect { syncWithKobo() }
        }
        ContextCompat.registerReceiver(
            app,
            usbReceiver,
            IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        refresh(auto = true)
    }

    fun onForeground() {
        foreground = true
        refresh(auto = true)
        startPolling()
        checkUsbApps()
    }

    /** KoLib went out of sight; it was last touched at [lastTouch] (milliseconds since start-up). */
    fun onLeft(lastTouch: Long) = takeover.left(SystemClock.elapsedRealtime(), lastTouch)

    /**
     * Whether another app (a file manager) could take the screen when the Kobo connects: if one could,
     * Android offers KoLib beside it, so KoLib can be chosen instead. And if one may just have done so, say
     * how to stop it.
     */
    private fun checkUsbApps() {
        val device = takeover.back()
        val check = ++usbChecks
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val handlers = dev.kolib.app.kobo.UsbHandlers
            val attached = repo.attachedKoboUsb()?.let { handlers.describe(it) }
            val others = handlers.otherApps(app) + (attached?.let { handlers.otherApps(app, it) }.orEmpty())
            handlers.offerKoLib(app, others.isNotEmpty())
            if (device != null && !usbPrefs.getBoolean("takeover_muted", false)) {
                val took = handlers.otherApps(app, device)
                if (took.isNotEmpty() && check == usbChecks) {
                    AppLog.i("USB", "KoLib went out of sight as the Kobo connected. Apps that may have opened: ${took.joinToString { it.name }}.")
                    takenOverBy.value = took
                }
            }
        }
    }

    /**
     * Android opened KoLib for the Kobo: it's the app chosen for it (perhaps just now, in Android's own list of
     * apps, which had the screen for a moment). No other app took over, so there's nothing to say about one.
     */
    fun openedForKobo() {
        usbChecks++
        takeover.forget()
        takenOverBy.value = emptyList()
    }

    /** Stops saying how to keep another app from opening when the Kobo connects. */
    fun muteTakeover() {
        usbPrefs.edit().putBoolean("takeover_muted", true).apply()
        takenOverBy.value = emptyList()
    }

    fun onBackground() {
        foreground = false
        pollJob?.cancel()
    }

    /** While waiting for the Kobo, look every couple of seconds in case Android's events don't arrive. */
    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive && foreground) {
                // While Android opens a Kobo's drive, look often, so it's read as soon as it's there.
                delay(if (_state.value.usbKobo == UsbKobo.OPENING) 500 else 2500)
                val c = _state.value.connection
                if (c is Connection.Waiting || c is Connection.NeedsAccess || (c is Connection.Connected && c.unplugged)) {
                    refresh(auto = true)
                } else if (c is Connection.Connected) {
                    refresh(auto = false)
                }
            }
        }
    }

    /** Re-examines mounted drives; connects automatically to a Kobo we already have permission for. */
    fun refresh(auto: Boolean) {
        val volumes = runCatching { repo.removableVolumes() }.getOrElse {
            AppLog.e("Drive", "Could not list drives", it)
            emptyList()
        }
        val mountedUuids = volumes.mapNotNull { it.uuid }.toSet()
        autoTried.retainAll(mountedUuids) // unplugged drives may be retried after the next plug-in
        // An SD card in the tablet isn't the Kobo's drive.
        val usb = followUsbKobo(driveOpen = volumes.any { !it.isLikelySdCard })

        when (val c = _state.value.connection) {
            is Connection.Working -> return
            is Connection.Connected -> {
                val uuid = c.session.info.volumeUuid
                val stillThere = uuid == null || uuid in mountedUuids
                if (!stillThere && !c.unplugged) {
                    AppLog.i("Kobo", "The Kobo was unplugged or left USB mode.")
                    _state.update { it.copy(connection = c.copy(unplugged = true)) }
                } else if (stillThere && c.unplugged && auto) {
                    val candidate = volumes.firstOrNull { it.uuid == uuid && it.grantedTree != null }
                    if (candidate != null) connect(candidate.grantedTree!!, automatic = true)
                }
                return
            }
            else -> Unit
        }

        val withAccess = volumes.firstOrNull { it.grantedTree != null && (it.isKnownKobo || repo.knownKoboUuid == null) }
        if (withAccess != null && auto && withAccess.uuid !in autoTried) {
            withAccess.uuid?.let { autoTried += it }
            connect(withAccess.grantedTree!!, automatic = true)
            return
        }
        // An SD card in the tablet isn't a Kobo; don't offer it unless it's the only thing the user picks manually.
        val best = volumes.firstOrNull { !it.isLikelySdCard }
        val next: Connection = when {
            best != null -> {
                val current = _state.value.connection
                if (current is Connection.Failed && current.candidate?.uuid == best.uuid) current
                else Connection.NeedsAccess(best, volumes.drop(1))
            }
            else -> Connection.Waiting(usb)
        }
        if (_state.value.connection != next) _state.update { it.copy(connection = next) }
    }

    fun openTreeIntent(candidate: VolumeCandidate?): Intent = repo.openTreeIntent(candidate)

    /** "Try again" after a failure: forget earlier automatic attempts and look afresh. */
    fun retry() {
        autoTried.clear()
        _state.update { it.copy(connection = Connection.Waiting()) }
        refresh(auto = true)
    }

    fun onTreePicked(uri: Uri?) {
        if (uri == null) {
            AppLog.i("Kobo", "Drive picker closed without a choice.")
            return
        }
        try {
            repo.takePermission(uri)
        } catch (e: SecurityException) {
            AppLog.e("Kobo", "Android did not grant lasting access to $uri", e)
            fail(tr("Android didn't give permanent access to that drive. Try again, and tap “Use this folder”, then “Allow”."), null)
            return
        }
        connect(uri, automatic = false, justPicked = true)
    }

    fun reconnect() {
        val c = _state.value.connection
        val uri = (c as? Connection.Connected)?.session?.treeUri
        if (uri != null) connect(uri, automatic = false) else refresh(auto = true)
    }

    private fun connect(treeUri: Uri, automatic: Boolean, justPicked: Boolean = false) {
        if (connectJob?.isActive == true) return
        connectJob = viewModelScope.launch {
            val previous = _state.value.connection
            // Let an earlier backup finish before its files are replaced.
            afterConnectJob?.join()
            _state.update { it.copy(connection = Connection.Working(tr("Connecting…")), writeCheck = null) }
            try {
                val session = repo.connect(treeUri) { step ->
                    _state.update { s -> s.copy(connection = Connection.Working(step)) }
                }
                // Deleted books stay hidden until the Kobo has caught up and stopped listing them.
                val stillListed = _state.value.removedIds.filter { it in session.snapshot.booksById }.toSet()
                saveRemoved(stillListed)
                _state.update {
                    it.copy(
                        connection = Connection.Connected(session),
                        backups = repo.backups.list(),
                        afterConnect = null,
                        afterConnectRunning = true,
                        removedIds = stillListed,
                    )
                }
                runCatching { library.rememberKoboCollections(session.snapshot.collections.map { c -> c.name }) }
                    .onFailure { AppLog.w("Library", "Couldn't remember the Kobo's collections", it) }
                afterConnectJob = viewModelScope.launch {
                    var synced = false
                    try {
                        // A copy to browse while the Kobo is unplugged, with its covers.
                        withContext(Dispatchers.IO) { repo.saveLastSeen(session, session.snapshot.without(stillListed)) }
                        refreshKnownKobos()
                        val result = repo.afterConnect(session)
                        _state.update {
                            it.copy(
                                afterConnect = result,
                                afterConnectRunning = false,
                                backups = repo.backups.list(),
                                message = when {
                                    result.backupError != null -> tr("The database backup failed: {0}", result.backupError)
                                    result.integrity != "ok" -> tr("The Kobo's database failed its health check. The log has details.")
                                    result.backup != null -> tr("Backed up your Kobo's database.")
                                    else -> it.message
                                },
                            )
                        }
                        keepCovers(session)
                        // Collections and details (only on a database that's backed up and healthy: the sync
                        // checks). Sends waiting for their collections to be saved are let go either way.
                        syncWithKobo()
                        synced = true
                        readBookTags(session)
                    } finally {
                        if (!synced) {
                            _state.update { it.copy(afterConnectRunning = false) }
                            releaseSyncWaiters()
                        }
                    }
                }
            } catch (e: KoboNotFoundException) {
                AppLog.w("Kobo", "Connect failed: ${e.message}")
                // A wrong folder was picked: don't keep a permission we have no use for.
                if (justPicked) repo.releasePermission(treeUri)
                fail(e.message ?: tr("That drive doesn't look like a Kobo."), null)
            } catch (e: FileNotFoundException) {
                AppLog.w("Kobo", "Connect failed: drive not reachable (${e.message})")
                if (automatic && previous is Connection.Connected) {
                    _state.update { it.copy(connection = previous.copy(unplugged = true)) }
                } else {
                    fail(tr("The Kobo was disconnected while it was being read. Plug it back in and tap Connect on the Kobo."), null)
                }
            } catch (e: SecurityException) {
                AppLog.e("Kobo", "Connect failed: permission", e)
                fail(tr("Android no longer allows access to this drive. Tap “Choose drive” to give access again."), null)
            } catch (e: Exception) {
                AppLog.e("Kobo", "Connect failed", e)
                fail(tr("Something went wrong reading the Kobo: {0}: {1}. The log has details.", e.javaClass.simpleName, e.message), null)
            }
        }
    }

    private var coversJob: Job? = null

    /** Copies every book's small cover to the tablet, so they show while the Kobo is unplugged. */
    private fun keepCovers(session: KoboSession) {
        coversJob?.cancel()
        coversJob = viewModelScope.launch {
            val ids = session.snapshot.books.map { it.imageId }
            val copied = session.covers.keepThumbnails(ids) {
                (_state.value.connection as? Connection.Connected)?.let { c -> c.session === session && !c.unplugged } == true
            }
            if (copied > 0) AppLog.i("Covers", "Kept $copied covers on this device for when the Kobo is unplugged.")
        }
    }

    private var tagsJob: Job? = null

    /**
     * Reads the tags of the Kobo's books that aren't in the library from their files, in the background.
     * Only books not read before (or changed since) are opened, so after the first time this is quick.
     */
    private fun readBookTags(session: KoboSession) {
        tagsJob?.cancel()
        tagsJob = viewModelScope.launch {
            val stillConnected = {
                (_state.value.connection as? Connection.Connected)?.let { c -> !c.unplugged && c.session.tree === session.tree } == true
            }
            val libraryPaths = library.books.value.mapNotNull { it.koboPath?.lowercase() }.toSet()
            val books = session.snapshot.books.filter { b -> b.relativePath?.lowercase() !in libraryPaths }
            try {
                val result = KoboTagReader.read(session, books, _state.value.koboTags) { done, total, found ->
                    if (!stillConnected()) throw kotlinx.coroutines.CancellationException(tr("The Kobo was disconnected"))
                    _state.update { it.copy(readingTags = (done to total).takeIf { done < total }, koboTags = HashMap(found)) }
                    if (done % 200 == 0) repo.bookTags.save(found)
                }
                // Books in the library use the library's tags; keep what's known about them anyway.
                val merged = _state.value.koboTags.filterKeys { it in libraryPaths } + result
                repo.bookTags.save(merged)
                _state.update { it.copy(koboTags = merged, readingTags = null) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                repo.bookTags.save(_state.value.koboTags)
                _state.update { it.copy(readingTags = null) }
                throw e
            } catch (e: Exception) {
                AppLog.w("Kobo", "Reading the tags of the Kobo's books stopped", e)
                _state.update { it.copy(readingTags = null) }
            }
        }
    }

    /**
     * Brings the Kobo's collections and book details in line with the library, and collection changes
     * made on the Kobo into the library. Writes the Kobo's database only when there's something to change,
     * and never one that wasn't backed up or failed its health check.
     */
    fun syncWithKobo() {
        val waiting = synchronized(syncWaiters) { syncWaiters.toList().also { syncWaiters.clear() } }
        val c = _state.value.connection as? Connection.Connected
        if (c == null || c.unplugged) {
            waiting.forEach { it.complete(Unit) }
            return
        }
        if (_state.value.afterConnectRunning) {
            // Nothing is saved until the database just read is backed up and checked. The sync after
            // that check takes these over, so books sent straight after plugging in aren't "Sent" until
            // their collections are saved.
            synchronized(syncWaiters) { syncWaiters.addAll(waiting) }
            return
        }
        viewModelScope.launch {
            // Whatever waits (a send saying "Sent") can go on once the Kobo has its changes.
            val release = { waiting.forEach { it.complete(Unit) } }
            try {
                sync(onKoboDone = release)
            } finally {
                release()
            }
        }
    }

    private fun releaseSyncWaiters() {
        synchronized(syncWaiters) { syncWaiters.toList().also { syncWaiters.clear() } }.forEach { it.complete(Unit) }
    }

    /** The collections the Kobo was last said not to have, and the connection that was in. */
    private var missingTold: Pair<Long, List<String>>? = null

    private suspend fun sync(onKoboDone: () -> Unit = {}) {
        syncLock.withLock {
            val conn = _state.value.connection as? Connection.Connected ?: return@withLock
            if (conn.unplugged) return@withLock
            // With KoLib's files out of reach (the SD card out), its books aren't all there: nothing's taken for gone.
            if (dev.kolib.app.storage.FilePlaces.away) return@withLock
            val checked = _state.value.afterConnect
            if (checked == null || checked.integrity != "ok" || checked.backupError != null) return@withLock
            val session = conn.session
            _state.update { it.copy(syncing = true) }
            try {
                // "Don't eject" lasts only while the Kobo is being read or written; what's left is done on the tablet.
                val outcome = syncRunner.run(session) {
                    _state.update { it.copy(syncing = false) }
                    onKoboDone()
                }
                if (outcome.session !== session) {
                    _state.update { s ->
                        val now = s.connection as? Connection.Connected
                        if (now?.session === session) s.copy(connection = now.copy(session = outcome.session)) else s
                    }
                    withContext(Dispatchers.IO) {
                        repo.saveLastSeen(outcome.session, outcome.session.snapshot.without(_state.value.removedIds))
                    }
                    runCatching { library.rememberKoboCollections(outcome.session.snapshot.collections.map { it.name }) }
                }
                // Collections the Kobo doesn't have are told of once a connection, not after every change.
                val mention = outcome.missingCollections.isNotEmpty() && missingTold != session.connectedAtMillis to outcome.missingCollections
                if (outcome.missingCollections.isNotEmpty()) missingTold = session.connectedAtMillis to outcome.missingCollections
                outcome.describe(mentionMissing = mention)?.let { msg -> _state.update { it.copy(message = msg) } }
                // Books waiting to have their reading synced, now the Kobo may have them.
                val waiting = readingQueue.all()
                if (waiting.isNotEmpty()) {
                    val current = (_state.value.connection as? Connection.Connected)?.session ?: outcome.session
                    syncReadingLocked(current, waiting, quietIfWaiting = true)
                }
            } catch (e: KoboDatabaseChangedException) {
                AppLog.w("Sync", e.message ?: "The Kobo's database changed")
                _state.update { it.copy(message = e.message) }
            } catch (e: Exception) {
                AppLog.e("Sync", "Updating the Kobo's database failed", e)
                val why = (e.message ?: e.javaClass.simpleName).trimEnd('.')
                _state.update { it.copy(message = tr("Couldn't update the Kobo's collections and details: {0}. No changes were made to the Kobo.", why)) }
            } finally {
                _state.update { it.copy(syncing = false) }
            }
        }
    }

    /**
     * Syncs the reading of these library books with the Kobo: where they're up to (wherever they were read last), and
     * their bookmarks, highlights and notes both ways. Books the Kobo hasn't got yet, or all of them while it isn't
     * connected, wait for when it is.
     */
    fun syncReading(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val c = _state.value.connection as? Connection.Connected
        val checked = _state.value.afterConnect
        if (c == null || c.unplugged) {
            readingQueue.add(ids)
            _state.update { it.copy(message = if (ids.size == 1) tr("It syncs with the Kobo next time the Kobo is connected.") else tr("They sync with the Kobo next time the Kobo is connected.")) }
            return
        }
        if (_state.value.afterConnectRunning || checked == null) {
            // Once the database just read is backed up and checked: the sync after that check does these.
            readingQueue.add(ids)
            return
        }
        viewModelScope.launch {
            syncLock.withLock {
                val now = _state.value.connection as? Connection.Connected ?: return@withLock
                if (now.unplugged) return@withLock
                syncReadingLocked(now.session, ids.toSet(), quietIfWaiting = false)
            }
        }
    }

    /** Syncs these books' reading with the Kobo once it has them (after they're sent, say), without saying anything now. */
    fun queueReadingSync(ids: Collection<String>) = readingQueue.add(ids)

    /** The work of [syncReading], with the sync lock held. */
    private suspend fun syncReadingLocked(session: KoboSession, ids: Set<String>, quietIfWaiting: Boolean) {
        val checked = _state.value.afterConnect
        if (checked == null || checked.integrity != "ok" || checked.backupError != null) {
            readingQueue.add(ids)
            return
        }
        _state.update { it.copy(syncing = true) }
        try {
            val outcome = readingRunner.run(session, ids, dev.kolib.app.kobo.SyncChoices.load(getApplication())) { _state.update { it.copy(syncing = false) } }
            readingQueue.remove(ids - outcome.waiting)
            readingQueue.add(outcome.waiting)
            if (outcome.session !== session) {
                _state.update { s ->
                    val now = s.connection as? Connection.Connected
                    if (now?.session === session) s.copy(connection = now.copy(session = outcome.session)) else s
                }
                withContext(Dispatchers.IO) { repo.saveLastSeen(outcome.session, outcome.session.snapshot.without(_state.value.removedIds)) }
            }
            // Books still waiting for the Kobo to take them in are only told of when asked for.
            val quiet = quietIfWaiting && outcome.synced.isEmpty() && outcome.failed == 0
            if (!quiet) outcome.describe().takeIf { it.isNotBlank() }?.let { msg -> _state.update { it.copy(message = msg) } }
        } catch (e: KoboDatabaseChangedException) {
            AppLog.w("Kobo sync", e.message ?: "The Kobo's database changed")
            _state.update { it.copy(message = e.message) }
        } catch (e: Exception) {
            AppLog.e("Kobo sync", "Syncing reading with the Kobo failed", e)
            val why = (e.message ?: e.javaClass.simpleName).trimEnd('.')
            _state.update { it.copy(message = tr("Couldn't sync reading with the Kobo: {0}. No changes were made to the Kobo or KoLib.", why)) }
        } finally {
            _state.update { it.copy(syncing = false) }
        }
    }

    private fun saveRemoved(ids: Set<String>) {
        removedPrefs.edit().putStringSet("ids", ids).apply()
    }

    /** Deletes sideloaded books from the Kobo (their files and cached covers). */
    fun deleteFromKobo(books: List<KoboBook>) {
        val c = _state.value.connection as? Connection.Connected ?: return
        if (c.unplugged) return
        viewModelScope.launch {
            _state.update { it.copy(busyMessage = tr("Deleting from the Kobo…")) }
            val deleted = sender.delete(c.session, books)
            val ids = _state.value.removedIds + deleted.map { it.contentId }
            saveRemoved(ids)
            val failed = books.count { it.isSideloaded } - deleted.size
            _state.update {
                it.copy(
                    busyMessage = null,
                    removedIds = ids,
                    message = buildString {
                        append(if (deleted.size == 1) tr("Deleted “{0}” from the Kobo.", deleted[0].title) else tr("Deleted {0} books from the Kobo.", deleted.size))
                        if (failed > 0) append(tr(" {0} couldn't be deleted. The log has the details.", failed))
                        if (deleted.isNotEmpty()) append(tr(" Eject the Kobo so it can update its library."))
                    },
                )
            }
            library.forgetKoboPaths(deleted.mapNotNull { it.relativePath })
            withContext(Dispatchers.IO) { repo.saveLastSeen(c.session, c.session.snapshot.without(ids)) }
        }
    }

    private fun fail(message: String, candidate: VolumeCandidate?) {
        val best = candidate ?: runCatching { repo.removableVolumes().firstOrNull { !it.isLikelySdCard } }.getOrNull()
        _state.update { it.copy(connection = Connection.Failed(message, best)) }
    }

    /** Reads again which Kobos there are saved copies of. */
    private fun refreshKnownKobos() {
        viewModelScope.launch {
            val known = withContext(Dispatchers.IO) { repo.lastSeen.known() }
            _state.update { it.copy(knownKobos = known) }
        }
    }

    /**
     * Shows the saved copy of another Kobo the app has been connected to: its books and collections as they
     * were when it was last plugged in. Not while a Kobo is plugged in: that one is the one shown.
     */
    fun showKobo(key: String) {
        val c = _state.value.connection
        if (c is Connection.Connected && !c.unplugged) return
        viewModelScope.launch {
            val seen = withContext(Dispatchers.IO) {
                repo.lastSeen.selected = key
                repo.loadLastSeen(key)
            } ?: return@launch
            _state.update { s ->
                val now = s.connection
                s.copy(lastSeen = seen, connection = if (now is Connection.Connected && now.unplugged) Connection.Waiting() else now)
            }
        }
    }

    /** Forgets the saved copy of a Kobo that isn't the one shown (one given away, say). The Kobo itself isn't touched. */
    fun forgetSavedKobo(key: String) {
        viewModelScope.launch {
            val known = withContext(Dispatchers.IO) {
                repo.lastSeen.forget(key)
                repo.lastSeen.known()
            }
            _state.update { it.copy(knownKobos = known) }
        }
    }

    fun forgetKobo() {
        repo.forgetKobo()
        autoTried.clear()
        _state.update { it.copy(connection = Connection.Waiting(), writeCheck = null) }
        refresh(auto = false)
    }

    fun runWriteCheck() {
        val session = (_state.value.connection as? Connection.Connected)?.session ?: return
        if (_state.value.writeCheckRunning) return
        viewModelScope.launch {
            _state.update { it.copy(writeCheckRunning = true, writeCheck = null) }
            val result = repo.writeCheck(session)
            _state.update { it.copy(writeCheckRunning = false, writeCheck = result, message = result.message) }
        }
    }

    fun backupNow() {
        val session = (_state.value.connection as? Connection.Connected)?.session ?: return
        viewModelScope.launch {
            _state.update { it.copy(busyMessage = tr("Backing up…")) }
            val msg = try {
                val b = repo.backupNow(session)
                if (b != null) tr("Backed up the Kobo's database.") else tr("Nothing has changed since the last backup.")
            } catch (e: Exception) {
                AppLog.e("Backup", "Backup failed", e)
                tr("Backup failed: {0}", e.message)
            }
            _state.update { it.copy(busyMessage = null, message = msg, backups = repo.backups.list()) }
        }
    }

    fun exportBackup(backup: DatabaseBackup) {
        viewModelScope.launch {
            val msg = try {
                val where = withContext(Dispatchers.IO) { repo.backups.exportToDownloads(backup) }
                AppLog.i("Backup", "Exported ${backup.file.name} to $where.")
                tr("Saved to {0}.", where)
            } catch (e: Exception) {
                AppLog.e("Backup", "Export failed", e)
                tr("Couldn't save to Downloads: {0}", e.message)
            }
            _state.update { it.copy(message = msg) }
        }
    }

    fun deleteBackup(backup: DatabaseBackup) {
        repo.backups.delete(backup)
        AppLog.i("Backup", "Deleted backup ${backup.file.name}.")
        _state.update { it.copy(backups = repo.backups.list(), message = tr("Backup deleted.")) }
    }

    fun refreshBackups() = _state.update { it.copy(backups = repo.backups.list()) }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    /**
     * Follows a Kobo plugged in over USB. It appears once Connect is tapped on it, and its drive a few seconds
     * later, once Android has checked it: until then, KoLib says it's opening, so it isn't unplugged in the
     * belief that nothing is happening. A drive that goes while the Kobo stays plugged in was unmounted, and
     * then it's safe to unplug.
     */
    private fun followUsbKobo(driveOpen: Boolean): UsbKobo {
        val now = SystemClock.elapsedRealtime()
        val usb = usbKobo.update(repo.attachedKoboUsbName(), driveOpen, now)
        val before = _state.value.usbKobo
        if (usb == before) return usb
        _state.update { it.copy(usbKobo = usb) }
        when {
            usb == UsbKobo.OPENING -> AppLog.i("Kobo", "A Kobo was plugged in. Waiting for Android to open its drive.")
            usb == UsbKobo.SLOW -> AppLog.w("Kobo", "The Kobo has been plugged in for ${usbKobo.patienceMs / 1000} s, and Android hasn't opened its drive.")
            before == UsbKobo.OPENING || before == UsbKobo.SLOW -> if (usb == UsbKobo.NONE && driveOpen) {
                AppLog.i("Kobo", "Android opened the Kobo's drive ${"%.1f".format((now - usbKobo.since) / 1000.0)} s after it was plugged in.")
            }
        }
        unmountedNews?.cancel()
        if (usb == UsbKobo.UNMOUNTED) unmountedNews = viewModelScope.launch {
            // Pulling the cable out can take the drive away a moment before the Kobo: make sure it's still there.
            delay(1500)
            if (_state.value.usbKobo == UsbKobo.UNMOUNTED && repo.attachedKoboUsbName() == usbKobo.name) {
                AppLog.i("Kobo", "The Kobo's drive was unmounted, and the Kobo is still plugged in.")
                _state.update { it.copy(message = tr("The Kobo is unmounted. It's safe to unplug it now.")) }
            }
        }
        return usb
    }

    override fun onCleared() {
        val app = getApplication<Application>()
        runCatching { app.unregisterReceiver(usbReceiver) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            (volumeCallback as? StorageManager.StorageVolumeCallback)?.let {
                runCatching { app.getSystemService(StorageManager::class.java).unregisterStorageVolumeCallback(it) }
            }
        }
        super.onCleared()
    }
}
