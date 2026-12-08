package dev.kolib.app.link

import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

/** What the app does with what another device sends, and finds to send it. */
interface LinkHost {
    /** Text sent from [from]: it goes on the clipboard. */
    fun receiveText(text: String, from: String)

    /** A file sent from [from], written by [write] where files are kept; gives where that is, to say. */
    suspend fun receiveFile(name: String, type: String?, size: Long, from: String, write: suspend (OutputStream) -> Unit): String

    /** A library book's record, reading data and files, to send; null if it's gone. */
    suspend fun outgoingBook(id: String): OutgoingBook?

    /**
     * Another device offers a book ([record], and [reading], where it was left and its bookmarks and highlights):
     * [BookWanted.FILES] to have its files sent (it's new here, or its file is a later version of this one's).
     * Otherwise it's here already: details changed there later than here are taken from the record now
     * ([BookWanted.DETAILS]; [BookWanted.NOTHING] if there were none), and its reading data put together with this device's.
     */
    suspend fun wantBook(record: JSONObject, reading: JSONObject): BookWanted

    /** Takes in a book whose files came into [files]; its reading data is put together with this device's. */
    suspend fun receiveBook(record: JSONObject, reading: JSONObject, files: File): BookReceived

    /** Where every library book was left reading here (an empty place for one that wasn't). */
    suspend fun places(): List<BookPlace>

    /** When each library book here was last changed, by its id: its file (details, text or cover), and anything to sync. */
    suspend fun versions(): Map<String, BookVersion>

    /** Puts books (by this device's ids) at places put together with another device's. */
    suspend fun applyPlaces(places: List<BookPlace>)

    /** The reading stats of this device ([me], called [name]) and what it has of the user's other devices'. */
    suspend fun sharedReading(me: String, name: String): JSONObject = JSONObject()

    /** Takes the reading stats another device shared (as [sharedReading] makes them): true if any were later. */
    suspend fun takeReading(shared: JSONObject, me: String): Boolean = false

    /** What's kept here of each Kobo: its key, when the copy was made ("at"), and the covers kept with it. */
    suspend fun koboCopies(): JSONArray = JSONArray()

    /** The copy kept of Kobo [key], to send: none without the covers in [theirCovers]. Null if there isn't one. */
    suspend fun koboCopy(key: String, theirCovers: Set<String>): OutgoingRecord? = null

    /** Takes a Kobo's copy from another device: [head] says which, and its files came into [files]. */
    suspend fun takeKoboCopy(head: JSONObject, files: File) {}

    /** The sections copied in the text editor here, and those deleted (KoLib 3.6.2 on): see CopiedSections.summary. */
    suspend fun copiedSections(): JSONObject? = null

    /** Deletes the copied sections deleted on the other device ([gone]: by id, with when). */
    suspend fun forgetCopied(gone: Map<String, Long>) {}

    /** A copied section, to send the other device. */
    suspend fun copiedSection(id: String): OutgoingRecord? = null

    /** A copied section the other device sent: [head] says which, and its files are in [files]. */
    suspend fun takeCopied(head: JSONObject, files: File) {}

    /** A folder for what's coming in, before it's taken in. */
    fun scratch(): File

    /** Room left for books, in bytes. */
    fun freeSpace(): Long
}

/**
 * When a book was last changed: [file], its file (its details, text or cover, which go in it); [any], it or its details
 * (its file, or details kept beside it, like its collections); [kobo], when its device last learnt where it is on the
 * Kobo (0 if never).
 */
data class BookVersion(val file: Long, val any: Long, val kobo: Long = 0)

/** What's done with a book another device offers (see [LinkHost.wantBook]). */
enum class BookWanted { FILES, DETAILS, NOTHING }

/** When each book was last changed, as two devices tell each other, and which of them has the later of each. */
internal object BookVersions {
    fun toJson(v: Map<String, BookVersion>): JSONArray =
        JSONArray().apply { v.forEach { (id, at) -> put(JSONObject().put("id", id).put("at", at.file).put("any", at.any).put("ko", at.kobo)) } }

    fun from(a: JSONArray?): Map<String, BookVersion> =
        (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }.filter { it.optString("id").isNotEmpty() }.associate {
            val file = it.optLong("at")
            it.getString("id") to BookVersion(file, maxOf(file, it.optLong("any")), it.optLong("ko"))
        }

    fun strings(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optString(it).takeIf { s -> s.isNotEmpty() } }

    /**
     * Of the books both have (the same id), those to take in from the other device (its file, or something else about
     * it, changed later there) and those to send it (changed later here). A book can be both: its text edited on one,
     * say, and its collections later on the other; each then takes what's later. One changed at the same time on both
     * is the same on both, and stays.
     */
    fun newer(mine: Map<String, BookVersion>, theirs: Map<String, BookVersion>): Pair<List<String>, List<String>> {
        val take = ArrayList<String>()
        val give = ArrayList<String>()
        for ((id, there) in theirs) {
            val here = mine[id] ?: continue
            if (there.file > here.file || there.any > here.any || there.kobo > here.kobo) take += id
            if (here.file > there.file || here.any > there.any || here.kobo > there.kobo) give += id
        }
        return take to give
    }
}

/** Something other than a book to send another device (a Kobo's copy): [head], and its files, each with its name. */
class OutgoingRecord(val head: JSONObject, val files: List<Pair<String, ByteArray>>)

/** The Kobo copies two devices have: by key, when each was made and the covers with it. */
internal object KoboCopies {
    data class Copy(val at: Long, val covers: Set<String>)

    fun from(a: JSONArray?): Map<String, Copy> =
        (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }.filter { it.optString("key").isNotEmpty() }.associate { o ->
            o.getString("key") to Copy(o.optLong("at"), BookVersions.strings(o.optJSONArray("covers")).toSet())
        }

    /** The keys of the copies made later on the other device (to take) and later on this one (to send). */
    fun newer(mine: Map<String, Copy>, theirs: Map<String, Copy>): Pair<List<String>, List<String>> {
        val take = theirs.filter { (k, c) -> c.at > (mine[k]?.at ?: 0L) }.keys.toList()
        val give = mine.filter { (k, c) -> c.at > (theirs[k]?.at ?: 0L) }.keys.toList()
        return take to give
    }
}

/**
 * The sections copied in the text editor on two devices: each keeps what it has (by id, with when it was copied) and what's
 * been deleted (by id, with when). One deleted on either goes from both; one either has that the other hasn't, it's sent.
 */
internal object CopiedSync {
    class Summary(val have: Map<String, Long>, val gone: Map<String, Long>)

    private fun map(a: JSONArray?): Map<String, Long> =
        (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }.filter { it.optString("id").isNotEmpty() }.associate { it.getString("id") to it.optLong("at") }

    fun from(o: JSONObject?): Summary = Summary(map(o?.optJSONArray("have")), map(o?.optJSONArray("gone")))

    /** Of the other device's, those to take (not here, nor deleted here); of these, those to send (not there, nor deleted there). */
    fun newer(mine: Summary, theirs: Summary): Pair<List<String>, List<String>> {
        val take = theirs.have.keys.filter { it !in mine.have && it !in mine.gone && it !in theirs.gone }
        val give = mine.have.keys.filter { it !in theirs.have && it !in theirs.gone && it !in mine.gone }
        return take to give
    }
}

/** A book to send: what it's called, its library record, where it was left reading, and its files (sent as [names]). */
class OutgoingBook(val title: String, val record: JSONObject, val reading: JSONObject, val files: List<File>, val names: List<String> = files.map { it.name })

/** How a book sent from another device was taken in. */
enum class BookReceived { ADDED, UPDATED, ALREADY_THERE, FAILED }

/** A file to send. */
class OutgoingFile(val name: String, val type: String?, val size: Long, val open: () -> InputStream)

/**
 * Where a book was left reading on a device (see [ReadingData.placeOf]), with its id there, and its title and first
 * author to find it by on another device that added it separately.
 */
data class BookPlace(val id: String, val title: String, val author: String?, val state: JSONObject) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).putOpt("author", author).put("state", state)

    companion object {
        fun from(o: JSONObject): BookPlace? = runCatching {
            BookPlace(o.getString("id"), o.optString("title"), o.optString("author").takeIf { it.isNotBlank() }, o.optJSONObject("state") ?: JSONObject())
        }.getOrNull()

        private fun key(p: BookPlace) = p.title.trim().lowercase().replace(Regex("\\s+"), " ") + "\u0000" + p.author.orEmpty().trim().lowercase()

        /**
         * Puts two devices' places together, book by book (the same book by id, as sent from one to the other, or else
         * by title and author when only one book on each side has them): which of [mine] change (as this device's
         * books), and which of [theirs] (as theirs).
         */
        fun sync(mine: List<BookPlace>, theirs: List<BookPlace>): Pair<List<BookPlace>, List<BookPlace>> {
            val forMe = ArrayList<BookPlace>()
            val forThem = ArrayList<BookPlace>()
            for ((m, t) in pairs(mine, theirs)) {
                val merged = ReadingData.mergePlace(m.state, t.state)
                if (!ReadingData.samePlace(merged, m.state)) forMe += m.copy(state = merged)
                if (!ReadingData.samePlace(merged, t.state)) forThem += t.copy(state = merged)
            }
            return forMe to forThem
        }

        /** The ids of [theirs] that are books here too, as [sync] goes by them. */
        fun matched(mine: List<BookPlace>, theirs: List<BookPlace>): Set<String> = pairs(mine, theirs).map { it.second.id }.toSet()

        private fun pairs(mine: List<BookPlace>, theirs: List<BookPlace>): List<Pair<BookPlace, BookPlace>> {
            val byId = mine.associateBy { it.id }
            val myNames = mine.groupBy(::key).filterValues { it.size == 1 }.mapValues { it.value.single() }
            val theirNames = theirs.groupingBy(::key).eachCount()
            val pairs = ArrayList<Pair<BookPlace, BookPlace>>()
            val taken = HashSet<String>()
            val left = ArrayList<BookPlace>()
            for (t in theirs) {
                val m = byId[t.id]
                if (m != null && taken.add(m.id)) pairs += m to t else left += t
            }
            for (t in left) {
                val k = key(t)
                val m = myNames[k]?.takeIf { theirNames[k] == 1 } ?: continue
                if (taken.add(m.id)) pairs += m to t
            }
            return pairs
        }
    }
}

/**
 * Something being sent or received now, for its progress bar: [what] is the [item]th of [items] (books, or files) going
 * together, [done] bytes of its [total] so far.
 */
data class Transfer(
    val key: Long,
    val device: String,
    val what: String,
    val outgoing: Boolean,
    val done: Long,
    val total: Long,
    val item: Int = 1,
    val items: Int = 1,
) {
    /** How far through all of them, 0 to 1. */
    val fraction: Float get() = (((item - 1) + if (total > 0) done.toFloat() / total else 0f) / items.coerceAtLeast(1)).coerceIn(0f, 1f)

    val percent: Int get() = (fraction * 100).toInt()
}

/**
 * Pairing with [name], as it stands: [incoming] when the other device asked. [code] is shown on both, once they're
 * connected; [confirmed] once this side has said yes; [failed] says why it didn't work.
 */
data class Pairing(val name: String, val code: String?, val incoming: Boolean, val confirmed: Boolean = false, val failed: String? = null)

/**
 * KoLib on one device talking to KoLib on the others: finding them on the network, pairing, sending books (with their
 * details, covers, collections, places, bookmarks and highlights), files and text between them, and syncing the books
 * both have: where they were left, and the later version of each (its details, text and cover, and what's kept to go
 * back to). Every connection is encrypted, and a device that isn't paired can do nothing but ask to pair.
 */
class LinkManager(
    private val store: LinkStore,
    private val host: LinkHost,
    /** This device's name, as the system has it now. */
    private val deviceName: () -> String,
    private val scope: CoroutineScope,
    /** The port connections come in on: the usual one, or (tests) 0 for any free one. */
    private val port: Int = PORT,
    /** Whether to find devices on the network by itself (tests connect by address instead). */
    private val discover: Boolean = true,
    private val discoveryPort: Int = LinkDiscovery.PORT,
    /** Told when it starts and stops listening (to let the Wi-Fi hand it what's sent to everyone meanwhile). */
    private val onRunning: (Boolean) -> Unit = {},
    /** This device's battery, in percent: told to the others (null where it can't be told). */
    private val battery: () -> Int? = { null },
) {
    val identity: LinkIdentity get() = store.identity(deviceName())
    val paired: StateFlow<List<PairedDevice>> get() = store.devices
    val settings: StateFlow<LinkSettings> get() = store.settings

    /** A device heard on the network lately, or reached by its address. */
    data class Nearby(val id: String, val name: String, val address: String, val port: Int, val at: Long, val battery: Int? = null)

    private val _nearby = MutableStateFlow<List<Nearby>>(emptyList())
    /** KoLib on the other devices on this network, heard in the last few seconds (paired or not). */
    val nearby: StateFlow<List<Nearby>> = _nearby.asStateFlow()

    private val _transfers = MutableStateFlow<List<Transfer>>(emptyList())
    val transfers: StateFlow<List<Transfer>> = _transfers.asStateFlow()

    private val _pairing = MutableStateFlow<Pairing?>(null)
    val pairing: StateFlow<Pairing?> = _pairing.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 32)
    /** What to tell the person: what came in, what went, what didn't work. */
    val messages: SharedFlow<String> = _messages

    private val _port = MutableStateFlow(0)
    /** The port this device takes connections on, while it does (0 when it doesn't). */
    val listeningPort: StateFlow<Int> = _port.asStateFlow()

    private val _looking = MutableStateFlow(false)
    /** Looking for KoLib at every address on this device's local networks ([lookAround]). */
    val looking: StateFlow<Boolean> = _looking.asStateFlow()

    private var server: ServerSocket? = null
    private var serverJob: Job? = null
    private var expiry: Job? = null
    private var checking: Job? = null
    private var presence: Job? = null
    private var users = 0
    /** Of the [users], those that want other devices looked for too (not only connections taken). */
    private var lookers = 0
    private val discovery = LinkDiscovery(
        announcement = { if (_port.value > 0) identity.let { LinkDiscovery.announcement(it.id, it.name, _port.value, battery()) } else null },
        onHeard = ::heard,
        port = discoveryPort,
    )
    private val transferKeys = AtomicLong()
    @Volatile private var answer: CompletableDeferred<Boolean>? = null

    // ---- running ------------------------------------------------------------------------------------------

    /**
     * Takes connections while anything (a screen, the service) wants it to, and with [look], looks for other devices
     * too (and says where this one is); [stop] with the same [look] when done. Not looking, paired devices that look
     * can still reach this one where they last found it.
     */
    @Synchronized
    fun start(look: Boolean = true) {
        users++
        if (look) lookers++
        if (users == 1) {
            startServer()
            expiry = scope.launch {
                while (isActive) {
                    delay(2_000)
                    val now = System.currentTimeMillis()
                    _nearby.update { list -> list.filter { it.at >= now - FORGET_AFTER } }
                }
            }
            // Paired devices are said hello to now and then, so whether each is here (and its battery) stays known
            // with nothing looking: for the notification, and the Devices screen.
            presence = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    keepInTouch()
                    delay(PRESENCE_EVERY)
                }
            }
        }
        if (look && lookers == 1 && discover) startLooking()
    }

    /** Says where this device is to the others, hears theirs, and looks for paired ones where they were last. */
    private fun startLooking() {
        onRunning(true)
        discovery.start(scope)
        checking = scope.launch(Dispatchers.IO) {
            // Paired devices are looked for where they were last, every so often: on a network that passes on
            // nobody's announcements (a phone's hotspot, often), that's how they're found. One not there is looked
            // for everywhere on this device's networks, once.
            delay(3_000)
            var lookedAround = false
            while (isActive) {
                val missing = checkPaired()
                if (missing && !lookedAround) {
                    lookedAround = true
                    lookAround()
                }
                delay(15_000)
            }
        }
    }

    @Synchronized
    fun stop(look: Boolean = true) {
        if (users == 0) return
        users--
        if (look && lookers > 0) {
            lookers--
            if (lookers == 0 && discover) {
                discovery.stop()
                onRunning(false)
                checking?.cancel()
            }
        }
        if (users > 0) return
        expiry?.cancel()
        presence?.cancel()
        serverJob?.cancel()
        runCatching { server?.close() }
        server = null
        _port.value = 0
        _nearby.value = emptyList()
    }

    private fun startServer() {
        val s = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) } }.getOrNull()
            ?: runCatching { ServerSocket(0) }.getOrNull()
            ?: return AppLog.w("Link", "Couldn't take connections")
        server = s
        _port.value = s.localPort
        serverJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val socket = try {
                    s.accept()
                } catch (e: SocketException) {
                    break
                } catch (e: Exception) {
                    continue
                }
                // Not stopped with the server: what's being taken in carries on (the service keeps KoLib running for it).
                scope.launch(Dispatchers.IO) { serve(socket) }
            }
        }
    }

    /** Whether a device has been heard on the network lately (or reached by its address). */
    fun isHere(id: String): Boolean = _nearby.value.any { it.id == id }

    private val repliedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun heard(h: LinkDiscovery.Heard) {
        if (h.id == identity.id) return
        val now = System.currentTimeMillis()
        found(h.id, h.name, h.address, h.port, now, h.battery)
        // It may not hear what this device sends to everyone (a phone's hotspot often keeps that from the devices
        // on it), so it's told directly too, every few seconds while it's heard: both then see each other.
        if (discover && now - (repliedAt[h.id] ?: 0L) >= 4_000) {
            repliedAt[h.id] = now
            discovery.announceTo(h.address)
        }
    }

    /**
     * A device is here, at [address]: it's kept in the list until [until] (or it's heard again). Returns whether it's
     * newly found. A paired device newly found is synced with (by one of the two).
     */
    private fun found(id: String, name: String, address: String, port: Int, until: Long, battery: Int? = null): Boolean {
        val me = identity.id
        if (id == me) return false
        val wasHere = _nearby.value.any { it.id == id }
        _nearby.update { list ->
            val old = list.firstOrNull { it.id == id }
            list.filter { it.id != id } + Nearby(id, name, address, port, maxOf(until, old?.at ?: 0), battery ?: old?.battery)
        }
        val paired = store.device(id) ?: return !wasHere
        store.seen(id, name, address, port)
        if (!wasHere && me < id && store.settings.value.keepPlacesInStep) {
            scope.launch(Dispatchers.IO) {
                try {
                    sync(paired, quiet = true)
                } catch (e: Exception) {
                    AppLog.w("Link", "Couldn't sync with ${paired.name}", e)
                }
            }
        }
        return !wasHere
    }

    /** Says hello to each paired device where it was last: found, it's here a while longer, with its battery. */
    private suspend fun keepInTouch() {
        for (d in store.devices.value) {
            val address = d.address ?: continue
            runCatching { reach("$address:${d.port ?: PORT}", quick = true, keepFor = PRESENCE_GRACE) }
        }
    }

    /** Looks for each paired device not found lately where it was last. Returns whether any is still missing. */
    private suspend fun checkPaired(): Boolean {
        var missing = false
        for (d in store.devices.value) {
            if (isHere(d.id)) continue
            val address = d.address
            val found = address != null && reach("$address:${d.port ?: PORT}", quick = true, keepFor = CHECKED_GRACE) != null
            if (!found) missing = true
        }
        return missing
    }

    /**
     * Looks for KoLib at every address on this device's local networks (on a phone's hotspot, say, where devices don't
     * hear each other's announcements). Returns how many devices were found.
     */
    suspend fun lookAround(targets: List<String>? = null): Int = withContext(Dispatchers.IO) {
        if (!_looking.compareAndSet(false, true)) return@withContext 0
        try {
            val targets = targets ?: LinkDiscovery.neighbours()
            val gate = kotlinx.coroutines.sync.Semaphore(32)
            val count = java.util.concurrent.atomic.AtomicInteger()
            kotlinx.coroutines.coroutineScope {
                for (t in targets) launch {
                    gate.acquire()
                    try {
                        if (reach(t, quick = true, keepFor = CHECKED_GRACE) != null) count.incrementAndGet()
                    } finally {
                        gate.release()
                    }
                }
            }
            if (targets.isNotEmpty()) AppLog.i("Link", "Looked for KoLib at ${targets.size} addresses; found ${count.get()}.")
            count.get()
        } finally {
            _looking.value = false
        }
    }

    // ---- connecting ---------------------------------------------------------------------------------------

    /** What's asked of another device, with where this one takes connections, so it can reach back. */
    private fun request(op: String) = JSONObject().put("op", op).put("port", _port.value).putOpt("battery", battery())

    private fun open(address: String, port: Int, pairing: Boolean, connectTimeout: Int = 5_000): LinkSession {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(address, port), connectTimeout)
            socket.soTimeout = 15_000
            return LinkHandshake.client(socket, identity, pairing)
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    /** A connection to the paired [device], where it was last found; checked that it's really that one. */
    private fun connect(device: PairedDevice): LinkSession {
        val near = _nearby.value.firstOrNull { it.id == device.id }
        val address = near?.address ?: device.address ?: throw LinkException(tr("{0} isn't on this network. Open KoLib on it.", device.name))
        val port = near?.port ?: device.port ?: PORT
        val session = try {
            open(address, port, pairing = false)
        } catch (e: LinkException) {
            throw e
        } catch (e: Exception) {
            throw LinkException(tr("{0} couldn't be reached. Open KoLib on it, on the same network as this one.", device.name))
        }
        if (session.peerId != device.id || !LinkCrypto.same(session.peerKey, device.keyBytes())) {
            session.close()
            throw LinkException(tr("The device found there isn't {0}.", device.name))
        }
        session.waitAtMost(60_000)
        return session
    }

    /**
     * Looks for KoLib at [address] ("192.168.1.20", or with its port: "192.168.1.20:47161"), for a network where
     * devices can't hear each other; null if it isn't there.
     */
    suspend fun reach(address: String, quick: Boolean = false, keepFor: Long = MANUAL_GRACE): Nearby? = withContext(Dispatchers.IO) {
        val text = address.trim()
        val host = text.substringBefore(':').trim()
        val port = text.substringAfter(':', "").trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: PORT
        if (host.isEmpty()) return@withContext null
        val session = runCatching { open(host, port, pairing = false, connectTimeout = if (quick) 700 else 5_000) }.getOrNull() ?: return@withContext null
        session.use {
            runCatching { it.channel.sendJson(request("hello")) }
            if (it.peerId == identity.id) return@withContext null
            // Its answer says how charged it is (before 3.5, KoLib didn't answer: it just closed).
            val theirs = runCatching {
                it.waitAtMost(2_000)
                it.channel.receiveJson().optInt("battery", -1).takeIf { b -> b in 0..100 }
            }.getOrNull()
            // A paired device's key must be the one it paired with to count as it.
            val known = store.device(it.peerId)
            if (known != null && !LinkCrypto.same(known.keyBytes(), it.peerKey)) return@withContext null
            // Not heard on the network, so kept for a while longer than one that is.
            val until = System.currentTimeMillis() + keepFor
            found(it.peerId, it.peerName, host, port, until, theirs)
            Nearby(it.peerId, it.peerName, host, port, until, theirs)
        }
    }

    // ---- pairing ------------------------------------------------------------------------------------------

    /** Asks [target] to pair: both show a code; once both say yes (having seen the codes are the same), they're paired. */
    fun pair(target: Nearby) {
        if (_pairing.value != null) return
        _pairing.value = Pairing(target.name, null, incoming = false)
        val mine = CompletableDeferred<Boolean>()
        answer = mine
        scope.launch(Dispatchers.IO) {
            var session: LinkSession? = null
            try {
                val s = open(target.address, target.port, pairing = true).also { session = it }
                // Put off while connecting.
                if (_pairing.value == null) return@launch
                s.waitAtMost((PAIRING_WAIT + 15_000).toInt())
                s.channel.sendJson(request("pair"))
                _pairing.value = Pairing(s.peerName, s.code, incoming = false)
                when (agree(s, mine) { _pairing.value = Pairing(s.peerName, s.code, incoming = false, confirmed = true) }) {
                    Agreed.BOTH -> {
                        store.add(PairedDevice(s.peerId, s.peerName, Base64.getEncoder().encodeToString(s.peerKey), System.currentTimeMillis(), target.address, target.port, System.currentTimeMillis()))
                        _pairing.value = null
                        _messages.tryEmit(tr("Paired with {0}.", s.peerName))
                    }
                    Agreed.NOT_ME -> _pairing.value = null
                    Agreed.NOT_THEM -> _pairing.value = Pairing(s.peerName, s.code, incoming = false, failed = tr("{0} didn't pair.", s.peerName))
                    Agreed.TOO_LONG -> _pairing.value = Pairing(s.peerName, s.code, incoming = false, failed = tr("Pairing timed out. Try again."))
                }
            } catch (e: Exception) {
                AppLog.w("Link", "Pairing with ${target.name} didn't work", e)
                if (_pairing.value != null) {
                    _pairing.value = Pairing(target.name, null, incoming = false, failed = (e as? LinkException)?.message ?: tr("{0} couldn't be reached.", target.name))
                }
            } finally {
                session?.close()
                if (answer === mine) answer = null
            }
        }
    }

    // ---- pairing with a QR code ---------------------------------------------------------------------------

    /** The word in the QR code this device is showing now, if it's showing one. */
    @Volatile
    private var qrToken: String? = null

    /**
     * What this device's pairing QR code says while it's shown, for a device at one of [addresses] ([closeQr] when
     * it's put away). Null when it's on no network, or isn't taking connections.
     */
    fun qrOffer(addresses: List<String>): String? {
        val port = _port.value
        if (port <= 0 || addresses.isEmpty()) {
            qrToken = null
            return null
        }
        val token = qrToken ?: LinkQr.newToken().also { qrToken = it }
        return LinkQr(addresses.take(4), port, identity.id, LinkQr.keyPrint(identity.publicKey), token, identity.name).encode()
    }

    /** The QR code is no longer shown: a device that read it can't pair with it any more. */
    fun closeQr() {
        qrToken = null
    }

    /**
     * Pairs with the device whose QR code said [text]: it's found where the code says, checked to be the device the
     * code came from, and told the code's word, which is its yes. False if [text] isn't one of KoLib's pairing codes.
     */
    fun pairFromQr(text: String): Boolean {
        val offer = LinkQr.parse(text) ?: return false
        if (_pairing.value != null) return true
        if (offer.id == identity.id) {
            _messages.tryEmit(tr("That's this device's own code. Scan it with your other device."))
            return true
        }
        _pairing.value = Pairing(offer.name, null, incoming = false)
        val mine = CompletableDeferred(true)
        scope.launch(Dispatchers.IO) {
            var session: LinkSession? = null
            try {
                var at: String? = null
                for (address in offer.addresses) {
                    session = runCatching { open(address, offer.port, pairing = true, connectTimeout = 2_500) }.getOrNull()
                    if (session != null) {
                        at = address
                        break
                    }
                }
                val s = session ?: throw LinkException(tr("{0} couldn't be reached. Put both devices on the same Wi-Fi.", offer.name))
                // Put off while connecting.
                if (_pairing.value == null) return@launch
                if (s.peerId != offer.id || !LinkCrypto.same(LinkQr.keyPrint(s.peerKey).toByteArray(), offer.key.toByteArray())) {
                    throw LinkException(tr("That isn't the device the code came from."))
                }
                s.waitAtMost((PAIRING_WAIT + 15_000).toInt())
                s.channel.sendJson(request("pair").put("token", offer.token))
                when (agree(s, mine) {}) {
                    Agreed.BOTH -> {
                        store.add(PairedDevice(s.peerId, s.peerName, Base64.getEncoder().encodeToString(s.peerKey), System.currentTimeMillis(), at, offer.port, System.currentTimeMillis()))
                        if (at != null) found(s.peerId, s.peerName, at, offer.port, System.currentTimeMillis() + CONNECTED_GRACE)
                        _pairing.value = null
                        _messages.tryEmit(tr("Paired with {0}.", s.peerName))
                    }
                    Agreed.NOT_ME -> _pairing.value = null
                    Agreed.NOT_THEM -> _pairing.value = Pairing(s.peerName, null, incoming = false, failed = tr("That code is no longer showing. Show it again on {0}.", s.peerName))
                    Agreed.TOO_LONG -> _pairing.value = Pairing(s.peerName, null, incoming = false, failed = tr("Pairing timed out. Try again."))
                }
            } catch (e: Exception) {
                AppLog.w("Link", "Pairing with ${offer.name} by its QR code didn't work", e)
                if (_pairing.value != null) {
                    _pairing.value = Pairing(offer.name, null, incoming = false, failed = (e as? LinkException)?.message ?: tr("{0} couldn't be reached.", offer.name))
                }
            } finally {
                session?.close()
            }
        }
        return true
    }

    /** This side's yes or no to pairing; or putting away what's shown once it's over. */
    fun answer(yes: Boolean) {
        val pending = answer
        if (pending != null && !pending.isCompleted) {
            pending.complete(yes)
            if (!yes) _pairing.value = null
        } else if (_pairing.value?.failed != null || pending == null) {
            _pairing.value = null
        }
    }

    fun forget(id: String) {
        store.remove(id)
    }

    fun changeSettings(change: (LinkSettings) -> LinkSettings) = store.changeSettings(change)

    private enum class Agreed { BOTH, NOT_ME, NOT_THEM, TOO_LONG }

    /**
     * Each side says yes or no, and tells the other: paired only if both say yes in time. Each side's answer may come
     * first. Closes the connection when done.
     */
    private suspend fun agree(s: LinkSession, mine: CompletableDeferred<Boolean>, onConfirmed: () -> Unit): Agreed = coroutineScope {
        val theirs = async(Dispatchers.IO) { runCatching { s.channel.receiveJson().optBoolean("confirm") }.getOrDefault(false) }
        fun tell(yes: Boolean) = runCatching { s.channel.sendJson(JSONObject().put("confirm", yes)) }
        try {
            val deadline = System.currentTimeMillis() + PAIRING_WAIT
            val mineFirst = withTimeoutOrNull(PAIRING_WAIT) {
                select<Boolean> {
                    mine.onAwait { true }
                    theirs.onAwait { false }
                }
            }
            when (mineFirst) {
                null -> {
                    tell(false)
                    Agreed.TOO_LONG
                }
                true -> {
                    val yes = mine.await()
                    tell(yes)
                    if (!yes) Agreed.NOT_ME else {
                        onConfirmed()
                        when (withTimeoutOrNull(deadline - System.currentTimeMillis()) { theirs.await() }) {
                            true -> Agreed.BOTH
                            false -> Agreed.NOT_THEM
                            null -> Agreed.TOO_LONG
                        }
                    }
                }
                false -> if (!theirs.await()) Agreed.NOT_THEM else {
                    val yes = withTimeoutOrNull(deadline - System.currentTimeMillis()) { mine.await() }
                    tell(yes == true)
                    when (yes) {
                        true -> Agreed.BOTH
                        false -> Agreed.NOT_ME
                        null -> Agreed.TOO_LONG
                    }
                }
            }
        } finally {
            theirs.cancel()
            // Lets go of the read still waiting, if there is one, so this can end.
            s.close()
        }
    }

    private suspend fun servePairing(s: LinkSession, from: String?, theirPort: Int?, word: String = "") {
        if (_pairing.value != null) {
            // Already pairing with someone.
            runCatching { s.channel.sendJson(JSONObject().put("confirm", false)) }
            return
        }
        // A device that says it read this one's QR code: yes if its word is the one showing now, and no otherwise.
        val byQr = word.isNotEmpty()
        if (byQr) {
            val showing = qrToken
            if (showing == null || !LinkCrypto.same(showing.toByteArray(), word.toByteArray())) {
                runCatching { s.channel.sendJson(JSONObject().put("confirm", false)) }
                return
            }
            // Good the once.
            qrToken = null
        }
        s.waitAtMost((PAIRING_WAIT + 15_000).toInt())
        val mine = CompletableDeferred<Boolean>()
        if (byQr) mine.complete(true)
        answer = mine
        _pairing.value = Pairing(s.peerName, if (byQr) null else s.code, incoming = true)
        try {
            when (agree(s, mine) { if (!byQr) _pairing.value = Pairing(s.peerName, s.code, incoming = true, confirmed = true) }) {
                Agreed.BOTH -> {
                    store.add(PairedDevice(s.peerId, s.peerName, Base64.getEncoder().encodeToString(s.peerKey), System.currentTimeMillis(), from, theirPort, System.currentTimeMillis()))
                    _pairing.value = null
                    _messages.tryEmit(tr("Paired with {0}.", s.peerName))
                }
                Agreed.NOT_ME -> _pairing.value = null
                Agreed.NOT_THEM -> _pairing.value = Pairing(s.peerName, s.code, incoming = true, failed = tr("{0} didn't pair.", s.peerName))
                Agreed.TOO_LONG -> _pairing.value = Pairing(s.peerName, s.code, incoming = true, failed = tr("Pairing timed out. Try again."))
            }
        } finally {
            if (answer === mine) answer = null
        }
    }

    // ---- what's served -----------------------------------------------------------------------------------

    private suspend fun serve(socket: Socket) {
        val session = try {
            socket.soTimeout = 15_000
            LinkHandshake.server(socket, identity)
        } catch (e: Exception) {
            runCatching { socket.close() }
            return
        }
        session.use { s ->
            try {
                s.waitAtMost(60_000)
                val request = s.channel.receiveJson()
                val op = request.optString("op")
                val known = store.device(s.peerId)?.takeIf { LinkCrypto.same(it.keyBytes(), s.peerKey) }
                // Where the other device is, and takes connections: it's here, and can be reached there.
                val from = socket.inetAddress?.hostAddress
                val theirPort = request.optInt("port").takeIf { it in 1..65535 }
                if (from != null && theirPort != null && s.peerId != identity.id && (known != null || store.device(s.peerId) == null)) {
                    found(s.peerId, s.peerName, from, theirPort, System.currentTimeMillis() + CONNECTED_GRACE, request.optInt("battery", -1).takeIf { it in 0..100 })
                }
                when {
                    // Hello, back: with how charged this one is.
                    op == "hello" -> runCatching { s.channel.sendJson(JSONObject().put("ok", true).putOpt("battery", battery())) }
                    op == "pair" -> servePairing(s, from, theirPort, request.optString("token"))
                    known == null -> s.channel.sendJson(JSONObject().put("ok", false).put("error", "not paired"))
                    else -> {
                        if (from != null) store.seen(known.id, s.peerName, from, theirPort ?: known.port ?: PORT)
                        when (op) {
                            "text" -> {
                                host.receiveText(request.getString("text"), s.peerName)
                                s.channel.sendJson(JSONObject().put("ok", true))
                                _messages.tryEmit(tr("Text from {0} copied to the clipboard.", s.peerName))
                            }
                            "files" -> serveFiles(s, request)
                            "books" -> serveBooks(s, request)
                            "places" -> servePlaces(s, request)
                            "sync" -> serveSync(s, request)
                            else -> s.channel.sendJson(JSONObject().put("ok", false).put("error", "unknown"))
                        }
                    }
                }
            } catch (e: Exception) {
                AppLog.w("Link", "A connection from ${s.peerName} ended early", e)
            }
        }
    }

    private suspend fun serveFiles(s: LinkSession, request: JSONObject) {
        val list = request.getJSONArray("files")
        var where = ""
        var key = 0L
        try {
            for (i in 0 until list.length()) {
                val f = list.getJSONObject(i)
                val name = safeName(f.getString("name"))
                val size = f.getLong("size")
                if (i == 0) key = begin(s.peerName, name, outgoing = false, total = size, items = list.length()) else step(key, i + 1, name, size)
                where = host.receiveFile(name, f.optString("type").takeIf { it.isNotBlank() }, size, s.peerName) { out ->
                    s.channel.receiveStream(out, size) { done -> progress(key, done) }
                }
            }
        } finally {
            if (key != 0L) end(key)
        }
        s.channel.sendJson(JSONObject().put("ok", true))
        _messages.tryEmit(
            if (list.length() == 1) tr("Received “{0}” from {1}. Saved in {2}.", safeName(list.getJSONObject(0).getString("name")), s.peerName, where)
            else tr("Received {0} files from {1}. Saved in {2}.", list.length(), s.peerName, where),
        )
    }

    private suspend fun serveBooks(s: LinkSession, request: JSONObject) {
        val counts = takeBooks(s, request.getInt("count"))
        _messages.tryEmit(booksMessage(s.peerName, counts, incoming = true))
    }

    /**
     * Takes in [count] books from the other end of [s], as [pushBooks] sends them: each it doesn't have (or has an
     * older version of) has its files sent; one it has has its reading put together with this device's. Gives how
     * many were added, updated, already there and failed.
     */
    private suspend fun takeBooks(s: LinkSession, count: Int): IntArray {
        val counts = IntArray(BookReceived.entries.size)
        var key = 0L
        try {
        for (n in 0 until count) {
            val head = s.channel.receiveJson()
            val record = head.getJSONObject("book")
            val reading = head.optJSONObject("reading") ?: JSONObject()
            val files = head.getJSONArray("files")
            val total = (0 until files.length()).sumOf { files.getJSONObject(it).getLong("size") }
            val title = record.optJSONObject("meta")?.optString("title").orEmpty()
            if (n == 0) key = begin(s.peerName, title, outgoing = false, total = total, items = count) else step(key, n + 1, title, total)
            val want = try {
                host.wantBook(record, reading)
            } catch (e: Exception) {
                AppLog.w("Link", "Couldn't take '${record.optJSONObject("meta")?.optString("title")}' from ${s.peerName}", e)
                s.channel.sendJson(JSONObject().put("want", false).put("result", BookReceived.FAILED.name).put("error", e.message ?: ""))
                counts[BookReceived.FAILED.ordinal]++
                continue
            }
            if (want == BookWanted.FILES && host.freeSpace() < total + SPACE_TO_SPARE) {
                s.channel.sendJson(JSONObject().put("want", false).put("result", BookReceived.FAILED.name).put("error", "space"))
                counts[BookReceived.FAILED.ordinal]++
                continue
            }
            if (want != BookWanted.FILES) {
                // Here already: its details may have been taken from the record, without its files.
                val result = if (want == BookWanted.DETAILS) BookReceived.UPDATED else BookReceived.ALREADY_THERE
                s.channel.sendJson(JSONObject().put("want", false).put("result", result.name))
                counts[result.ordinal]++
                continue
            }
            s.channel.sendJson(JSONObject().put("want", true))
            val dir = File(host.scratch(), "in-" + System.nanoTime()).apply { mkdirs() }
            try {
                var before = 0L
                for (i in 0 until files.length()) {
                    val f = files.getJSONObject(i)
                    val size = f.getLong("size")
                    File(dir, safeName(f.getString("name"))).outputStream().buffered().use { out ->
                        s.channel.receiveStream(out, size) { done -> progress(key, before + done) }
                    }
                    before += size
                }
                val result = try {
                    host.receiveBook(record, reading, dir)
                } catch (e: Exception) {
                    AppLog.w("Link", "Couldn't take in '$title' from ${s.peerName}", e)
                    BookReceived.FAILED
                }
                counts[result.ordinal]++
                s.channel.sendJson(JSONObject().put("result", result.name))
            } finally {
                dir.deleteRecursively()
            }
        }
        } finally {
            if (key != 0L) end(key)
        }
        return counts
    }

    private suspend fun servePlaces(s: LinkSession, request: JSONObject) {
        val theirs = request.getJSONArray("places").let { a -> (0 until a.length()).mapNotNull { BookPlace.from(a.getJSONObject(it)) } }
        val (forMe, forThem) = BookPlace.sync(host.places(), theirs)
        if (forMe.isNotEmpty()) host.applyPlaces(forMe)
        s.channel.sendJson(JSONObject().put("ok", true).put("places", JSONArray().apply { forThem.forEach { put(it.toJson()) } }))
        if (forMe.isNotEmpty()) _messages.tryEmit(tr("Reading positions synced with {0}.", s.peerName))
    }

    /**
     * The other end of [sync]: places put together as [servePlaces] does; then, of the books both have, those changed
     * later there are taken in from it, and those changed later here are sent to it.
     */
    private suspend fun serveSync(s: LinkSession, request: JSONObject) {
        val theirs = request.optJSONArray("places")?.let { a -> (0 until a.length()).mapNotNull { BookPlace.from(a.getJSONObject(it)) } }.orEmpty()
        val mine = host.places()
        val (forMe, forThem) = BookPlace.sync(mine, theirs)
        if (forMe.isNotEmpty()) host.applyPlaces(forMe)
        val versions = host.versions()
        val asked = BookVersions.from(request.optJSONArray("books"))
        val (iWant, theyWant) = BookVersions.newer(versions, asked)
        val reply = JSONObject().put("ok", true).put("places", JSONArray().apply { forThem.forEach { put(it.toJson()) } }).put("want", JSONArray(iWant))
        // Particular books (one, synced from its page): which of them are here, by id or (added here too) by name.
        if (request.optBoolean("only")) {
            val has = (asked.keys + theirs.map { it.id }).filter { it in versions } + BookPlace.matched(mine, theirs)
            reply.put("has", JSONArray(has.distinct()))
        }
        // The reading stats, and what each device knows of the Kobo (KoLib 3.6.1 on): the later of each.
        val extras = request.optBoolean("extras")
        var copiesToGive = emptyList<String>()
        var theirCopies = emptyMap<String, KoboCopies.Copy>()
        // And the sections copied in the editor, where both have them (KoLib 3.6.2 on).
        var copiedToGive = emptyList<String>()
        var copiedBoth = false
        if (extras) {
            request.optJSONObject("logs")?.let { host.takeReading(it, identity.id) }
            val myCopies = host.koboCopies()
            theirCopies = KoboCopies.from(request.optJSONArray("kobos"))
            val (take, give) = KoboCopies.newer(KoboCopies.from(myCopies), theirCopies)
            copiesToGive = give
            reply.put("extras", true).put("logs", host.sharedReading(identity.id, deviceName())).put("kobos", myCopies).put("koboWant", JSONArray(take))
            val theirCopied = request.optJSONObject("copied")
            if (theirCopied != null && host.copiedSections() != null) {
                val theirs = CopiedSync.from(theirCopied)
                host.forgetCopied(theirs.gone)
                val myCopied = host.copiedSections() ?: JSONObject()
                val (takeCopied, giveCopied) = CopiedSync.newer(CopiedSync.from(myCopied), theirs)
                copiedToGive = giveCopied
                copiedBoth = true
                reply.put("copied", myCopied).put("copiedWant", JSONArray(takeCopied))
            }
        }
        s.channel.sendJson(reply)
        val got = takeBooks(s, s.channel.receiveJson().optInt("count"))
        // Made now, after what came in: a book changed on both goes as it is with the other's changes taken.
        val outgoing = theyWant.mapNotNull { host.outgoingBook(it) }
        s.channel.sendJson(JSONObject().put("count", outgoing.size))
        val (sent, noSpace) = pushBooks(s, outgoing)
        var copies = 0
        if (extras) {
            copies += takeRecords(s) { head, files -> host.takeKoboCopy(head, files) }
            val records = copiesToGive.mapNotNull { host.koboCopy(it, theirCopies[it]?.covers.orEmpty()) }
            pushRecords(s, records)
            copies += records.size
        }
        if (copiedBoth) {
            copies += takeRecords(s) { head, files -> host.takeCopied(head, files) }
            val records = copiedToGive.mapNotNull { host.copiedSection(it) }
            pushRecords(s, records)
            copies += records.size
        }
        if (forMe.isNotEmpty() || anyBookChanged(got, sent) || copies > 0) _messages.tryEmit(syncMessage(s.peerName, got, sent, noSpace))
    }

    // ---- sending ------------------------------------------------------------------------------------------

    /** Puts [text] on [device]'s clipboard. */
    fun sendText(device: PairedDevice, text: String): Job = launchSend(device) {
        connect(device).use { s ->
            s.channel.sendJson(request("text").put("text", text))
            check(s.channel.receiveJson())
            _messages.tryEmit(tr("Sent to {0}'s clipboard.", device.name))
        }
    }

    /** Sends [files] to [device], which keeps them in its Downloads. */
    fun sendFiles(device: PairedDevice, files: List<OutgoingFile>): Job = launchSend(device) {
        if (files.isEmpty()) return@launchSend
        connect(device).use { s ->
            s.channel.sendJson(request("files").put("files", JSONArray().apply {
                files.forEach { put(JSONObject().put("name", it.name).putOpt("type", it.type).put("size", it.size)) }
            }))
            val key = begin(device.name, files[0].name, outgoing = true, total = files[0].size, items = files.size)
            try {
                files.forEachIndexed { i, f ->
                    if (i > 0) step(key, i + 1, f.name, f.size)
                    f.open().use { input -> s.channel.sendStream(input, f.size) { done -> progress(key, done) } }
                }
                check(s.channel.receiveJson())
            } finally {
                end(key)
            }
            _messages.tryEmit(if (files.size == 1) tr("Sent “{0}” to {1}.", files[0].name, device.name) else tr("Sent {0} files to {1}.", files.size, device.name))
        }
    }

    /**
     * Sends the library books [ids] to [device], with their details, covers and collections, where they were left
     * reading, and their bookmarks and highlights. A book it has already only has its reading put together.
     */
    fun sendBooks(device: PairedDevice, ids: List<String>): Job = launchSend(device) {
        val books = ids.mapNotNull { host.outgoingBook(it) }
        if (books.isEmpty()) return@launchSend
        connect(device).use { s ->
            s.channel.sendJson(request("books").put("count", books.size))
            val (counts, noSpace) = pushBooks(s, books)
            _messages.tryEmit(booksMessage(device.name, counts, incoming = false) + if (noSpace) " " + tr("{0} is out of space.", device.name) else "")
        }
    }

    /**
     * Sends [books] to the other end of [s], which takes them with [takeBooks]: each one's record and reading first, then
     * its files if they're wanted. Gives how many were added, updated, already there and failed there, and whether it
     * ran out of space.
     */
    private suspend fun pushBooks(s: LinkSession, books: List<OutgoingBook>): Pair<IntArray, Boolean> {
        val counts = IntArray(BookReceived.entries.size)
        var noSpace = false
        if (books.isEmpty()) return counts to false
        val key = begin(s.peerName, books[0].title, outgoing = true, total = 0, items = books.size)
        try {
            books.forEachIndexed { n, b ->
                val sizes = b.files.map { it.length() }
                step(key, n + 1, b.title, sizes.sum())
                s.channel.sendJson(
                    JSONObject().put("book", b.record).put("reading", b.reading).put("files", JSONArray().apply {
                        b.files.forEachIndexed { i, _ -> put(JSONObject().put("name", b.names[i]).put("size", sizes[i])) }
                    })
                )
                val reply = s.channel.receiveJson()
                if (!reply.optBoolean("want")) {
                    val r = BookReceived.entries.firstOrNull { it.name == reply.optString("result") } ?: BookReceived.FAILED
                    if (reply.optString("error") == "space") noSpace = true
                    counts[r.ordinal]++
                    return@forEachIndexed
                }
                var before = 0L
                b.files.forEachIndexed { i, f ->
                    f.inputStream().buffered().use { input -> s.channel.sendStream(input, sizes[i]) { done -> progress(key, before + done) } }
                    before += sizes[i]
                }
                // (Read once: read in the lookup, it was read again for each kind of result it wasn't.)
                val done = s.channel.receiveJson().optString("result")
                val r = BookReceived.entries.firstOrNull { it.name == done } ?: BookReceived.FAILED
                counts[r.ordinal]++
            }
        } finally {
            end(key)
        }
        return counts to noSpace
    }

    /** Sends [records] to the other end of [s] (which takes them with [takeRecords]): how many, then each one's head and files. */
    private fun pushRecords(s: LinkSession, records: List<OutgoingRecord>) {
        s.channel.sendJson(JSONObject().put("count", records.size))
        for (r in records) {
            s.channel.sendJson(JSONObject(r.head.toString()).put("files", JSONArray().apply {
                r.files.forEach { (name, bytes) -> put(JSONObject().put("name", name).put("size", bytes.size)) }
            }))
            r.files.forEach { (_, bytes) -> s.channel.sendStream(java.io.ByteArrayInputStream(bytes), bytes.size.toLong()) }
        }
    }

    /** Takes what [pushRecords] sends, giving [take] each one's head and the folder its files came into. How many came. */
    private suspend fun takeRecords(s: LinkSession, take: suspend (JSONObject, File) -> Unit): Int {
        val count = s.channel.receiveJson().optInt("count")
        var n = 0
        repeat(count) {
            val head = s.channel.receiveJson()
            val files = head.optJSONArray("files") ?: JSONArray()
            val dir = File(host.scratch(), "rec-" + System.nanoTime()).apply { mkdirs() }
            try {
                for (i in 0 until files.length()) {
                    val f = files.getJSONObject(i)
                    File(dir, safeName(f.getString("name"))).outputStream().buffered().use { out -> s.channel.receiveStream(out, f.getLong("size")) }
                }
                try {
                    take(head, dir)
                    n++
                } catch (e: Exception) {
                    AppLog.w("Link", "Couldn't take what came from ${s.peerName}", e)
                }
            } finally {
                dir.deleteRecursively()
            }
        }
        return n
    }

    /**
     * Syncs the books this device and [device] both have: each goes to the later of the places it was left at (with
     * the bookmarks and highlights of both), and to its later version, details, text, cover and all, with what's kept
     * to go back to (the original text and cover, and a scan's pages).
     */
    fun sync(device: PairedDevice): Job = launchSend(device, syncing = true) { sync(device, quiet = false) }

    /** Syncs with the paired devices on the network (or, with none found, all of them). False if none is paired. */
    fun syncAll(): Boolean = withPaired { sync(it) }

    /**
     * Syncs one book ([id]) with the paired devices on the network (or, with none found, all of them), as [sync] does
     * every book both have. One that hasn't got it is said to. False if none is paired.
     */
    fun syncBook(id: String): Boolean = withPaired { device -> launchSend(device, syncing = true) { sync(device, quiet = false, only = listOf(id)) } }

    /**
     * Syncs, quietly, with the paired devices on the network now, when syncing by itself is on: after the Kobo has been
     * worked with (books sent, reading synced), so they have what this device has just learnt.
     */
    fun syncNearby() {
        if (!store.settings.value.keepPlacesInStep) return
        val near = _nearby.value.map { it.id }.toSet()
        for (d in paired.value.filter { it.id in near }) {
            scope.launch(Dispatchers.IO) {
                try {
                    sync(d, quiet = true, orAfter = true)
                } catch (e: Exception) {
                    AppLog.w("Link", "Couldn't sync with ${d.name}", e)
                }
            }
        }
    }

    private fun withPaired(each: (PairedDevice) -> Unit): Boolean {
        val all = paired.value
        if (all.isEmpty()) return false
        val near = _nearby.value.map { it.id }.toSet()
        all.filter { it.id in near }.ifEmpty { all }.forEach(each)
        return true
    }

    /** Devices being synced with now (by their ids): a sync asked for while one runs (found, say, and asked) isn't run too. */
    private val syncingWith: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /** Devices to sync with again once the sync with them now is done: something's been learnt since it began. */
    private val syncAgain: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /** [only]: just these books (by id); otherwise every book both have. [orAfter]: while one runs, another after it. */
    private suspend fun sync(device: PairedDevice, quiet: Boolean, only: List<String>? = null, orAfter: Boolean = false) {
        if (!syncingWith.add(device.id)) {
            if (orAfter) syncAgain.add(device.id) else if (!quiet) _messages.tryEmit(tr("Already syncing with {0}.", device.name))
            return
        }
        try {
            syncWith(device, quiet, only)
        } finally {
            syncingWith.remove(device.id)
        }
        if (syncAgain.remove(device.id)) sync(device, quiet = true)
    }

    private suspend fun syncWith(device: PairedDevice, quiet: Boolean, only: List<String>?) {
        val placesOut = host.places().let { all -> if (only == null) all else all.filter { it.id in only } }
        val versions = host.versions().let { all -> if (only == null) all else all.filterKeys { it in only } }
        // Syncing every book, the reading stats and what each knows of the Kobo go too.
        val extras = only == null
        val myCopies = if (extras) host.koboCopies() else JSONArray()
        val myCopied = if (extras) host.copiedSections() else null
        val older = connect(device).use { s ->
            s.channel.sendJson(
                request("sync").put("places", JSONArray().apply { placesOut.forEach { put(it.toJson()) } }).put("books", BookVersions.toJson(versions))
                    .apply { if (only != null) put("only", true) }
                    .apply { if (extras) put("extras", true).put("logs", host.sharedReading(identity.id, deviceName())).put("kobos", myCopies) }
                    .apply { if (myCopied != null) put("copied", myCopied) }
            )
            val reply = s.channel.receiveJson()
            // KoLib before 3.6.1 on the other device: it knows places only.
            if (!reply.optBoolean("ok") && reply.optString("error") == "unknown") return@use true
            check(reply)
            val back = reply.getJSONArray("places").let { a -> (0 until a.length()).mapNotNull { BookPlace.from(a.getJSONObject(it)) } }
            if (back.isNotEmpty()) host.applyPlaces(back)
            // (A device with the first 3.6.1 doesn't send stats or copies: then neither does this.)
            val theirExtras = extras && reply.optBoolean("extras")
            if (theirExtras) reply.optJSONObject("logs")?.let { host.takeReading(it, identity.id) }
            val outgoing = BookVersions.strings(reply.optJSONArray("want")).filter { it in versions }.mapNotNull { host.outgoingBook(it) }
            s.channel.sendJson(JSONObject().put("count", outgoing.size))
            val (sent, noSpace) = pushBooks(s, outgoing)
            val got = takeBooks(s, s.channel.receiveJson().optInt("count"))
            var copies = 0
            if (theirExtras) {
                val theirCopies = KoboCopies.from(reply.optJSONArray("kobos"))
                val records = BookVersions.strings(reply.optJSONArray("koboWant")).mapNotNull { host.koboCopy(it, theirCopies[it]?.covers.orEmpty()) }
                pushRecords(s, records)
                copies += records.size
                copies += takeRecords(s) { head, files -> host.takeKoboCopy(head, files) }
            }
            // The sections copied in the editor: those deleted there go here too, and each side gets what it hasn't got.
            val theirCopied = if (theirExtras && myCopied != null) reply.optJSONObject("copied") else null
            if (theirCopied != null) {
                host.forgetCopied(CopiedSync.from(theirCopied).gone)
                val records = BookVersions.strings(reply.optJSONArray("copiedWant")).mapNotNull { host.copiedSection(it) }
                pushRecords(s, records)
                copies += records.size
                copies += takeRecords(s) { head, files -> host.takeCopied(head, files) }
            }
            // A book synced from its page that the other device hasn't got: it's sent from there, with To device.
            val missing = reply.optJSONArray("has")?.let { has -> only.orEmpty() - BookVersions.strings(has).toSet() }.orEmpty()
            when {
                missing.size == 1 && only?.size == 1 -> _messages.tryEmit(tr("This book isn't on {0}. To send it, use Send to device.", device.name))
                !quiet || back.isNotEmpty() || anyBookChanged(got, sent) || copies > 0 -> _messages.tryEmit(syncMessage(device.name, got, sent, noSpace))
            }
            false
        }
        if (older) syncPlaces(device, quiet, placesOut)
    }

    /** Places only ([places], this device's), for a device with KoLib before 3.6.1. */
    private suspend fun syncPlaces(device: PairedDevice, quiet: Boolean, places: List<BookPlace>) {
        connect(device).use { s ->
            s.channel.sendJson(request("places").put("places", JSONArray().apply { places.forEach { put(it.toJson()) } }))
            val reply = check(s.channel.receiveJson())
            val back = reply.getJSONArray("places").let { a -> (0 until a.length()).mapNotNull { BookPlace.from(a.getJSONObject(it)) } }
            if (back.isNotEmpty()) host.applyPlaces(back)
            // Asked for, it says why only places were synced.
            if (!quiet) _messages.tryEmit(tr("Reading positions synced with {0}. To sync book details and edits too, update KoLib on it.", device.name))
            else if (back.isNotEmpty()) _messages.tryEmit(tr("Reading positions synced with {0}.", device.name))
        }
    }

    /** Whether any book was taken in ([got]) or sent ([sent]), going by what [takeBooks] and [pushBooks] say. */
    private fun anyBookChanged(got: IntArray, sent: IntArray): Boolean =
        got[BookReceived.ADDED.ordinal] + got[BookReceived.UPDATED.ordinal] + sent[BookReceived.ADDED.ordinal] + sent[BookReceived.UPDATED.ordinal] > 0

    /** What came of a sync with [device]: books brought up to date here and there, and any that couldn't be. */
    private fun syncMessage(device: String, got: IntArray, sent: IntArray, noSpace: Boolean): String {
        val here = got[BookReceived.ADDED.ordinal] + got[BookReceived.UPDATED.ordinal]
        val there = sent[BookReceived.ADDED.ordinal] + sent[BookReceived.UPDATED.ordinal]
        val failed = got[BookReceived.FAILED.ordinal] + sent[BookReceived.FAILED.ordinal]
        return listOfNotNull(
            tr("Synced with {0}.", device),
            here.takeIf { it > 0 }?.let { if (it == 1) tr("1 book updated here.") else tr("{0} books updated here.", it) },
            there.takeIf { it > 0 }?.let { if (it == 1) tr("1 book updated on {0}.", device) else tr("{0} books updated on {1}.", it, device) },
            failed.takeIf { it > 0 }?.let { if (it == 1) tr("1 book couldn't be synced.") else tr("{0} books couldn't be synced.", it) },
            if (noSpace) tr("{0} is out of space.", device) else null,
        ).joinToString(" ")
    }

    private fun launchSend(device: PairedDevice, syncing: Boolean = false, work: suspend () -> Unit): Job = scope.launch(Dispatchers.IO) {
        try {
            work()
        } catch (e: Exception) {
            AppLog.w("Link", "${if (syncing) "Syncing with" else "Sending to"} ${device.name} didn't work", e)
            val why = e.message ?: e.javaClass.simpleName
            _messages.tryEmit((e as? LinkException)?.message ?: if (syncing) tr("Couldn't sync with {0}: {1}", device.name, why) else tr("Couldn't send to {0}: {1}", device.name, why))
        }
    }

    private fun check(reply: JSONObject): JSONObject {
        if (!reply.optBoolean("ok")) throw LinkException(
            when (reply.optString("error")) {
                "not paired" -> tr("The other device no longer has this one paired. Pair them again.")
                else -> tr("The other device declined.")
            }
        )
        return reply
    }

    private fun booksMessage(device: String, counts: IntArray, incoming: Boolean): String {
        fun n(r: BookReceived) = counts[r.ordinal]
        val parts = listOfNotNull(
            n(BookReceived.ADDED).takeIf { it > 0 }?.let { if (it == 1) tr("1 book added") else tr("{0} books added", it) },
            n(BookReceived.UPDATED).takeIf { it > 0 }?.let { if (it == 1) tr("1 book updated") else tr("{0} books updated", it) },
            n(BookReceived.ALREADY_THERE).takeIf { it > 0 }?.let { if (it == 1) tr("1 already there") else tr("{0} already there", it) },
            n(BookReceived.FAILED).takeIf { it > 0 }?.let { if (it == 1) tr("1 failed") else tr("{0} failed", it) },
        ).joinToString(", ")
        return if (incoming) tr("From {0}: {1}.", device, parts) else tr("To {0}: {1}.", device, parts)
    }

    // ---- progress -----------------------------------------------------------------------------------------

    private val told = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    /** Starts something being sent or received: [items] of them, the first [what], [total] bytes. */
    private fun begin(device: String, what: String, outgoing: Boolean, total: Long, items: Int = 1): Long {
        val key = transferKeys.incrementAndGet()
        _transfers.update { it + Transfer(key, device, what, outgoing, 0, total, 1, items) }
        return key
    }

    /** On to the [item]th of them, [what], [total] bytes. */
    private fun step(key: Long, item: Int, what: String, total: Long) {
        _transfers.update { list -> list.map { if (it.key == key) it.copy(what = what, item = item, done = 0, total = total) else it } }
    }

    /** [done] bytes of the one going now; told a few times a second at most, so the screen isn't redrawn for every piece. */
    private fun progress(key: Long, done: Long) {
        val now = System.nanoTime()
        val last = told[key] ?: 0L
        val total = _transfers.value.firstOrNull { it.key == key }?.total ?: return
        if (done < total && now - last < 200_000_000L) return
        told[key] = now
        _transfers.update { list -> list.map { if (it.key == key) it.copy(done = done) else it } }
    }

    private fun end(key: Long) {
        told.remove(key)
        _transfers.update { list -> list.filter { it.key != key } }
    }

    companion object {
        const val PORT = 47161
        /** How long a device not heard from stays in the list. */
        private const val FORGET_AFTER = 9_000L
        /** A device reached by its address stays this much longer, not being heard. */
        private const val MANUAL_GRACE = 5 * 60_000L
        /** A device that connected stays this much longer, not being heard. */
        private const val CONNECTED_GRACE = 60_000L
        /** A device found by looking for it stays this much longer (it's looked for again every 15 seconds). */
        private const val CHECKED_GRACE = 40_000L
        /** How often paired devices are said hello to, and how long one that answers is here after. */
        private const val PRESENCE_EVERY = 45_000L
        private const val PRESENCE_GRACE = 100_000L
        /** How long pairing waits for both to say yes. */
        private const val PAIRING_WAIT = 120_000L
        /** Room kept free when taking in books. */
        private const val SPACE_TO_SPARE = 64L * 1024 * 1024

        /** A file's name with nothing in it that could reach out of the folder it goes into. */
        fun safeName(name: String): String =
            name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\u0000-\\u001F:*?\"<>|]"), "_").trim().trimStart('.').ifBlank { "file" }.take(150)
    }
}
