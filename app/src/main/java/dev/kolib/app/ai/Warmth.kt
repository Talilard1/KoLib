package dev.kolib.app.ai

import android.content.Context
import android.os.Build
import android.os.PowerManager

/**
 * How warm the device is, as Android tells it, for the AI to go easier as it warms: warm, it reads with fewer of the
 * processor's cores and puts off book notes and reading ahead; hot, it writes with half its cores and rests a moment
 * after each word, so the device can cool (see AiHub's warmth).
 */
enum class Warmth {
    COOL, WARM, HOT;

    companion object {
        /**
         * From Android's thermal status ([PowerManager]'s THERMAL_STATUS_: 0 none, 1 light, 2 moderate, 3 severe on)
         * and, where it's told, how close the device is to slowing itself down to cool ([headroom]: 1 is there).
         */
        fun of(status: Int, headroom: Float = Float.NaN): Warmth = when {
            status >= SEVERE || (!headroom.isNaN() && headroom >= 1f) -> HOT
            status >= LIGHT || (!headroom.isNaN() && headroom >= WARM_HEADROOM) -> WARM
            else -> COOL
        }

        private const val LIGHT = 1
        private const val SEVERE = 3

        /** How close to slowing itself down a device is when it counts as warm (a little before it does). */
        const val WARM_HEADROOM = 0.85f

        /** Android asks that headroom isn't asked for more than once a second; it's asked for at most this often. */
        private const val HEADROOM_EVERY_MS = 5_000L

        @Volatile private var headroomAt = 0L
        @Volatile private var lastHeadroom = Float.NaN

        /** How warm [context]'s device is now. */
        fun now(context: Context): Warmth {
            val power = context.getSystemService(PowerManager::class.java) ?: return COOL
            val status = runCatching { power.currentThermalStatus }.getOrDefault(0)
            return of(status, headroom(power))
        }

        /** Calls [changed] each time Android says the device has warmed or cooled, for as long as KoLib runs. */
        fun watch(context: Context, changed: () -> Unit) {
            val power = context.getSystemService(PowerManager::class.java) ?: return
            power.addThermalStatusListener(context.mainExecutor) { changed() }
        }

        /** How close to slowing itself down the device will be in ten seconds: NaN where Android doesn't say. */
        private fun headroom(power: PowerManager): Float {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Float.NaN
            val now = System.currentTimeMillis()
            if (now - headroomAt >= HEADROOM_EVERY_MS) {
                headroomAt = now
                lastHeadroom = runCatching { power.getThermalHeadroom(10) }.getOrDefault(Float.NaN)
            }
            return lastHeadroom
        }
    }
}
