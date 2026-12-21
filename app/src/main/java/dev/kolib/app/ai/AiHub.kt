package dev.kolib.app.ai

import android.content.Context
import dev.kolib.app.dict.DictionaryPack
import dev.kolib.app.dict.DictionaryStore
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** How a download of a model is going: [speed] is in bytes a second, over the last few seconds (0 till it's known). */
data class AiDownload(
    val bytes: Long,
    val total: Long,
    val error: String? = null,
    val checking: Boolean = false,
    val speed: Long = 0,
    /** Downloaded, it's being unpacked and set up (a dictionary): [bytes] is how far that's got, out of [total]. */
    val settingUp: Boolean = false,
) {
    /** How long it has still to go at [speed], in ms: null while that isn't known. */
    val left: Long? get() = if (speed > 0 && total > bytes && error == null && !checking && !settingUp) (total - bytes) * 1000 / speed else null
}

/**
 * How fast a download is going, over the last [window] ms, so its speed (and the time it has left) is steady rather
 * than jumping with every piece that comes in.
 */
class DownloadSpeed(private val window: Long = 5_000) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    /** [bytes] had come in all by [now] (ms): how fast it's going, in bytes a second, or 0 till it's been going a moment. */
    fun add(now: Long, bytes: Long): Long {
        samples.addLast(now to bytes)
        // The oldest kept is the last one from before the window: the speed is over the whole of it.
        while (samples.size > 2 && now - samples[1].first >= window) samples.removeFirst()
        val (then, before) = samples.first()
        val took = now - then
        return if (took < 1_000) 0 else ((bytes - before) * 1000 / took).coerceAtLeast(0)
    }
}

/**
 * The app's language model: which one the user chose, its files, and the one place it's asked anything, one
 * question at a time. A model on the device is opened when it's first needed and let go of after a few idle
 * minutes, since it takes a good share of the device's memory.
 */
class AiHub(
    private val context: Context,
    private val scope: CoroutineScope,
    /** Whether models can run here: asked from the screen, so it's only whether the libraries are here, not loaded. */
    canRunHere: () -> Boolean = { LlamaNative.present(context) },
    deviceMemory: () -> Long = { Device.memory(context) },
    deviceSpeed: () -> Device.Speed = { Device.speed() },
    /** The chips models can run on besides the processor (it loads the AI's libraries). (Tests put their own in.) */
    private val findAccelerators: () -> List<Chip> = { LocalEngine.chips(context) },
    /**
     * Opens a model file to hold so many tokens (by default, on what the settings say to run it on); and the user's
     * server. (Tests put their own in.)
     */
    private val openLocal: ((File, Int) -> AiEngine)? = null,
    /** Tests a model file's speed and opens it (see [Runners.test]): the file, tokens, what's chosen to run it, and the steps. (Tests put their own in.) */
    private val testLocal: ((File, Int, String, (TestStep) -> Unit) -> AiEngine)? = null,
    private val openServer: (AiSettings) -> AiEngine = { s -> ServerEngine(s.serverAddress, s.serverKey, s.serverModel) },
    /** Where a model's file is downloaded from (from so many bytes in). */
    private val fetch: (String, Long) -> ModelStore.Answer = { url, from -> ModelStore.fetch(url, from) },
    /** How warm the device is now (see [Warmth]). (Tests put their own in.) */
    private val readWarmth: () -> Warmth = { Warmth.now(context) },
    /** Calls what it's given each time Android says the device has warmed or cooled. (Tests put their own in.) */
    private val watchWarmth: (() -> Unit) -> Unit = { changed -> Warmth.watch(context, changed) },
) {

    val settingsStore = AiSettingsStore(context)
    val settings: StateFlow<AiSettings> get() = settingsStore.settings
    val models = ModelStore(File(dev.kolib.app.storage.FilePlaces.root(context), "models"))

    /** Whether this build, on this device, can run models itself (it's built for 64-bit devices). */
    val onDevice: Boolean by lazy(canRunHere)

    /** The device's memory and how quick its processor is, for suggesting a model. */
    val memory: Long by lazy(deviceMemory)
    val speed: Device.Speed by lazy(deviceSpeed)
    val suggested: AiModel get() = suggested(withChips)

    /** The model to suggest, on a device with a graphics or AI chip ([chips]) or without. */
    fun suggested(chips: Boolean): AiModel = AiModels.bestFor(memory, speed, chips)

    /** The models to offer on this device, the best first (see [AiModels.picks]). */
    val picks: List<AiModel> get() = picks(withChips)

    /** The models to offer, on a device with a graphics or AI chip ([chips]) or without. */
    fun picks(chips: Boolean): List<AiModel> = AiModels.picks(memory, speed, chips = chips)

    /** Whether the chips have been looked for and there's one: false until they have been (see [findChips]). */
    private val withChips: Boolean get() = chipsIfFound?.isNotEmpty() == true

    // ---- downloads -----------------------------------------------------------------------------------

    private val downloadStates = MutableStateFlow<Map<String, AiDownload>>(emptyMap())
    /** The downloads going on, or stopped by an error, by model. */
    val downloads: StateFlow<Map<String, AiDownload>> = downloadStates
    private val downloadJobs = HashMap<String, Job>()

    /** Called when a download starts, so the app can keep running while it goes on. */
    var onDownloading: () -> Unit = {}

    /** Counts up when the model files change, so screens showing them look again. */
    val filesChanged = MutableStateFlow(0)

    @Synchronized
    fun download(model: AiModel) {
        val before = downloadJobs[model.id]
        if (before?.isActive == true) return
        if (models.isOwn(model)) found.value = found.value + (model.id to model)
        downloadStates.value = downloadStates.value + (model.id to AiDownload(models.partBytes(model), model.bytes))
        val job = scope.launch(Dispatchers.IO) {
            var last = 0L
            val speed = DownloadSpeed()
            try {
                // One stopped a moment ago may still be finishing the piece it was reading: waited for, so that
                // two never write to the file at once.
                before?.join()
                // Its own stopping is what stops it (not what's in the list of downloads).
                models.download(model, open = fetch, stillWanted = { isActive }) { bytes ->
                    val now = System.currentTimeMillis()
                    if (isActive && (now - last > 300 || bytes >= model.bytes)) {
                        last = now
                        val going = speed.add(now, bytes)
                        downloadStates.value = downloadStates.value +
                            (model.id to AiDownload(bytes, model.bytes, checking = bytes >= model.bytes, speed = going))
                    }
                }
                downloadStates.value = downloadStates.value - model.id
                found.value = found.value - model.id
                filesChanged.value++
                // The first model downloaded is the one used, with nothing else to do.
                if (!ready() && !model.isGuesser) settingsStore.set(settings.value.copy(source = sourceOf(model)))
                // A model comes with its guesser.
                if (!model.isGuesser) bringGuesser(model, models.file(model))
            } catch (e: ModelStore.StoppedException) {
                // Stopped: what came of it is let go too.
                models.dropPart(model)
                filesChanged.value++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w("AI", "Downloading ${model.id} failed", e)
                val why = (e as? IOException)?.message?.takeIf { it.isNotBlank() && !it.contains("Exception") } ?: tr("The download failed. Check the connection and try again.")
                downloadStates.value = downloadStates.value + (model.id to AiDownload(models.partBytes(model), model.bytes, error = why))
            }
        }
        downloadJobs[model.id] = job
        job.invokeOnCompletion { synchronized(this) { if (downloadJobs[model.id] === job) downloadJobs.remove(model.id) } }
        onDownloading()
    }

    /** Stops [model]'s download, and lets go of what it had downloaded (or what's left of one that failed). */
    @Synchronized
    fun stopDownload(model: AiModel) {
        val job = downloadJobs[model.id]
        job?.cancel()
        downloadStates.value = downloadStates.value - model.id
        found.value = found.value - model.id
        // Still running, it lets go of its part itself as it ends.
        if (job == null || job.isCompleted) models.dropPart(model)
    }

    // ---- offline dictionaries --------------------------------------------------------------------------

    /** The offline dictionaries downloaded (see Dictionaries). */
    val dictionaries = DictionaryStore(File(dev.kolib.app.storage.FilePlaces.root(context), "dictionaries"))

    /** Counts up when a dictionary is downloaded or deleted, so screens showing them look again. */
    val dictionariesChanged = MutableStateFlow(0)

    /** What [pack]'s download is known by among [downloads]. */
    fun downloadKey(pack: DictionaryPack): String = DICTIONARY + pack.id

    /** Downloads [pack] and sets it up, carrying on from where an earlier download of it stopped. */
    @Synchronized
    fun downloadDictionary(pack: DictionaryPack) {
        val key = downloadKey(pack)
        val before = downloadJobs[key]
        if (before?.isActive == true) return
        downloadStates.value = downloadStates.value + (key to AiDownload(dictionaries.partBytes(pack), pack.bytes))
        val job = scope.launch(Dispatchers.IO) {
            var last = 0L
            val speed = DownloadSpeed()
            try {
                before?.join()
                dictionaries.download(pack, open = fetch, stillWanted = { isActive }) { bytes, settingUp ->
                    val now = System.currentTimeMillis()
                    if (isActive && (now - last > 300 || bytes >= pack.bytes)) {
                        last = now
                        val going = if (settingUp) 0 else speed.add(now, bytes)
                        downloadStates.value = downloadStates.value +
                            (key to AiDownload(bytes, pack.bytes, checking = !settingUp && bytes >= pack.bytes, speed = going, settingUp = settingUp))
                    }
                }
                downloadStates.value = downloadStates.value - key
                dictionariesChanged.value++
            } catch (e: ModelStore.StoppedException) {
                dictionaries.dropPart(pack)
                dictionariesChanged.value++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w("AI", "Downloading the dictionary ${pack.id} failed", e)
                val why = (e as? IOException)?.message?.takeIf { it.isNotBlank() && !it.contains("Exception") } ?: tr("The download failed. Check the connection and try again.")
                downloadStates.value = downloadStates.value + (key to AiDownload(dictionaries.partBytes(pack), pack.bytes, error = why))
            }
        }
        downloadJobs[key] = job
        job.invokeOnCompletion { synchronized(this) { if (downloadJobs[key] === job) downloadJobs.remove(key) } }
        onDownloading()
    }

    /** Stops [pack]'s download, and lets go of what it had downloaded. */
    @Synchronized
    fun stopDictionary(pack: DictionaryPack) {
        val key = downloadKey(pack)
        val job = downloadJobs[key]
        job?.cancel()
        downloadStates.value = downloadStates.value - key
        if (job == null || job.isCompleted) dictionaries.dropPart(pack)
        dictionariesChanged.value++
    }

    fun deleteDictionary(pack: DictionaryPack) {
        stopDictionary(pack)
        dictionaries.delete(pack)
        dictionariesChanged.value++
    }

    /**
     * The models found for the user (on Hugging Face) that are being downloaded, or whose download stopped
     * with an error: by what they're known by.
     */
    val found = MutableStateFlow<Map<String, AiModel>>(emptyMap())

    /** What the settings call [model] when it's the one used. */
    fun sourceOf(model: AiModel): String = if (models.isOwn(model)) "own:" + models.ownName(models.file(model)) else "model:${model.id}"

    val downloading: Boolean get() = downloadStates.value.values.any { it.error == null }

    fun delete(model: AiModel) {
        // Its picture reader goes with it.
        model.eyes?.let { eyes ->
            stopDownload(eyes)
            models.delete(eyes)
        }
        stopDownload(model)
        if (settings.value.modelId == model.id) {
            release()
            settingsStore.set(settings.value.copy(source = ""))
        }
        models.delete(model)
        filesChanged.value++
        // Its guesser goes with it, unless another model here uses it.
        dropUnusedGuessers()
    }

    fun deleteOwn(file: File) {
        if (settings.value.ownName == models.ownName(file)) {
            release()
            settingsStore.set(settings.value.copy(source = ""))
        }
        file.delete()
        filesChanged.value++
        dropUnusedGuessers()
    }

    // ---- the model in use ----------------------------------------------------------------------------

    /** The file of the model chosen, if it's one on the device and it's here. */
    fun modelFile(s: AiSettings): File? =
        s.modelId?.let { id -> AiModels.byId(id)?.takeIf { models.installed(it) }?.let { models.file(it) } }
            ?: s.ownName?.let { models.ownFile(it).takeIf { f -> f.isFile } }

    /** What lets the model chosen look at pictures, where it can: KoLib's own models each have a picture reader to download. */
    fun eyesFor(s: AiSettings = settings.value): AiModel? = if (s.usesServer || !onDevice) null else AiModels.byId(s.modelId)?.eyes

    /** The picture reader's file, where it's been downloaded. */
    fun eyesFile(s: AiSettings = settings.value): File? = eyesFor(s)?.takeIf { models.installed(it) }?.let { models.file(it) }

    /** There's a model to ask: one chosen that's on the device (and can run here), or a server filled in. */
    fun ready(s: AiSettings = settings.value): Boolean =
        if (s.usesServer) s.serverAddress.isNotBlank() && s.serverModel.isNotBlank() else onDevice && modelFile(s) != null

    /** What's answering, by name, for the screen. */
    fun name(s: AiSettings = settings.value): String = when {
        s.usesServer -> s.serverModel.ifBlank { tr("Your server") }
        s.modelId != null -> AiModels.byId(s.modelId)?.name.orEmpty()
        s.ownName != null -> s.ownName.orEmpty()
        else -> ""
    }

    /** What the screen says while the model's being made ready. */
    fun readying(s: AiSettings = settings.value): String = tr("Getting {0} ready…", name(s))

    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "kolib-ai").apply { isDaemon = true } }.asCoroutineDispatcher()
    @Volatile
    private var engine: AiEngine? = null
    private var engineFor: List<String>? = null
    private var engineFile: File? = null
    // Counts the times guessing ahead's been let try again (see retryGuessing): the model's opened again with it.
    @Volatile
    private var guessTries = 0

    /**
     * What the open model depends on: which it is (or which server), and what runs it, and how it guesses ahead. The
     * rest of the settings (the character, its instructions, looking things up online) change nothing about it, so it
     * isn't opened again for them.
     */
    private fun engineKey(s: AiSettings, guesser: File? = guesserFile(s)) =
        listOf(s.source, s.serverAddress, s.serverKey, s.serverModel, s.hardware, s.guessAhead.toString(), guesser?.path.orEmpty(), guessTries.toString())

    // ---- guessing ahead ------------------------------------------------------------------------------

    private val headers = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, GgufHeader?>>()

    /** What the model file [file] says of itself at its start: read once (and again if the file changes). Null if it can't be read. */
    fun headerOf(file: File): GgufHeader? {
        val stamp = file.length() * 31 + file.lastModified()
        headers[file.path]?.let { (was, header) -> if (was == stamp) return header }
        val header = runCatching { GgufHeader.read(file) }.getOrNull()
        headers[file.path] = stamp to header
        return header
    }

    /**
     * The guesser for the model in [file] ([model], if it's one of KoLib's own; see AiModels.guessers): whether or not
     * it's been downloaded. None for a model with its guesser in its file, or one there's none for. Reads the file's
     * start for any but KoLib's own, so not on the screen's thread.
     */
    fun guesserFor(model: AiModel?, file: File?): AiModel? {
        if (model != null && !models.isOwn(model)) return AiModels.guesserOf(model)
        return file?.takeIf { it.isFile }?.let { headerOf(it) }?.let { AiModels.guesserFor(it) }
    }

    /** The guesser for the model chosen in [s], whether or not it's been downloaded (see [guesserFor]). */
    fun guesserOf(s: AiSettings = settings.value): AiModel? =
        if (s.usesServer || !onDevice) null else guesserFor(AiModels.byId(s.modelId), modelFile(s))

    /** Whether the model chosen in [s] has its guesser in its own file. */
    fun guesserInFile(s: AiSettings = settings.value): Boolean =
        !s.usesServer && onDevice && modelFile(s)?.let { headerOf(it) }?.hasGuesser == true

    /**
     * The guesser opened with the model chosen in [s]: where guessing ahead is on, the model has one, it's been
     * downloaded, and there's memory for both.
     */
    fun guesserFile(s: AiSettings = settings.value): File? {
        if (!s.guessAhead) return null
        val guesser = guesserOf(s)?.takeIf { models.installed(it) } ?: return null
        val file = modelFile(s) ?: return null
        if (!AiModels.roomForGuesser(ModelSearch.held(file.length(), file.name), guesser, memory)) return null
        return models.file(guesser)
    }

    /**
     * Whether guessing ahead was slower for the model chosen in [s] on what runs it, so it doesn't guess (see
     * SpeedStore.guessingSlower).
     */
    fun guessingSlower(s: AiSettings = settings.value): Boolean {
        if (s.usesServer || !onDevice) return false
        val file = modelFile(s) ?: return false
        val runner = runningOnNow.value?.takeIf { engineFile == file } ?: Runners.wanted(s.hardware, speeds.get(file))
        return speeds.guessingSlower(file, runner)
    }

    /** Lets every model guess ahead again that it was slower for; the model's opened again to. */
    fun retryGuessing() {
        speeds.retryGuessing()
        guessTries++
    }

    /** After an answer: where the model stopped guessing as that was slower, it doesn't guess from now on. */
    private fun checkGuessing(l: LocalEngine) {
        if (guessingNow.value == Guessing.NONE || l.guessing) return
        guessingNow.value = Guessing.NONE
        if (l.guessingSlower) engineFile?.let { speeds.markGuessingSlower(it, l.runner) }
    }

    /**
     * Downloads the guesser for the model [model] (in [file]) that's just come, where guessing ahead is on and it has
     * one that isn't here yet: so a model comes with its guesser.
     */
    private fun bringGuesser(model: AiModel, file: File) {
        if (!settings.value.guessAhead) return
        val guesser = guesserFor(model, file) ?: return
        if (models.installed(guesser) || downloadStates.value[guesser.id] != null) return
        if (!AiModels.roomForGuesser(ModelSearch.held(file.length(), file.name), guesser, memory)) return
        download(guesser)
    }

    /** Deletes the guessers no model here has any use for now. */
    private fun dropUnusedGuessers() {
        scope.launch(Dispatchers.IO) {
            val used = (AiModels.all.filter { models.installed(it) }.mapNotNull { AiModels.guesserOf(it) } +
                models.own().mapNotNull { guesserFor(null, it) }).map { it.id }.toSet()
            var dropped = false
            for (guesser in AiModels.guessers) {
                if (guesser.id in used) continue
                if (models.installed(guesser) || models.partBytes(guesser) > 0 || downloadStates.value.containsKey(guesser.id)) {
                    stopDownload(guesser)
                    models.delete(guesser)
                    dropped = true
                }
            }
            if (dropped) filesChanged.value++
        }
    }

    private val guessingNow = MutableStateFlow(Guessing.NONE)
    /** What the model that's open now guesses ahead with. */
    val guessing: StateFlow<Guessing> = guessingNow
    private var uses = 0L

    private val state = MutableStateFlow(State.IDLE)
    /** What the model is doing now: nothing, being opened, or answering. */
    val busy: StateFlow<State> = state

    /** How fast each model ran on the processor and the graphics chip, where that's been tested. */
    val speeds = SpeedStore(context)

    private val testingNow = MutableStateFlow(false)
    /** A model is being run on the processor and then on the graphics chip, to find which is quicker (see [testSpeed]). */
    val testing: StateFlow<Boolean> = testingNow

    /** A speed test under way ([step] how far it's got), or done ([done]; [failed] if it couldn't finish), till it's been seen. */
    data class SpeedTest(val step: TestStep = TestStep.CPU_OPEN, val done: Boolean = false, val failed: Boolean = false)

    private val speedTestNow = MutableStateFlow<SpeedTest?>(null)
    /** The speed test under way, or done and not yet seen: null with none. */
    val speedTest: StateFlow<SpeedTest?> = speedTestNow

    private val chipsFound = lazy { if (onDevice) runCatching { findAccelerators() }.getOrDefault(emptyList()) else emptyList() }

    /**
     * The chips on this device that models can run on besides the processor (its graphics chip, and a Snapdragon's AI
     * chip): none if there aren't any. Finding them loads the AI's libraries, so not on the screen's thread (see [findChips]).
     */
    val chips: List<Chip> by chipsFound

    /** [chips], where they've been looked for already: null where they haven't. */
    val chipsIfFound: List<Chip>? get() = if (chipsFound.isInitialized()) chipsFound.value else null

    /** [chips], found off the screen's thread. */
    suspend fun findChips(): List<Chip> = withContext(Dispatchers.Default) { chips }

    private val runningOnNow = MutableStateFlow<Runner?>(null)
    /** What the model that's open runs on; null with none open (or a server answering). */
    val runningOn: StateFlow<Runner?> = runningOnNow

    /** How fast the last answer was read and written, in tokens a second (null where it was too short to tell), by the model ([source]) that wrote it. */
    data class LastSpeeds(val source: String, val read: Float?, val wrote: Float?)

    private val lastSpeedsNow = MutableStateFlow<LastSpeeds?>(null)
    /** How fast the last answer was, and which model wrote it. */
    val lastSpeeds: StateFlow<LastSpeeds?> = lastSpeedsNow

    private val heldNow = MutableStateFlow(false)
    /** A model on this device is open: held in memory, which it takes a good share of, until it's let go. */
    val held: StateFlow<Boolean> = heldNow

    /**
     * Let go of on purpose ([unload]), to save memory and battery: nothing opens it again by itself (reading ahead,
     * notes on a book) until something's asked of it.
     */
    @Volatile
    var resting = false
        private set

    enum class State { IDLE, OPENING, ANSWERING }

    /** How many tokens the model on this device is opened to hold: more where there's the memory for it. */
    private fun contextFor(): Int = when {
        memory >= 10_500_000_000L -> 12288
        memory >= 7_000_000_000L -> 8192
        memory >= 5_000_000_000L -> 6144
        else -> 4096
    }

    /** On the worker thread: the engine for what's chosen now, opened if it isn't yet. */
    private fun open(): AiEngine {
        val s = settings.value
        // One the AI chip stopped answering for is opened afresh.
        engine?.let { if (engineFor == engineKey(s) && (it as? LocalEngine)?.lost != true) return it }
        closeNow()
        if (!ready(s)) throw AiException(tr("Choose an AI model first."))
        state.value = State.OPENING
        val guesser = if (s.usesServer) null else guesserFile(s)
        val made = if (s.usesServer) openServer(s) else {
            onHolding(true)
            try {
                val file = modelFile(s)!!
                openLocal?.invoke(file, contextFor()) ?: Runners.open(context, file, contextFor(), s.hardware, speeds, s.guessAhead, guesser)
            } catch (e: Throwable) {
                onHolding(false)
                throw e
            }
        }
        engine = made
        engineFor = engineKey(s, guesser)
        engineFile = if (s.usesServer) null else modelFile(s)
        heldNow.value = !s.usesServer
        runningOnNow.value = (made as? LocalEngine)?.runner
        guessingNow.value = (made as? LocalEngine)?.guessesWith ?: Guessing.NONE
        return made
    }

    /** What the model is doing for whom: answering what was asked, reading ahead of a question, or work in the background. */
    private enum class Kind { ASKED, AHEAD, BACKGROUND }

    private val lock = Any()
    private var running: Kind? = null
    /** Things asked that are waiting for the model. */
    private val waiting = AtomicInteger(0)
    /** When something was last asked or read ahead: work in the background waits for a quiet spell. */
    @Volatile
    private var lastAsked = 0L

    /**
     * Makes way for something asked: reading ahead stops at its next step (what it read stays read), and work in
     * the background is stopped, to be done again later. Reading ahead [forAhead] only stops work in the background.
     */
    private fun makeWay(forAhead: Boolean) {
        synchronized(lock) {
            when (running) {
                Kind.AHEAD -> engine?.yieldAhead()
                Kind.BACKGROUND -> engine?.stop()
                Kind.ASKED, null -> {}
            }
        }
    }

    private fun startOf(kind: Kind) {
        synchronized(lock) { running = kind }
        // Only what's asked goes at full speed: reading ahead and work in the background go gently, so the device
        // stays smooth to use while they go on.
        engine?.gentle(kind != Kind.ASKED)
        watching
        engine?.warmth(warmth())
    }

    /**
     * How warm the device is, for the model to go easier as it warms (see [Warmth]): always cool when the user has
     * turned that off.
     */
    fun warmth(): Warmth = if (settings.value.easeWhenWarm) runCatching(readWarmth).getOrDefault(Warmth.COOL) else Warmth.COOL

    /** Once the model's first used: what it's doing takes up the change each time the device warms or cools. */
    private val watching: Unit by lazy {
        runCatching {
            watchWarmth {
                val now = warmth()
                // Only while it's at work: then it isn't let go of before this is done.
                synchronized(lock) { if (running != null) engine?.warmth(now) }
            }
        }.onFailure { AppLog.w("AI", "Can't hear how warm the device is", it) }
        Unit
    }

    private fun endOf(mine: Long) {
        synchronized(lock) { running = null }
        state.value = State.IDLE
        settle(mine)
    }

    /**
     * Whether the model is kept open though nothing's been asked of it a while (the user wants it ready, and KoLib
     * is in sight).
     */
    var keepOpen: () -> Boolean = { false }

    /** Lets go of the model if nothing's asked of it for a while, unless it's kept open: after work, and as KoLib goes out of sight. */
    fun settle(mine: Long = uses) {
        scope.launch {
            // With memory to spare, it's kept a while longer: opening it again is the slowest part of an answer.
            delay(if (memory >= 7_000_000_000L) IDLE_MS * 2 else IDLE_MS)
            withContext(worker) { if (uses == mine && !keepOpen()) closeNow() }
        }
    }

    /** How much is taken up by downloads that were stopped or failed part-way, and aren't going on. */
    fun unfinishedBytes(): Long = synchronized(this) {
        models.parts().filter { f -> downloadJobs.keys.none { f.name == "$it.gguf.part" } }.sumOf { it.length() }
    }

    /** Lets go of those. */
    fun dropUnfinished() = synchronized(this) {
        models.parts().filter { f -> downloadJobs.keys.none { f.name == "$it.gguf.part" } }.forEach { it.delete() }
        downloadStates.value = downloadStates.value.filterValues { it.error == null }
        filesChanged.value++
    }

    /** Runs [work] on [e] where cancelling the coroutine stops the model writing. */
    private suspend fun <T> stoppable(e: AiEngine, work: (AiEngine) -> T): T = coroutineScope {
        val done = AtomicBoolean(false)
        // Run wherever it's woken: it stops the model the moment what asked is cancelled, and it's let go of the moment
        // the work's done, with no waiting for a free thread (when the background ones are busy, the answer would
        // seem to go on after its last word).
        e.begin()
        val stopper = launch(Dispatchers.Unconfined) {
            // All of it: an answer that uses tools is several, and a stop while a tool's at work stops the rest too.
            try { awaitCancellation() } finally { if (!done.get()) e.cancel() }
        }
        try { work(e) } finally {
            done.set(true)
            stopper.cancel()
        }
    }

    // ---- finding passages by meaning -----------------------------------------------------------------

    /** The meaning model, while it's open (on the worker only), and how long its lists of numbers are. */
    private var embedder = 0L
    private var embedderSize = 0

    /** Whether a book's passages are found by meaning: it's turned on, and its model is here. */
    fun meaningReady(s: AiSettings = settings.value): Boolean = s.meaning && onDevice && models.installed(AiModels.meaning)

    /**
     * On the worker (in [use], say): [texts]' lists of numbers, cut short (see [Meaning.cut]), opening the meaning
     * model if it isn't open. Null where it isn't ready or fails.
     */
    fun embedHere(texts: List<String>): List<FloatArray>? {
        if (texts.isEmpty() || !meaningReady()) return null
        // It can be the first thing here to use the AI's library, before any model's been opened: loaded first.
        if (!LlamaNative.available(context)) return null
        return try {
            if (embedder == 0L) {
                // Mostly at work in the background, as a book's read: the threads writing has, not every core.
                embedder = LlamaNative.embedderLoad(models.file(AiModels.meaning).absolutePath, Device.threads())
                if (embedder == 0L) {
                    AppLog.w("AI", "The meaning model couldn't be opened: ${String(LlamaNative.loadError(), Charsets.UTF_8)}")
                    return null
                }
                embedderSize = LlamaNative.embedderSize(embedder)
            }
            val all = LlamaNative.embed(embedder, texts.map { it.toByteArray(Charsets.UTF_8) }.toTypedArray()) ?: return null
            if (embedderSize <= 0 || all.size < texts.size * embedderSize) return null
            texts.indices.map { i -> Meaning.cut(all.copyOfRange(i * embedderSize, (i + 1) * embedderSize)) }
        } catch (e: LinkageError) {
            // Never a reason to close KoLib: finding passages by meaning is only a help.
            AppLog.w("AI", "The meaning model can't be used here", e)
            null
        }
    }

    /** What [embedInBackground] found: the lists, or that the worker was wanted, or that it can't. */
    sealed class Embedded {
        class Done(val vectors: List<FloatArray>) : Embedded()
        object Busy : Embedded()
        object Failed : Embedded()
    }

    /** [texts]' lists of numbers, worked out when nothing's waiting for the model: for indexing a book as it's read. */
    suspend fun embedInBackground(texts: List<String>): Embedded = withContext(worker) {
        if (waiting.get() > 0 || resting) return@withContext Embedded.Busy
        val mine = ++uses
        try {
            embedHere(texts)?.let { Embedded.Done(it) } ?: Embedded.Failed
        } finally {
            settle(mine)
        }
    }

    private fun closeEmbedder() {
        if (embedder != 0L) {
            LlamaNative.embedderUnload(embedder)
            embedder = 0L
        }
    }

    // ---- what the model has read, kept between openings ---------------------------------------------

    /** Where what a model had read is kept, so it needn't read it all again: by model, and by conversation. */
    private val keptDir = File(context.cacheDir, "ai-read")

    /** The conversation the open model holds read (a book's chat, the library's); null for anything else. */
    private var heldFor: String? = null

    /** The file what the open model read for [place] is kept in: by the model, what runs it, and how much it holds. */
    private fun keptFile(place: String): File? {
        val model = modelFile(settings.value) ?: return null
        val runner = (engine as? LocalEngine)?.runner?.name ?: "any"
        val key = "${model.name}|${model.length()}|$runner|${contextFor()}|$place|${dev.kolib.app.BuildConfig.VERSION_CODE}"
        val hash = java.security.MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(keptDir, hash.take(24) + ".bin")
    }

    /**
     * Keeps what the open model holds read for its conversation, where there's enough of it to be worth keeping,
     * so that coming back to it the model takes it up at once instead of reading it again.
     */
    private fun keepRead() {
        val e = engine ?: return
        val place = heldFor ?: return
        if (e.heldTokens < KEEP_FROM) return
        val file = keptFile(place) ?: return
        keptDir.mkdirs()
        if (keptDir.usableSpace < KEEP_SPARE) return
        val part = File(file.path + ".part")
        val started = System.currentTimeMillis()
        if (e.keep(part) && part.renameTo(file)) {
            AppLog.i("AI", "Kept what was read (${e.heldTokens} tokens, ${file.length() / 1_000_000} MB) in ${System.currentTimeMillis() - started} ms")
            trimKept()
        } else {
            part.delete()
        }
    }

    /** Takes up what was kept for [place], if anything was. */
    private fun takeUp(e: AiEngine, place: String) {
        val file = keptFile(place)?.takeIf { it.isFile } ?: return
        val started = System.currentTimeMillis()
        if (e.restore(file)) {
            file.setLastModified(System.currentTimeMillis())
            AppLog.i("AI", "Took up what was read before (${e.heldTokens} tokens) in ${System.currentTimeMillis() - started} ms")
        } else {
            file.delete()
        }
    }

    /** Only the last few kept, and no more than so much of the device's storage. */
    private fun trimKept() {
        var total = 0L
        (keptDir.listFiles { f -> f.name.endsWith(".bin") } ?: return).sortedByDescending { it.lastModified() }.forEachIndexed { i, f ->
            total += f.length()
            if (i >= KEEP_MOST || total > KEEP_BYTES) f.delete()
        }
    }

    /**
     * The open model is to work for the conversation at [place] (null: none worth keeping, like notes on a book):
     * coming from another, what it read for that one is kept, and what was kept for this one is taken up.
     */
    private fun arrive(e: AiEngine, place: String?) {
        if (place == heldFor && place != null) return
        if (heldFor != null) keepRead()
        heldFor = place
        if (place != null) takeUp(e, place)
    }

    /** Forgets everything kept of what models read. */
    fun forgetKept() {
        scope.launch(worker) { keptDir.listFiles()?.forEach { it.delete() } }
    }

    /**
     * Does [work] with the model, off the main thread, after anything already asked; reading ahead and work in the
     * background make way for it. Cancelling the coroutine stops the model writing. Throws [AiException] if the
     * model can't be made ready. [place] names the conversation it's for (see [arrive]), where there is one.
     */
    suspend fun <T> use(place: String? = null, work: (AiEngine) -> T): T {
        resting = false
        waiting.incrementAndGet()
        val counted = AtomicBoolean(true)
        lastAsked = System.currentTimeMillis()
        makeWay(forAhead = false)
        try {
            return withContext(worker) {
                if (counted.getAndSet(false)) waiting.decrementAndGet()
                val mine = ++uses
                try {
                    val e = open()
                    arrive(e, place)
                    state.value = State.ANSWERING
                    startOf(Kind.ASKED)
                    val source = settings.value.source
                    stoppable(e, work).also {
                        (e as? LocalEngine)?.let { l ->
                            lastSpeedsNow.value = LastSpeeds(source, l.readSpeed, l.writeSpeed)
                            checkGuessing(l)
                        }
                    }
                } finally {
                    lastAsked = System.currentTimeMillis()
                    endOf(mine)
                }
            }
        } finally {
            if (counted.getAndSet(false)) waiting.decrementAndGet()
        }
    }

    /**
     * Reads ahead (see [AiEngine.prefill]) what [build] makes for the model, when nothing is waiting for it, opening
     * it if it isn't yet: done while the reader is typing a question, so then only the question is left to read.
     * Anything asked meanwhile goes first; work in the background makes way for it, and so does reading ahead
     * asked for before.
     */
    fun warm(place: String? = null, build: (AiEngine) -> List<AiMessage>) = warmWith(place) { e -> build(e) to emptyList() }

    /** Like [warm], for a conversation the model will be offered tools in: what [build] makes, and the tools. */
    fun warmWith(place: String? = null, build: (AiEngine) -> Pair<List<AiMessage>, List<AiTool>>) {
        // Not while the device is hot: the question may never come, and it's work that can wait for it.
        if (!ready() || resting || warmth() == Warmth.HOT) return
        lastAsked = System.currentTimeMillis()
        makeWay(forAhead = true)
        scope.launch(worker) {
            if (waiting.get() > 0) return@launch
            val mine = ++uses
            try {
                val e = open()
                if (waiting.get() > 0) return@launch
                arrive(e, place)
                val (messages, tools) = build(e)
                if (messages.isEmpty() || waiting.get() > 0) return@launch
                startOf(Kind.AHEAD)
                e.prefill(messages, tools)
            } catch (e: AiException) {
                // Nothing to read ahead with: the question will say why when it's asked.
            } finally {
                lastAsked = System.currentTimeMillis()
                endOf(mine)
            }
        }
    }

    /**
     * Does [work] with the model when nothing else wants it, for work that can be done again later (notes on a
     * book): anything asked, or read ahead, meanwhile stops it. Null, without doing it, when something is waiting.
     * Cancelling the coroutine stops it too. Throws [AiException] if the model can't be made ready.
     */
    suspend fun <T> background(work: (AiEngine) -> T): T? = withContext(worker) {
        if (waiting.get() > 0 || resting || warmth() != Warmth.COOL) return@withContext null
        val mine = ++uses
        try {
            val e = open()
            if (waiting.get() > 0) return@withContext null
            arrive(e, null)
            startOf(Kind.BACKGROUND)
            stoppable(e, work)
        } finally {
            endOf(mine)
        }
    }

    /** How long since anything was asked of the model or read ahead: what work in the background waits for. */
    fun quietFor(now: Long = System.currentTimeMillis()): Long = now - lastAsked

    /** Whether the model is doing anything, or something is waiting for it. */
    val working: Boolean get() = synchronized(lock) { running != null } || waiting.get() > 0

    private fun closeNow() {
        closeEmbedder()
        val was = engine ?: return
        // What it read is kept, to take up when it's opened again.
        runCatching { keepRead() }.onFailure { AppLog.w("AI", "What was read couldn't be kept", it) }
        heldFor = null
        was.close()
        engine = null
        engineFor = null
        engineFile = null
        heldNow.value = false
        runningOnNow.value = null
        guessingNow.value = Guessing.NONE
        onHolding(false)
    }

    /**
     * Tests how fast the model chosen runs, now: on the processor and then on the graphics chip, whatever's chosen to
     * run it (Automatic goes by it). It's left open as what's chosen has it. How far it's got is in [speedTest], till
     * [speedTestSeen].
     */
    fun testSpeed() {
        val s = settings.value
        val file = modelFile(s) ?: return
        if (speedTestNow.value?.done == false) return
        resting = false
        speedTestNow.value = SpeedTest()
        scope.launch(worker) {
            closeNow()
            val mine = ++uses
            testingNow.value = true
            state.value = State.OPENING
            onHolding(true)
            try {
                val step: (TestStep) -> Unit = { speedTestNow.value = SpeedTest(it) }
                val made = testLocal?.invoke(file, contextFor(), s.hardware, step) ?: Runners.test(context, file, contextFor(), s.hardware, speeds, step)
                engine = made
                // Tested (and opened) without guessing ahead: where that's wanted, it's opened again with it for the next answer.
                engineFor = if (s.guessAhead) engineKey(s) + "tested" else engineKey(s)
                engineFile = file
                heldNow.value = true
                runningOnNow.value = (made as? LocalEngine)?.runner
                speedTestNow.value = SpeedTest(TestStep.READY, done = true)
            } catch (e: Throwable) {
                AppLog.w("AI", "The speed test couldn't finish", e)
                onHolding(false)
                speedTestNow.value = SpeedTest(speedTestNow.value?.step ?: TestStep.CPU_OPEN, done = true, failed = true)
            } finally {
                testingNow.value = false
                endOf(mine)
            }
        }
    }

    /** The speed test's result has been seen: it's put away. */
    fun speedTestSeen() {
        if (speedTestNow.value?.done == true) speedTestNow.value = null
    }

    /** Told as a model on the device is opened (true) and as it's let go (false): it's held in memory in between. */
    var onHolding: (Boolean) -> Unit = {}

    /** Lets go of the model now (the app is short of memory, or another model was chosen). */
    fun release() {
        scope.launch(worker) { closeNow() }
    }

    /**
     * Lets go of the model now, asked to, to free its memory and save battery: reading ahead and notes being written
     * stop (an answer being written is finished first), and it isn't opened again until something's asked of it.
     */
    fun unload() {
        resting = true
        makeWay(forAhead = false)
        scope.launch(worker) { closeNow() }
    }

    companion object {
        /** What a dictionary's download is known by among the downloads, before its id. */
        const val DICTIONARY = "dictionary:"
        private const val IDLE_MS = 4 * 60_000L
        /** What a model has read is kept from this many tokens: less is soon read again. */
        private const val KEEP_FROM = 600
        /** At most so many conversations' reading kept, and so much storage taken. */
        private const val KEEP_MOST = 4
        private const val KEEP_BYTES = 900_000_000L
        /** Not kept where it would leave the device less free storage than this. */
        private const val KEEP_SPARE = 1_500_000_000L
    }
}
