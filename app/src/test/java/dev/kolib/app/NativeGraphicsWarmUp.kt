package dev.kolib.app

import android.graphics.Bitmap
import java.nio.ByteBuffer

/**
 * Gets Robolectric's drawing library ready on the test's own thread, before a test hands pictures to the app.
 *
 * The library looks up Java's buffer classes once, the first time it's handed a buffer. In the comics tour test that
 * first time sometimes failed and stopped the whole test process ("Class not found: java/nio/FloatBuffer"), most likely
 * because it came while the image decoder was turning down a comic's stray "._page1.jpg". Doing it here first, with
 * nothing else going on, means it's already done by then.
 */
object NativeGraphicsWarmUp {
    private val names = listOf(
        "java.io.FileDescriptor", "java.lang.ref.Reference", "java.lang.String", "java.nio.Buffer", "java.nio.ByteBuffer",
        "java.nio.CharBuffer", "java.nio.ShortBuffer", "java.nio.IntBuffer", "java.nio.LongBuffer", "java.nio.FloatBuffer",
        "java.nio.DoubleBuffer",
    )

    fun now() {
        // Known to the test's class loader and the system's, so a later look-up finds them without loading anything.
        for (loader in listOf(NativeGraphicsWarmUp::class.java.classLoader, ClassLoader.getSystemClassLoader())) {
            for (name in names) runCatching { Class.forName(name, false, loader) }
        }
        // Handing the drawing library a buffer makes it look the classes up now.
        runCatching {
            val b = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            b.copyPixelsToBuffer(ByteBuffer.allocate(4))
            b.copyPixelsFromBuffer(ByteBuffer.allocateDirect(4))
            b.recycle()
        }
    }
}
