package dev.kolib.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Keeping KoLib up to date from its releases on GitHub: looks for a newer version (when the app starts, once
 * a day, unless that's turned off; or when asked), and with the user's say-so hands its download to the
 * browser. KoLib doesn't install apps itself (Play Protect warns about apps that can): the browser downloads
 * the file, and opening it there installs it over this one.
 */
class Updater(
    private val context: Context,
    private val scope: CoroutineScope,
    /** The version that's installed. */
    val installed: String = versionOf(context),
    private val abis: List<String> = Build.SUPPORTED_ABIS.toList(),
    private val fetch: (String) -> String = Updates::get,
    /** Opens a web address in the browser; false when nothing could. */
    private val browse: (String) -> Boolean = { browse(context, it) },
    /** Whether looking by itself is allowed here at all (not where tests run). */
    private val canLookAlone: Boolean = Build.FINGERPRINT != "robolectric" && dev.kolib.app.BuildConfig.BUILD_TYPE != "preview",
) {
    sealed interface State {
        data object Idle : State
        /** Looking, because the user asked. */
        data object Checking : State
        /** Asked, and there's nothing newer. */
        data object UpToDate : State
        /** Asked, and GitHub couldn't be reached. */
        data object Unreachable : State
        data class Available(val release: Release) : State
        /** Its download was handed to the browser. */
        data class Downloading(val release: Release) : State
        /** No browser could open its download. */
        data class Failed(val release: Release, val message: String) : State
    }

    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    /** Looking for a newer version by itself when the app starts. */
    var auto: Boolean
        get() = prefs.getBoolean("auto", true)
        set(value) = prefs.edit().putBoolean("auto", value).apply()

    /** When the app starts: looks if it's allowed to and hasn't for most of a day. A newer version is offered; anything else is kept quiet. */
    fun lookIfDue(now: Long = System.currentTimeMillis()) {
        // Downloads kept by earlier versions, which downloaded updates themselves: not needed any more.
        if (_state.value == State.Idle) runCatching { File(context.cacheDir, "updates").takeIf { it.exists() }?.deleteRecursively() }
        if (!canLookAlone || !auto || _state.value != State.Idle) return
        if (now - prefs.getLong("lookedAt", 0L) < DAY * 3 / 4) return
        look(asked = false, now = now)
    }

    /** The user asked: looks now, and says what it finds either way. */
    fun lookNow() = look(asked = true, now = System.currentTimeMillis())

    private fun look(asked: Boolean, now: Long) {
        if (job?.isActive == true) return
        if (asked) _state.value = State.Checking
        job = scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { Updates.parse(fetch(Updates.LATEST), abis) } }
            val release = found.getOrNull()
            if (found.isSuccess) prefs.edit().putLong("lookedAt", now).apply()
            _state.value = when {
                found.isFailure -> {
                    AppLog.w("Update", "Couldn't look for a newer version", found.exceptionOrNull())
                    if (asked) State.Unreachable else State.Idle
                }
                release == null || !Updates.isNewer(release.version, installed) -> if (asked) State.UpToDate else State.Idle
                // One the user said to pass over is only offered when they ask.
                !asked && prefs.getString("skipped", null) == release.version -> State.Idle
                else -> State.Available(release)
            }
        }
    }

    /** Not now, or done: it's offered again the next time it's looked for. */
    fun dismiss() {
        _state.value = State.Idle
    }

    /** Not this version at all: it isn't offered again, until asked for. */
    fun skip(release: Release) {
        prefs.edit().putString("skipped", release.version).apply()
        _state.value = State.Idle
    }

    /** Hands [release]'s download for this device to the browser (or its page, when it has none for this device). */
    fun update(release: Release) {
        val url = release.apkUrl ?: release.page
        _state.value = if (browse(url)) {
            State.Downloading(release)
        } else {
            AppLog.w("Update", "No browser could open the download")
            State.Failed(release, tr("No browser could open the download. Install a web browser and try again."))
        }
    }

    /** Opens [release]'s page on GitHub, where all its files are. */
    fun openPage(release: Release): Boolean = browse(release.page)

    companion object {
        private const val DAY = 24L * 60 * 60 * 1000

        fun versionOf(context: Context): String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

        /** Opens [url] in the browser. */
        fun browse(context: Context, url: String): Boolean = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }
}
