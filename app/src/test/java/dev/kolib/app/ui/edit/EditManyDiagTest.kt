package dev.kolib.app.ui.edit

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.widthIn
import dev.kolib.app.TestLanguage
import dev.kolib.app.ui.components.AlertDialog
import dev.kolib.app.ui.theme.AppSurface
import dev.kolib.app.ui.theme.ThemeChoice
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Temporary: which part of the number window keeps laying itself out again at a phone's width. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditManyDiagTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun setUp() = TestLanguage.apply()

    private fun windows(): List<View> = runCatching {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        val field = global.getDeclaredField("mViews").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(instance) as List<View>).toList()
    }.getOrElse { emptyList() }

    private fun composeViews(v: View, out: MutableList<View>) {
        if (v.javaClass.name.endsWith("AndroidComposeView")) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) composeViews(v.getChildAt(i), out)
    }

    private val show = mutableStateOf(false)

    private fun check(name: String, traces: Boolean = false, dialog: @Composable () -> Unit) {
        compose.setContent { AppSurface(ThemeChoice.SYSTEM) { if (show.value) dialog() } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        show.value = true
        Snapshot.sendApplyNotifications()
        for (step in 0 until 8) {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idle()
        }
        val writes = mutableListOf<String>()
        val seen = LinkedHashMap<String, Int>()
        val observer = Snapshot.registerGlobalWriteObserver { state ->
            writes += state.toString().take(100)
            if (traces && seen.size < 6) {
                val t = Throwable().stackTrace.drop(1).filter { it.className.startsWith("androidx.compose") || it.className.startsWith("dev.kolib") }
                    .take(30).joinToString("\n    ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
                seen[t] = (seen[t] ?: 0) + 1
            }
        }
        var pending = false
        var size = ""
        for (round in 0 until 6) {
            writes.clear()
            shadowOf(Looper.getMainLooper()).idle()
            val roots = windows().flatMap { w -> mutableListOf<View>().also { composeViews(w, it) } }
            pending = roots.any { (it as? ViewRootForTest)?.hasPendingMeasureOrLayout == true }
            size = roots.joinToString { "${it.width}x${it.height}" }
            roots.forEach { v -> if ((v as? ViewRootForTest)?.hasPendingMeasureOrLayout == true) v.requestLayout() }
        }
        observer.dispose()
        println("DIAG $name ${if (pending) "KEEPS GOING" else "settled"} sizes=$size lastWrites=${writes.size} ${writes.take(6)}")
        seen.entries.forEachIndexed { i, (t, n) -> println("DIAG $name trace$i x$n\n    $t") }
    }

    @Composable
    private fun Number(
        title: Boolean = true, caption: Boolean = true, row: Boolean = true, label: Boolean = true, keyboard: Boolean = true,
        error: Boolean = true, material: Boolean = false, ownWidth: Boolean = false,
    ) {
        var text by remember { mutableStateOf("") }
        val content: @Composable () -> Unit = {
            Column {
                if (title) Text("The Middle", style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (title) Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = if (label) ({ Text("Number") }) else null,
                    singleLine = true,
                    isError = error && text.isNotBlank() && text.toDoubleOrNull() == null,
                    keyboardOptions = if (keyboard) KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done) else KeyboardOptions.Default,
                    modifier = Modifier.fillMaxWidth().testTag("field"),
                )
                if (caption) Caption("Leave it empty for no number.", Modifier.padding(top = 4.dp))
            }
        }
        val dismiss: @Composable () -> Unit = {
            if (row) Row { TextButton(onClick = {}) { Text("Cancel") } } else TextButton(onClick = {}) { Text("Cancel") }
        }
        if (material) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = {}, title = { Text("Number in the series") }, text = content,
                confirmButton = { TextButton(onClick = {}) { Text("Use") } }, dismissButton = dismiss,
            )
        } else {
            AlertDialog(
                onDismissRequest = {}, title = { Text("Number in the series") }, text = content,
                confirmButton = { TextButton(onClick = {}) { Text("Use") } }, dismissButton = dismiss,
                modifier = if (ownWidth) Modifier.padding(horizontal = 40.dp).widthIn(max = 560.dp) else Modifier,
                properties = if (ownWidth) DialogProperties(usePlatformDefaultWidth = false) else DialogProperties(),
            )
        }
    }

    @Test fun v0_asItIs() = check("v0 as it is", traces = true) { Number() }
    @Test fun v7_bare() = check("v7 bare field") { Number(title = false, caption = false, row = false, label = false, keyboard = false, error = false) }

    @Test fun v9_ownWidth() = check("v9 own width", traces = true) { Number(ownWidth = true) }

    @Test @Config(qualifiers = "w900dp-h411dp-land-xxhdpi")
    fun v10_ownWidthShortScreen() = check("v10 own width, short screen") { Number(ownWidth = true) }

    @Test @Config(qualifiers = "w411dp-h891dp-port-mdpi")
    fun v11_ownWidthPhoneMdpi() = check("v11 own width, mdpi") { Number(ownWidth = true) }

    @Test @Config(qualifiers = "w700dp-h900dp-port-xxhdpi")
    fun v8_middleWidth() = check("v8 middle width") { Number() }
}
