package dev.kolib.app.ui.ai

import dev.kolib.app.ui.components.SettingsCard
import androidx.compose.foundation.layout.PaddingValues
import dev.kolib.app.ui.components.KoLibMenu
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import dev.kolib.app.ui.components.AlertDialog
import dev.kolib.app.ui.components.FullScreenWindow
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import dev.kolib.app.ui.components.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.outlined.Search
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.kolib.app.KoLibApp
import dev.kolib.app.AppLanguage
import dev.kolib.app.L10n
import dev.kolib.app.dict.Dictionaries
import dev.kolib.app.dict.DictionaryPack
import dev.kolib.app.ui.languageName
import androidx.compose.material.icons.outlined.ArrowDropDown
import dev.kolib.app.ai.AiDownload
import dev.kolib.app.ai.AiHub
import dev.kolib.app.ai.AiModel
import dev.kolib.app.ai.AiModels
import dev.kolib.app.ai.AiSettings
import dev.kolib.app.ai.Runners
import dev.kolib.app.ai.Runner
import dev.kolib.app.ai.TestStep
import dev.kolib.app.ai.Chip
import dev.kolib.app.ai.GpuResult
import dev.kolib.app.ai.Speeds
import dev.kolib.app.ai.Device
import dev.kolib.app.ai.Fit
import dev.kolib.app.ai.ModelSearch
import dev.kolib.app.ai.ModelStore
import dev.kolib.app.ai.ServerEngine
import dev.kolib.app.tr
import dev.kolib.app.ui.components.Fmt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Choosing what answers when a word is looked up, a chapter summarised or a question asked: a model on this
 * device (downloaded here, or a file of the user's own), a server of the user's, or nothing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSetupDialog(onDismiss: () -> Unit, hub: AiHub = (LocalContext.current.applicationContext as KoLibApp).ai) {
    val context = LocalContext.current
    val settings by hub.settings.collectAsState()
    val downloads by hub.downloads.collectAsState()
    val changed by hub.filesChanged.collectAsState()
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf<String?>(null) }
    val own = remember(changed) { hub.models.own() }
    val found by hub.found.collectAsState()
    var searching by remember { mutableStateOf(false) }

    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val name = displayName(context, uri) ?: "model.gguf"
            adding = tr("Copying {0}…", name)
            problem = withContext(Dispatchers.IO) {
                try {
                    val file = context.contentResolver.openInputStream(uri)?.use { input ->
                        hub.models.addOwn(name, input) { bytes -> adding = tr("Copying {0}… {1}", name, Fmt.bytes(context, bytes).orEmpty()) }
                    }
                    if (file != null && !hub.ready()) hub.settingsStore.set(hub.settings.value.copy(source = "own:" + hub.models.ownName(file)))
                    null
                } catch (e: Exception) {
                    e.message ?: tr("That file couldn't be added.")
                }
            }
            adding = null
            hub.filesChanged.value++
        }
    }

    // A page over the whole screen: there's a lot in it, and on a phone a popup is too small for it.
    FullScreenWindow(
        title = tr("AI and dictionary"), onBack = onDismiss, modifier = Modifier.testTag("ai-setup-page"), backTag = "ai-setup-back", maxWidth = 760.dp,
        actions = { MascotIcon(chosenCharacter(), BotMood.IDLE, Modifier.padding(end = 12.dp).size(32.dp)) },
    ) {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp).testTag("ai-setup"),
        ) {
            Text(
                tr("An AI model can explain a word as it's used where you're reading, summarise a chapter and answer questions about the book."),
                style = MaterialTheme.typography.bodyMedium,
            )
            // Each part on its own card, as in Settings, rising into place a moment after the one above it.
            val card = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
            SettingsCard(tr("Language"), 0, inner = card) { AnswerLanguage(hub, settings) }
            SettingsCard(tr("Look"), 1, inner = card) {
                Note(tr("Who the AI is on your screen. Each has its own ways of showing what it's up to, its own way of talking, and keeps the instructions you last gave it."))
                val character = chosenCharacter()
                var making by remember { mutableStateOf(false) }
                var renaming by remember { mutableStateOf(false) }
                MascotPicker(character, allCharacters(), settings, onMake = { making = true }) { hub.settingsStore.set(hub.settings.value.switchedTo(it.id)) }
                androidx.compose.foundation.layout.FlowRow {
                    TextButton(onClick = { renaming = true }, modifier = Modifier.testTag("ai-rename")) { Text(tr("Rename {0}", character.nameIn(settings))) }
                    if (character.own) TextButton(onClick = {
                        val id = character.id
                        hub.settingsStore.set(hub.settings.value.switchedTo(Mascot.ROBOT.id).without(id))
                        Characters.delete(id)
                    }, modifier = Modifier.testTag("ai-delete-character")) { Text(tr("Delete {0}", character.nameIn(settings))) }
                }
                if (renaming) NameDialog(
                    title = tr("Rename {0}", character.nameIn(settings)), about = tr("Leave it empty for its own name again."),
                    start = settings.mascotNames[character.id].orEmpty(), placeholder = character.defaultName,
                    onDismiss = { renaming = false },
                ) { name ->
                    hub.settingsStore.set(hub.settings.value.naming(character.id, name))
                    renaming = false
                }
                if (making) CharacterMakerDialog(onDismiss = { making = false }) { made ->
                    hub.settingsStore.set(hub.settings.value.switchedTo(made.id))
                    making = false
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { hub.settingsStore.set(settings.copy(mascotButton = !settings.mascotButton)) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(tr("Show it on the AI button"), style = MaterialTheme.typography.titleSmall)
                        Text(
                            tr("The button at the top shows its face, which changes with what the AI is doing. Off: the plain AI icon."),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = settings.mascotButton, onCheckedChange = { hub.settingsStore.set(settings.copy(mascotButton = it)) }, modifier = Modifier.testTag("ai-mascot-button"))
                }
            }
            SettingsCard(tr("On this device"), 2, inner = card) {
                if (hub.onDevice) {
                    Note(tr("Runs on this device, with no internet once it's downloaded. Nothing you read leaves it."))
                    // The three that suit this device best, picked by its memory and processor; and any others already
                    // downloaded (or on their way), so they can still be used or deleted.
                    Text(
                        when (hub.speed) {
                            Device.Speed.FAST -> tr("Picked for this device: {0} of memory and a fast processor.", tr("{0} GB", AiModels.soldGb(hub.memory)))
                            Device.Speed.MID -> tr("Picked for this device: {0} of memory and a mid-range processor.", tr("{0} GB", AiModels.soldGb(hub.memory)))
                            Device.Speed.SLOW -> tr("Picked for this device: {0} of memory and an older processor.", tr("{0} GB", AiModels.soldGb(hub.memory)))
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp, bottom = 4.dp).testTag("ai-picked-for"),
                    )
                    // On a device with a graphics or AI chip, the models in the files made for them (once they're found).
                    val chips by androidx.compose.runtime.produceState(hub.chipsIfFound, hub) { value = hub.findChips() }
                    val withChips = chips.orEmpty().isNotEmpty()
                    val picks = remember(hub, withChips) { hub.picks(withChips) }
                    val suggestedId = remember(hub, withChips) { hub.suggested(withChips).id }
                    // With a graphics or AI chip, each of the models made for them that runs here too, to try them on it.
                    val forChips = if (!withChips) emptyList() else AiModels.offered(true).filter { it.forChips && it !in picks && ModelSearch.fit(it.held, hub.memory) != Fit.TOO_BIG }
                    val shown = picks + forChips + AiModels.all.filter { it !in picks && it !in forChips && (downloads[it.id] != null || hub.models.installed(it)) }
                    shown.forEach { model ->
                        ModelRow(
                            model = model,
                            installed = remember(changed, downloads[model.id]) { hub.models.installed(model) },
                            selected = settings.modelId == model.id,
                            download = downloads[model.id],
                            suggested = suggestedId == model.id,
                            fit = ModelSearch.fit(model.held, hub.memory),
                            slow = model.held > AiModels.quickUpTo(hub.speed),
                            onUse = { use(hub, settings.copy(source = "model:${model.id}")) },
                            onDownload = { hub.download(model) },
                            onStop = { hub.stopDownload(model) },
                            onDelete = { hub.delete(model) },
                            guesser = if (settings.guessAhead) AiModels.guesserOf(model) else null,
                        ) { GuesserButton(hub, it, downloads, changed) }
                    }
                    own.forEach { file ->
                        val name = hub.models.ownName(file)
                        // Its guesser, found by what kind and size of model its file says it is.
                        val guesser by androidx.compose.runtime.produceState<AiModel?>(null, file, changed) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { hub.guesserFor(null, file) }
                        }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { use(hub, settings.copy(source = "own:$name")) }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = settings.ownName == name, onClick = { use(hub, settings.copy(source = "own:$name")) })
                            Column(Modifier.weight(1f)) {
                                Text(name, style = MaterialTheme.typography.titleSmall)
                                Text(tr("Your own model · {0}", Fmt.bytes(context, file.length()).orEmpty()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                when (ModelSearch.fit(ModelSearch.held(file.length(), name), hub.memory)) {
                                    Fit.GOOD -> {}
                                    Fit.TIGHT -> Text(tr("A tight fit: it may be slow, or close other apps"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Fit.TOO_BIG -> Text(tr("Wants more memory than this device has"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                                }
                                if (settings.guessAhead) GuesserButton(hub, guesser, downloads, changed)
                            }
                            IconButton(onClick = { hub.deleteOwn(file) }) { Icon(Icons.Outlined.Delete, tr("Delete this model")) }
                        }
                    }
                    adding?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    }
                    // Models found on Hugging Face, on their way here.
                    found.values.forEach { model -> FoundDownloadRow(hub, model, downloads[model.id]) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { searching = true }, modifier = Modifier.testTag("ai-find-model")) {
                            Icon(Icons.Outlined.Search, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("Find a model"))
                        }
                        TextButton(onClick = { pickModel.launch(arrayOf("*/*")) }, enabled = adding == null, modifier = Modifier.testTag("ai-add-model")) {
                            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr("Add a model of your own"))
                        }
                    }
                    Note(tr("Any chat model in a GGUF file works: the kind llama.cpp runs, found on Hugging Face."))
                    if (!settings.usesServer && hub.ready(settings)) RunsOn(hub, settings)
                    Row(
                        Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).clickable { hub.settingsStore.set(settings.copy(preload = !settings.preload)) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(tr("Get ready when KoLib opens"), style = MaterialTheme.typography.titleSmall)
                            Text(
                                tr("Opens the model and reads ahead in the background, so the first answer comes sooner. Uses more memory and battery."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = settings.preload, onCheckedChange = { hub.settingsStore.set(settings.copy(preload = it)) }, modifier = Modifier.testTag("ai-preload"))
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).clickable { hub.settingsStore.set(settings.copy(easeWhenWarm = !settings.easeWhenWarm)) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(tr("Go easy when the device is warm"), style = MaterialTheme.typography.titleSmall)
                            Text(
                                tr("When the device gets warm, the AI uses fewer cores, and book notes wait until it cools. Answers come a little slower then."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = settings.easeWhenWarm, onCheckedChange = { hub.settingsStore.set(settings.copy(easeWhenWarm = it)) }, modifier = Modifier.testTag("ai-ease-when-warm"))
                    }
                    if (!settings.usesServer) GuessSettings(hub, settings)
                    // Whether the model is in memory now, and letting go of it to free the memory and save battery.
                    if (!settings.usesServer && hub.ready(settings)) {
                        val held by hub.held.collectAsState()
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
                                Text(if (held) tr("Ready, using memory") else tr("Not using memory"), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (held) tr("Free its memory to save battery. It gets ready again the next time you ask it something.")
                                    else tr("It gets ready when you next ask it something, and frees its memory after a few minutes unused."),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(onClick = { hub.unload() }, enabled = held, modifier = Modifier.testTag("ai-unload")) { Text(tr("Free memory")) }
                        }
                    }
                } else {
                    Note(tr("This device can't run AI models itself: that needs a 64-bit phone or tablet. You can still use a server of your own."))
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
            }
            if (hub.onDevice) {
                ModelStorage(hub, own, changed, 3, card)
                SettingsCard(tr("Search by meaning"), 4, inner = card) { MeaningSettings(hub, settings) }
            }
            SettingsCard(tr("Looking things up online"), 5, inner = card) { OnlineSettings(hub, settings) }
            SettingsCard(tr("Your own server"), 6, inner = card) { ServerFields(hub, settings) }
            SettingsCard(tr("Chat instructions"), 7, inner = card) {
                Note(tr("What the chat is told before each question. Change it to change how it answers. Keep the ones you like as presets, and switch between them in the chat."))
                val talker = chosenCharacter()
                val own = talker.ownInstructions(settings)
                PresetChips(settings, talker, allCharacters().map { it.id }) { hub.settingsStore.set(settings.using(it)) }
                // The field holds what's typed, even nothing: cleared, it's empty (the character's own show faintly, and
                // are what's used until something's typed), so instructions of one's own can be written from scratch.
                val saved = settings.chatPrompt
                var typed by remember(talker.id) { mutableStateOf(saved.ifEmpty { own }) }
                LaunchedEffect(saved, own) {
                    // Changed from elsewhere (a preset chosen, the character's own asked for): the field shows it.
                    if (saved != (if (typed == own) "" else typed)) typed = saved.ifEmpty { own }
                }
                OutlinedTextField(
                    value = typed,
                    onValueChange = {
                        typed = it
                        hub.settingsStore.set(hub.settings.value.copy(chatPrompt = if (it == own) "" else it))
                    },
                    placeholder = { Text(own, style = MaterialTheme.typography.bodySmall) },
                    minLines = 4, maxLines = 16, textStyle = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().testTag("ai-chat-prompt"),
                )
                var naming by remember { mutableStateOf(false) }
                androidx.compose.foundation.layout.FlowRow {
                    TextButton(onClick = { naming = true }, modifier = Modifier.testTag("ai-preset-save")) { Text(tr("Save as a preset")) }
                    settings.preset?.let { p ->
                        TextButton(onClick = { hub.settingsStore.set(settings.withoutPreset(p.name)) }, modifier = Modifier.testTag("ai-preset-delete")) { Text(tr("Delete “{0}”", p.name)) }
                    }
                    TextButton(onClick = { hub.settingsStore.set(settings.copy(chatPrompt = "")); typed = own }, enabled = settings.chatPrompt.isNotEmpty()) { Text(tr("Use {0}'s own instructions", talker.nameIn(settings))) }
                    TextButton(onClick = { typed = ""; hub.settingsStore.set(settings.copy(chatPrompt = "")) }, enabled = typed.isNotEmpty(), modifier = Modifier.testTag("ai-chat-prompt-clear")) { Text(tr("Clear")) }
                }
                if (naming) PresetNameDialog(settings.preset?.name.orEmpty(), onDismiss = { naming = false }) { name ->
                    hub.settingsStore.set(settings.withPreset(name, settings.chatPrompt.ifEmpty { own }))
                    naming = false
                }
            }
            SettingsCard(tr("Off"), 8, inner = card) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { use(hub, settings.copy(source = "")) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = settings.source.isEmpty(), onClick = { use(hub, settings.copy(source = "")) })
                    Text(tr("Don't use AI"), style = MaterialTheme.typography.titleSmall)
                }
            }
            SettingsCard(tr("Dictionary"), 9, inner = card) { DictionarySettings(hub, settings) }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (searching) ModelSearchWindow(hub, onDismiss = { searching = false })
}

/** "French dictionary": the dictionary of [pack]'s words. */
internal fun dictionaryName(pack: DictionaryPack): String = tr("{0} dictionary", languageName(pack.words))

/**
 * The language the AI answers in everywhere (chats, chapter summaries, look-ups and lore), which the dictionaries
 * explain words in too: one of KoLib's languages, or the one KoLib is in.
 */
@Composable
private fun AnswerLanguage(hub: AiHub, settings: AiSettings) {
    var picking by remember { mutableStateOf(false) }
    val same = tr("Same as KoLib ({0})", AppLanguage.nativeName(L10n.language))
    val explain = Dictionaries.code(settings.explainIn)
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { picking = true }.padding(start = 12.dp, top = 4.dp, bottom = 4.dp).testTag("ai-language"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(tr("Answers in"), style = MaterialTheme.typography.titleSmall)
                Text(
                    if (settings.answerLanguage.isEmpty()) same else AppLanguage.nativeName(settings.answerLanguage),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(Icons.Outlined.ArrowDropDown, null)
        }
        KoLibMenu(expanded = picking, onDismissRequest = { picking = false }) {
            DropdownMenuItem(text = { Text(same) }, onClick = {
                picking = false
                hub.settingsStore.set(hub.settings.value.copy(answerLanguage = ""))
            })
            AppLanguage.supported.forEach { tag ->
                DropdownMenuItem(text = { Text(AppLanguage.nativeName(tag)) }, onClick = {
                    picking = false
                    hub.settingsStore.set(hub.settings.value.copy(answerLanguage = tag))
                })
            }
        }
    }
    Note(
        if (Dictionaries.offered(explain).all { it.explainedIn == explain }) tr("The AI answers in this language everywhere: chats, chapter summaries, looking words up and lore. The offline dictionaries explain words in it too.")
        else if (explain in Dictionaries.explaining) tr("The AI answers in this language everywhere: chats, chapter summaries, looking words up and lore. The offline dictionaries explain words in it where Wiktionary has enough of them, and in English otherwise.")
        else tr("The AI answers in this language everywhere: chats, chapter summaries, looking words up and lore. There's no Wiktionary in {0}, so the offline dictionaries explain words in English.", languageName(explain)),
    )
}

/**
 * The offline dictionaries, one for each of KoLib's languages, to download or delete, in the language the AI answers
 * in where there's a Wiktionary in it; and whether Wiktionary is asked online for words with none on the device.
 */
@Composable
private fun DictionarySettings(hub: AiHub, settings: AiSettings) {
    val downloads by hub.downloads.collectAsState()
    val changed by hub.dictionariesChanged.collectAsState()
    val explain = Dictionaries.code(settings.explainIn)
    Note(tr("Download a dictionary to look words up without the internet. They're made from Wiktionary, the free dictionary, and stay on this device. They explain words in the language the AI answers in, chosen above, where they can."))
    val offered = remember(explain) { Dictionaries.offered(explain) }
    // Any downloaded before, that explain words in another language, are listed too, to delete.
    val others = remember(changed, explain) { hub.dictionaries.installed().filter { it !in offered } }
    for (pack in offered + others) DictionaryRow(hub, pack, downloads[hub.downloadKey(pack)], changed)
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp)).clickable { hub.settingsStore.set(settings.copy(dictionary = !settings.dictionary)) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(tr("Look words up online too"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("When the dictionaries on this device don't have a word, or there's none for the book's language, Wiktionary is asked over the internet. Only the word is sent, and it's explained in English."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = settings.dictionary, onCheckedChange = { hub.settingsStore.set(settings.copy(dictionary = it)) })
    }
}

/** One offline dictionary: its language, what it explains words in and how big it is; and its download, or Delete. */
@Composable
private fun DictionaryRow(hub: AiHub, pack: DictionaryPack, download: AiDownload?, changed: Int) {
    val context = LocalContext.current
    val installed = remember(changed, download) { hub.dictionaries.installed(pack) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).padding(start = 12.dp).testTag("dictionary-${pack.id}"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(languageName(pack.words), style = MaterialTheme.typography.titleSmall)
            val about = listOfNotNull(
                tr("Explained in {0}", languageName(pack.explainedIn)),
                tr("about {0} words", roughly(pack.entries)),
                if (installed) tr("{0} on this device", Fmt.bytes(context, remember(changed) { hub.dictionaries.bytesOnDevice(pack) }).orEmpty())
                else tr("{0} download", Fmt.bytes(context, pack.bytes).orEmpty()),
            )
            Text(about.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DownloadProgress(download)
        }
        when {
            download != null && download.error == null -> TextButton(onClick = { hub.stopDictionary(pack) }) { Text(tr("Stop")) }
            installed -> TextButton(onClick = { hub.deleteDictionary(pack) }, modifier = Modifier.testTag("dictionary-delete-${pack.id}")) { Text(tr("Delete")) }
            download?.error != null -> TextButton(onClick = { hub.downloadDictionary(pack) }) { Text(tr("Try again")) }
            else -> TextButton(onClick = { hub.downloadDictionary(pack) }, modifier = Modifier.testTag("dictionary-download-${pack.id}")) { Text(tr("Download")) }
        }
    }
}

/** [n] to two figures, as it's written here: 812,474 is "810,000". */
private fun roughly(n: Int): String {
    var step = 1
    while (n / step >= 100) step *= 10
    return java.text.NumberFormat.getIntegerInstance().format((n + step / 2) / step * step)
}

/** A model found on Hugging Face while it downloads (or after its download stopped with an error). */
@Composable
private fun FoundDownloadRow(hub: AiHub, model: AiModel, download: AiDownload?) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(model.name, style = MaterialTheme.typography.titleSmall)
            DownloadProgress(download)
        }
        if (download?.error != null) TextButton(onClick = { hub.download(model) }) { Text(tr("Try again")) }
        TextButton(onClick = { hub.stopDownload(model) }) { Text(tr("Stop")) }
    }
}

/** How a download is getting on: its bar and how much is here, that it's being checked, or what went wrong. */
@Composable
internal fun DownloadProgress(download: AiDownload?) {
    val context = LocalContext.current
    if (download == null) return
    if (download.error != null) {
        Text(download.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        return
    }
    Spacer(Modifier.height(4.dp))
    if (download.checking) LinearProgressIndicator(Modifier.fillMaxWidth())
    else LinearProgressIndicator(progress = { if (download.total > 0) download.bytes.toFloat() / download.total else 0f }, modifier = Modifier.fillMaxWidth())
    Text(
        if (download.checking) tr("Checking the download…") else downloadLine(context, download),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** "1.2 GB of 2.5 GB · 12 MB/s · about 2 minutes left": as much of it as is known yet. */
internal fun downloadLine(context: android.content.Context, download: AiDownload): String {
    if (download.settingUp) return tr("Setting it up… {0}%", if (download.total > 0) (download.bytes * 100 / download.total).coerceIn(0, 100) else 0)
    val parts = mutableListOf(tr("{0} of {1}", Fmt.bytes(context, download.bytes).orEmpty(), Fmt.bytes(context, download.total).orEmpty()))
    if (download.speed > 0) parts += tr("{0}/s", Fmt.bytes(context, download.speed).orEmpty())
    download.left?.let { parts += downloadLeft(it) }
    return parts.joinToString(" · ")
}

/** "about 40 seconds left" (to the nearest five), "about 3 minutes left". */
internal fun downloadLeft(millis: Long): String =
    if (millis < 57_500) tr("about {0} seconds left", ((millis + 2_500) / 5_000 * 5).coerceAtLeast(5))
    else tr("about {0} left", Fmt.duration(millis))

/** The colours the models have in the storage bar, in turn. */
private val segmentColours = listOf(0xFF4E8FD9, 0xFFE0903A, 0xFF57A773, 0xFFB86BC9, 0xFFD9605A, 0xFF3FA7A3, 0xFFC9A227, 0xFF7C83DB).map { androidx.compose.ui.graphics.Color(it) }

/** One model's share of the storage: its name, its size, and its colour in the bar. */
internal class StorageShare(val name: String, val bytes: Long, val colour: androidx.compose.ui.graphics.Color)

/**
 * How the device's storage is taken up: a bar with a coloured piece for each model here, a grey one for
 * everything else on the device, and the rest free; under it, each model's size and its share of the storage.
 */
/** The usual instructions and each preset, to switch between: the one in use picked out. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun PresetChips(settings: dev.kolib.app.ai.AiSettings, character: Character, everyone: List<String>, onUse: (dev.kolib.app.ai.PromptPreset?) -> Unit) {
    if (settings.presets.isEmpty()) return
    val now = settings.preset
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
        androidx.compose.material3.FilterChip(
            selected = settings.chatPrompt.isEmpty(), onClick = { onUse(null) }, label = { Text(tr("{0}'s own", character.nameIn(settings))) },
            modifier = Modifier.testTag("ai-preset-usual"),
        )
        settings.presets.forEach { p ->
            // With the faces of the characters using it.
            androidx.compose.material3.FilterChip(
                selected = p == now, onClick = { onUse(p) },
                label = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, maxLines = 1)
                        Heads(settings.usersOf(p, everyone), Modifier.padding(start = 6.dp), size = 18.dp)
                    }
                },
                modifier = Modifier.testTag("ai-preset-${p.name}"),
            )
        }
    }
}

/** Asks what to call the instructions being kept as a preset. */
@Composable
internal fun PresetNameDialog(start: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(start) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Save as a preset")) },
        text = {
            Column {
                Text(tr("Give these instructions a name. A preset with the same name is replaced."), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(40) }, singleLine = true, label = { Text(tr("Name")) },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("ai-preset-name"),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank(), modifier = Modifier.testTag("ai-preset-name-save")) { Text(tr("Save")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}

/** The characters to choose from, each showing itself off in turn; and a card to make one's own. */
@Composable
private fun MascotPicker(chosen: Character, all: List<Character>, settings: dev.kolib.app.ai.AiSettings, onMake: () -> Unit, onPick: (Character) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        all.forEachIndexed { i, mascot ->
            val motion = rememberMascotMotion(seed = i)
            motion.demo = true
            motion.demoShift = i * 1.1f
            val picked = mascot.id == chosen.id
            Column(
                Modifier
                    .width(96.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (picked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .border(if (picked) 2.dp else 1.dp, if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                    .clickable { onPick(mascot) }
                    .padding(top = 10.dp, bottom = 8.dp)
                    .testTag("ai-mascot-${mascot.id}"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MascotView(mascot, motion, Modifier.size(72.dp))
                Text(mascot.nameIn(settings), style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
                Text(mascot.kind, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // One of your own, from a character sheet.
        Column(
            Modifier
                .width(96.dp)
                .clip(RoundedCornerShape(18.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
                .clickable(onClick = onMake)
                .padding(top = 10.dp, bottom = 8.dp)
                .testTag("ai-mascot-make"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Add, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Text(tr("Your own"), style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
            Text(tr("From a sheet"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ModelStorage(hub: AiHub, own: List<java.io.File>, changed: Int, order: Int, inner: PaddingValues) {
    val context = LocalContext.current
    val shares = remember(changed, own) {
        val kept = AiModels.all.filter { hub.models.installed(it) }.map { it.name to it.bytes } + own.map { hub.models.ownName(it) to it.length() } +
            AiModels.guessers.filter { hub.models.installed(it) }.map { tr("{0}'s guesser", it.name) to it.bytes }
        kept.mapIndexed { i, (name, bytes) -> StorageShare(name, bytes, segmentColours[i % segmentColours.size]) }
    }
    val total = remember(changed) { hub.models.totalBytes() }
    val free = remember(changed) { hub.models.freeBytes() }
    if (total <= 0L) return
    SettingsCard(tr("Storage"), order, inner = inner) {
    StorageBar(shares, total, free, Modifier.padding(top = 8.dp))
    Text(
        tr("{0} free of {1}", Fmt.bytes(context, free).orEmpty(), Fmt.bytes(context, total).orEmpty()),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
    )
    fun percent(bytes: Long): String = (bytes * 100.0 / total).let { if (it < 0.1) "<0.1%" else if (it < 10) "%.1f%%".format(it) else "%.0f%%".format(it) }
    shares.forEach { share ->
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(share.colour))
            Spacer(Modifier.width(8.dp))
            Text(share.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(tr("{0} · {1}", Fmt.bytes(context, share.bytes).orEmpty(), percent(share.bytes)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    // What's left of downloads stopped part-way, which can be let go of.
    var unfinished by remember(changed) { mutableStateOf(hub.unfinishedBytes()) }
    if (unfinished > 0L) Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.error.copy(alpha = 0.6f)))
        Spacer(Modifier.width(8.dp))
        Text(tr("Unfinished downloads"), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(Fmt.bytes(context, unfinished).orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { hub.dropUnfinished(); unfinished = 0L }, modifier = Modifier.testTag("ai-drop-unfinished")) { Text(tr("Delete")) }
    }
    val others = (total - free - shares.sumOf { it.bytes } - unfinished).coerceAtLeast(0L)
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.outline))
        Spacer(Modifier.width(8.dp))
        Text(tr("Everything else on this device"), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(tr("{0} · {1}", Fmt.bytes(context, others).orEmpty(), percent(others)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    }
}

/**
 * The bar itself: each model's piece as wide as its share (and never too thin to see), then everything else,
 * then what's free, which is the track showing through.
 */
@Composable
internal fun StorageBar(shares: List<StorageShare>, total: Long, free: Long, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val rest = MaterialTheme.colorScheme.outline
    androidx.compose.foundation.Canvas(modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).background(track).testTag("ai-storage-bar")) {
        val least = 5.dp.toPx()
        val gap = 1.5.dp.toPx()
        var x = 0f
        shares.forEach { share ->
            val w = maxOf(least, size.width * (share.bytes.toFloat() / total))
            drawRect(share.colour, topLeft = androidx.compose.ui.geometry.Offset(x, 0f), size = androidx.compose.ui.geometry.Size(w, size.height))
            x += w + gap
        }
        val others = (total - free - shares.sumOf { it.bytes }).coerceAtLeast(0L)
        // Everything else takes what's left of the used part, so the free part stays true to size.
        val usedEnd = size.width * (1f - free.toFloat() / total)
        if (others > 0 && usedEnd > x) drawRect(rest, topLeft = androidx.compose.ui.geometry.Offset(x, 0f), size = androidx.compose.ui.geometry.Size(usedEnd - x, size.height))
    }
}

/**
 * What runs the model: whichever of the processor and the chips is quickest for it (once its speed's been tested: only
 * when asked, after a word on what that takes), or the one chosen; how fast each was, and the last answer.
 */
@Composable
private fun RunsOn(hub: AiHub, settings: AiSettings) {
    // Found off the screen's thread: it loads the AI's libraries, and the graphics chip's driver.
    val chips by androidx.compose.runtime.produceState(emptyList<Chip>(), hub) { value = hub.findChips() }
    val graphics = chips.firstOrNull { it.runner == Runner.GPU }
    val aiChip = chips.firstOrNull { it.runner == Runner.NPU }
    val testing by hub.testing.collectAsState()
    val test by hub.speedTest.collectAsState()
    val on by hub.runningOn.collectAsState()
    val last by hub.lastSpeeds.collectAsState()
    val file = hub.modelFile(settings)
    val tested = remember(file, testing, test, on) { file?.let { hub.speeds.get(it) } }
    var asking by remember { mutableStateOf(false) }
    fun choose(choice: String) {
        if (settings.hardware != choice) use(hub, settings.copy(hardware = choice))
    }
    Text(tr("Runs on"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, start = 12.dp))
    HardwareRow(
        tr("Automatic"),
        when {
            chips.isEmpty() -> tr("The processor: this device has no graphics chip KoLib can use.")
            tested == null || !tested.chipsTested -> tr("The processor, until you test the speed: then whichever is quicker.")
            else -> quickest(tested.best, aiChip != null)
        },
        settings.hardware == Runners.AUTO, true, "ai-runs-auto",
    ) { choose(Runners.AUTO) }
    HardwareRow(tr("Processor"), tr("Runs every model."), settings.hardware == Runners.CPU, true, "ai-runs-cpu") { choose(Runners.CPU) }
    HardwareRow(
        tr("Graphics chip"),
        graphics?.about ?: tr("None on this device that KoLib can use."),
        settings.hardware == Runners.GPU, graphics != null, "ai-runs-gpu",
    ) { choose(Runners.GPU) }
    // Only on a Snapdragon that has one.
    if (aiChip != null) HardwareRow(
        tr("AI chip"), tr("The Snapdragon's own chip for AI. New in KoLib: test the speed to see how it does."),
        settings.hardware == Runners.NPU, true, "ai-runs-npu",
    ) { choose(Runners.NPU) }
    Column(Modifier.padding(start = 12.dp, end = 12.dp)) {
        warnings(tested).forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
        }
        val small = MaterialTheme.typography.bodySmall
        val quiet = MaterialTheme.colorScheme.onSurfaceVariant
        if (tested != null && tested.cpuRead > 0f) {
            Text(tr("Processor: reads {0} tokens a second, writes {1}.", rate(tested.cpuRead), rate(tested.cpuWrite)), style = small, color = quiet, modifier = Modifier.padding(top = 6.dp))
        }
        if (tested != null && tested.gpuRead > 0f) {
            Text(tr("Graphics chip: reads {0} tokens a second, writes {1}.", rate(tested.gpuRead), rate(tested.gpuWrite)), style = small, color = quiet)
        }
        if (tested != null && tested.npuRead > 0f) {
            Text(tr("AI chip: reads {0} tokens a second, writes {1}.", rate(tested.npuRead), rate(tested.npuWrite)), style = small, color = quiet)
        }
        on?.let { runner ->
            Text(
                when (runner) {
                    Runner.GPU -> tr("Running on the graphics chip now.")
                    Runner.NPU -> tr("Running on the AI chip now.")
                    Runner.CPU -> tr("Running on the processor now.")
                },
                style = small, color = quiet, modifier = Modifier.padding(top = 4.dp),
            )
        }
        // Only the model chosen now's: another's would read as this one's.
        last?.takeIf { it.source == settings.source }?.let { (_, read, wrote) ->
            if (read != null || wrote != null) Text(
                tr("Last answer: read {0} tokens a second, wrote {1}.", read?.let(::rate) ?: "–", wrote?.let(::rate) ?: "–"),
                style = small, color = quiet,
            )
        }
        // A chip's catches, while it's what runs the model (or is to).
        val going = Runners.wanted(settings.hardware, tested)
        if (graphics != null && (on == Runner.GPU || going == Runner.GPU)) {
            Text(gpuCatches(), style = small, color = quiet, modifier = Modifier.padding(top = 6.dp).testTag("ai-gpu-catches"))
        }
        if (aiChip != null && (on == Runner.NPU || going == Runner.NPU)) {
            Text(npuCatches(), style = small, color = quiet, modifier = Modifier.padding(top = 6.dp).testTag("ai-npu-catches"))
        }
        if (chips.isNotEmpty()) OutlinedButton(
            onClick = { asking = true }, enabled = !testing && file != null, modifier = Modifier.padding(top = 6.dp).testTag("ai-retest"),
        ) { Text(if (tested == null || tested.cpuRead <= 0f) tr("Test the speed") else tr("Test the speed again")) }
    }
    if (asking) SpeedTestAsk(aiChip != null, onTest = { asking = false; hub.testSpeed() }, onCancel = { asking = false })
    test?.let { SpeedTestWindow(it, tested, aiChip != null, onDone = { hub.speedTestSeen() }) }
}

/** Which of them is quickest for the model, as Automatic says: of two (no AI chip), the quicker. */
@Composable
private fun quickest(best: Runner, aiChip: Boolean): String = when {
    !aiChip -> if (best == Runner.GPU) tr("The graphics chip: the quicker for this model.") else tr("The processor: the quicker for this model.")
    best == Runner.NPU -> tr("The AI chip: the quickest for this model.")
    best == Runner.GPU -> tr("The graphics chip: the quickest for this model.")
    else -> tr("The processor: the quickest for this model.")
}

/** What went wrong with a chip in the speed test, or since, for this model: a line each. */
@Composable
private fun warnings(speeds: Speeds?): List<String> {
    if (speeds == null) return emptyList()
    val out = ArrayList<String>()
    when (speeds.gpu) {
        GpuResult.WRONG -> out += tr("The graphics chip's answers came out wrong with this model, so Automatic uses the processor.")
        GpuResult.FAILED -> out += tr("The graphics chip couldn't open this model, so it runs on the processor.")
        GpuResult.STOPPED -> out += tr("KoLib closed while the graphics chip ran this model, so it runs on the processor.")
        else -> {}
    }
    when (speeds.npu) {
        GpuResult.WRONG -> out += tr("The AI chip's answers came out wrong with this model, so Automatic won't use it.")
        GpuResult.FAILED -> out += tr("The AI chip couldn't open this model, so Automatic won't use it.")
        GpuResult.STOPPED -> out += tr("KoLib closed while the AI chip ran this model, so Automatic won't use it.")
        else -> {}
    }
    return out
}

/** What running a model on the graphics chip can cost. */
@Composable
private fun gpuCatches() =
    tr("On the graphics chip, there may be a slight hitch while the model loads: when you open a book, say, or on the first look up. On devices from before 2024, it will probably make all of KoLib lag badly: there, choose Processor.")

/** What running a model on the AI chip can cost. */
@Composable
private fun npuCatches() =
    tr("KoLib's use of the AI chip is new. It loads a model more slowly than the processor does, and if KoLib ever closes while it runs, KoLib goes back to the processor for that model.")

/** Asked before a speed test: what it does, that it takes a few moments, and what the chips can cost. */
@Composable
private fun SpeedTestAsk(aiChip: Boolean, onTest: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(tr("Test the speed?")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (aiChip) {
                    Text(tr("KoLib runs the model on the processor, then on the graphics chip and then on the AI chip, to see which is quickest. It takes a minute or so, so please wait while it runs."))
                    Text(tr("Automatic then uses the quickest.") + " " + gpuCatches())
                } else {
                    Text(tr("KoLib runs the model on the processor and then on the graphics chip, to see which is quicker. It takes a few moments, so please wait while it runs."))
                    Text(tr("If the graphics chip is quicker, Automatic uses it.") + " " + gpuCatches())
                }
            }
        },
        confirmButton = { TextButton(onClick = onTest, modifier = Modifier.testTag("ai-test-start")) { Text(tr("Test")) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(tr("Cancel")) } },
    )
}

/**
 * The speed test, under way: how far it's got, and it can't be closed till it's done (the model's being opened and
 * run, and nothing else can use it meanwhile). Then what it found.
 */
@Composable
private fun SpeedTestWindow(test: AiHub.SpeedTest, speeds: Speeds?, aiChip: Boolean, onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = { if (test.done) onDone() },
        properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = test.done, dismissOnClickOutside = false),
        title = { Text(if (test.done) tr("Speed tested") else tr("Testing the speed")) },
        text = {
            Column(Modifier.fillMaxWidth().testTag("ai-speed-test")) {
                val small = MaterialTheme.typography.bodySmall
                val quiet = MaterialTheme.colorScheme.onSurfaceVariant
                when {
                    !test.done -> {
                        Text(
                            when (test.step) {
                                TestStep.CPU_OPEN -> tr("Opening the model on the processor…")
                                TestStep.CPU_RUN -> tr("Timing the processor…")
                                TestStep.GPU_OPEN -> tr("Opening the model on the graphics chip…")
                                TestStep.GPU_RUN -> tr("Timing the graphics chip…")
                                TestStep.NPU_OPEN -> tr("Opening the model on the AI chip…")
                                TestStep.NPU_RUN -> tr("Timing the AI chip…")
                                TestStep.READY -> tr("Getting the model ready…")
                            },
                        )
                        // Each step creeps on towards its end over about as long as it takes, so the bar keeps moving.
                        val (end, takes) = if (!aiChip) when (test.step) {
                            TestStep.CPU_OPEN -> 0.15f to 3_000
                            TestStep.CPU_RUN -> 0.55f to 15_000
                            TestStep.GPU_OPEN -> 0.7f to 4_000
                            TestStep.GPU_RUN, TestStep.NPU_OPEN, TestStep.NPU_RUN -> 0.92f to 6_000
                            TestStep.READY -> 0.98f to 3_000
                        } else when (test.step) {
                            TestStep.CPU_OPEN -> 0.1f to 3_000
                            TestStep.CPU_RUN -> 0.4f to 15_000
                            TestStep.GPU_OPEN -> 0.5f to 4_000
                            TestStep.GPU_RUN -> 0.62f to 6_000
                            TestStep.NPU_OPEN -> 0.8f to 10_000
                            TestStep.NPU_RUN -> 0.92f to 6_000
                            TestStep.READY -> 0.98f to 3_000
                        }
                        val progress by androidx.compose.animation.core.animateFloatAsState(
                            end, androidx.compose.animation.core.tween(takes, easing = androidx.compose.animation.core.LinearOutSlowInEasing), label = "test",
                        )
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("ai-test-progress"))
                        Text(tr("Please wait: this takes a few moments."), style = small, color = quiet)
                    }
                    test.failed -> Text(tr("The test couldn't finish."))
                    else -> {
                        if (speeds != null && speeds.cpuRead > 0f) Text(tr("Processor: reads {0} tokens a second, writes {1}.", rate(speeds.cpuRead), rate(speeds.cpuWrite)))
                        if (speeds != null && speeds.gpuRead > 0f) Text(tr("Graphics chip: reads {0} tokens a second, writes {1}.", rate(speeds.gpuRead), rate(speeds.gpuWrite)))
                        if (speeds != null && speeds.npuRead > 0f) Text(tr("AI chip: reads {0} tokens a second, writes {1}.", rate(speeds.npuRead), rate(speeds.npuWrite)))
                        warnings(speeds).forEach { Text(it, modifier = Modifier.padding(top = 8.dp)) }
                        if (speeds != null && speeds.chipsTested) Text(quickest(speeds.best, aiChip), modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        },
        confirmButton = { if (test.done) TextButton(onClick = onDone, modifier = Modifier.testTag("ai-test-done")) { Text(tr("Done")) } },
    )
}

/** A speed in tokens a second, for the screen: whole numbers, but tenths below ten. */
private fun rate(perSecond: Float): String {
    if (perSecond <= 0f) return "–"
    val places = if (perSecond < 10f) 1 else 0
    return java.text.NumberFormat.getNumberInstance().apply { minimumFractionDigits = places; maximumFractionDigits = places }.format(perSecond.toDouble())
}

@Composable
private fun HardwareRow(title: String, line: String, selected: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun use(hub: AiHub, next: AiSettings) {
    hub.settingsStore.set(next)
    // Whatever was open is let go of; the one chosen is opened when it's first asked something.
    hub.release()
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
}

@Composable
private fun ModelRow(
    model: AiModel, installed: Boolean, selected: Boolean, download: AiDownload?, suggested: Boolean, fit: Fit, slow: Boolean,
    onUse: () -> Unit, onDownload: () -> Unit, onStop: () -> Unit, onDelete: () -> Unit,
    guesser: AiModel? = null, guesserButton: @Composable (AiModel) -> Unit = {},
) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = installed, onClick = onUse).padding(vertical = 4.dp).testTag("ai-model-${model.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected && installed, onClick = onUse, enabled = installed)
        Column(Modifier.weight(1f)) {
            Text(model.name, style = MaterialTheme.typography.titleSmall)
            Text(
                tr("{0} · {1} · {2}", model.maker, Fmt.bytes(context, model.bytes).orEmpty(), model.licence),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(model.description, style = MaterialTheme.typography.bodySmall)
            if (model.forChips) Text(tr("Made for the graphics and AI chips: a little smaller, and quicker on them."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when {
                suggested -> Text(tr("Suggested for this device"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                fit == Fit.TOO_BIG -> Text(tr("Wants more memory than this device has"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                fit == Fit.TIGHT -> Text(tr("A tight fit: it may be slow, or close other apps"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                slow -> Text(tr("Better answers, but slow on this device"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DownloadProgress(download)
            if (guesser != null) {
                if (installed) guesserButton(guesser)
                else Text(tr("Comes with its guesser ({0}), so answers come quicker.", Fmt.bytes(context, guesser.bytes).orEmpty()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        when {
            installed -> IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, tr("Delete this model")) }
            download != null && download.error == null -> TextButton(onClick = onStop) { Text(tr("Stop")) }
            download != null -> TextButton(onClick = onDownload) { Text(tr("Try again")) }
            else -> TextButton(onClick = onDownload) { Text(tr("Download")) }
        }
    }
}

/**
 * The button that downloads a model's guesser, where it has one that isn't here yet; or how its download is getting
 * on. Nothing once it's here.
 */
@Composable
private fun GuesserButton(hub: AiHub, guesser: AiModel?, downloads: Map<String, AiDownload>, changed: Int) {
    if (guesser == null) return
    val context = LocalContext.current
    val download = downloads[guesser.id]
    val here = remember(changed, download) { hub.models.installed(guesser) }
    if (here) return
    if (download == null || download.error != null) {
        download?.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        TextButton(onClick = { hub.download(guesser) }, modifier = Modifier.testTag("ai-get-${guesser.id}")) {
            Text(if (download?.error != null) tr("Try again") else tr("Get its guesser ({0})", Fmt.bytes(context, guesser.bytes).orEmpty()))
        }
    } else {
        Text(tr("Getting its guesser"), style = MaterialTheme.typography.bodySmall)
        DownloadProgress(download)
    }
}

/**
 * Whether the model guesses its next few words ahead and checks them all in one go, so answers come quicker: with its
 * own guesser where it has one (downloaded with it, or with the button), or from the words said so far.
 */
@Composable
private fun GuessSettings(hub: AiHub, settings: AiSettings) {
    val downloads by hub.downloads.collectAsState()
    val changed by hub.filesChanged.collectAsState()
    val guessing by hub.guessing.collectAsState()
    var tried by remember { mutableIntStateOf(0) }
    val slower = remember(guessing, tried, settings.source, settings.hardware) { hub.guessingSlower(settings) }
    val ready = hub.ready(settings)
    // The chosen model's guesser, and whether it's in its file: from its file's start, for any but KoLib's own.
    val guesser by androidx.compose.runtime.produceState<AiModel?>(null, settings.source, changed) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { hub.guesserOf(settings) }
    }
    val inFile by androidx.compose.runtime.produceState(false, settings.source, changed) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { hub.guesserInFile(settings) }
    }
    fun turn(on: Boolean) {
        hub.settingsStore.set(settings.copy(guessAhead = on))
        if (on && slower) {
            hub.retryGuessing()
            tried++
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(12.dp)).clickable { turn(!settings.guessAhead) }.testTag("ai-guess-ahead"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(tr("Guess ahead"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("The model guesses its next few words and checks them all in one go, so answers come quicker. It guesses best with its own guesser, a small download made for it. Without one, it guesses from the words in the chat and the book."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (settings.guessAhead && ready) {
                val line = when {
                    guessing == dev.kolib.app.ai.Guessing.OWN -> tr("Guessing ahead with its own guesser.")
                    guessing == dev.kolib.app.ai.Guessing.WORDS -> tr("Guessing ahead from the words so far.")
                    slower -> tr("Guessing ahead made this model slower on this device, so KoLib stopped it. Turn it off and on to try again.")
                    inFile -> tr("This model has its own guesser in its file.")
                    guesser == null -> tr("There's no guesser for this model, so it guesses from the words alone.")
                    else -> null
                }
                line?.let {
                    val now = guessing != dev.kolib.app.ai.Guessing.NONE
                    Text(it, style = MaterialTheme.typography.bodySmall, color = if (now) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Switch(checked = settings.guessAhead, onCheckedChange = { turn(it) }, modifier = Modifier.testTag("ai-guess-ahead-switch"))
    }
    if (settings.guessAhead && ready) Column(Modifier.padding(start = 12.dp, top = 4.dp)) { GuesserButton(hub, guesser, downloads, changed) }
}

/**
 * Whether a book's passages are found by what they mean as well as by their words: it needs a small model of its
 * own, downloaded as it's turned on.
 */
@Composable
private fun MeaningSettings(hub: AiHub, settings: AiSettings) {
    val context = LocalContext.current
    val downloads by hub.downloads.collectAsState()
    val changed by hub.filesChanged.collectAsState()
    val model = AiModels.meaning
    val here = remember(changed, downloads[model.id]) { hub.models.installed(model) }
    fun turn(on: Boolean) {
        hub.settingsStore.set(settings.copy(meaning = on))
        if (on && !here && downloads[model.id] == null) hub.download(model)
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { turn(!settings.meaning) }.testTag("ai-meaning"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(tr("Find passages by what they mean"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("The AI finds the parts of a book that answer a question even when they say it in other words. It needs a small model of its own ({0}), and works through each book once as you read it.", Fmt.bytes(context, model.bytes).orEmpty()),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = settings.meaning, onCheckedChange = { turn(it) }, modifier = Modifier.testTag("ai-meaning-switch"))
    }
    if (settings.meaning && !here) {
        val download = downloads[model.id]
        Column(Modifier.padding(start = 12.dp, top = 4.dp)) {
            if (download == null || download.error != null) {
                download?.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = { hub.download(model) }) { Text(if (download?.error != null) tr("Try again") else tr("Download")) }
            } else {
                DownloadProgress(download)
            }
        }
    }
}

/**
 * Whether the AI may look things up online (off unless the user turns it on: then it's given no way to reach the
 * internet at all), and the user's own key for the search, if they have one.
 */
@Composable
private fun OnlineSettings(hub: AiHub, settings: AiSettings) {
    val links = androidx.compose.ui.platform.LocalUriHandler.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { hub.settingsStore.set(settings.copy(online = !settings.online)) }.testTag("ai-online"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(tr("Look things up online"), style = MaterialTheme.typography.titleSmall)
            Text(
                tr("The AI can search the web and read the pages it finds, when you ask it to or when a question needs it. What it searches for goes to Tavily and Wikipedia. Off, it can't reach the internet at all."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = settings.online, onCheckedChange = { hub.settingsStore.set(settings.copy(online = it)) }, modifier = Modifier.testTag("ai-online-switch"))
    }
    if (settings.online) {
        OutlinedTextField(
            value = settings.searchKey, onValueChange = { hub.settingsStore.set(hub.settings.value.copy(searchKey = it.trim())) },
            label = { Text(tr("Tavily key (if you have one)")) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("ai-search-key"),
        )
        Note(tr("Without a key it can search the web a few times a day, and Wikipedia after that. A free key from Tavily lets it search 1,000 times a month."))
        TextButton(onClick = { runCatching { links.openUri("https://app.tavily.com") } }) { Text(tr("Get a free key")) }
        if (settings.usesServer) Note(tr("Only models on this device can look things up for now."))
    }
}

@Composable
private fun ServerFields(hub: AiHub, settings: AiSettings) {
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<List<String>>(emptyList()) }
    var finding by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    Note(tr("For Ollama, LM Studio or llama.cpp on a computer of yours, or any service that speaks the OpenAI chat API. The words you look up and the pages around them are sent to it."))
    OutlinedTextField(
        value = settings.serverAddress, onValueChange = { hub.settingsStore.set(settings.copy(serverAddress = it)) },
        label = { Text(tr("Address")) }, placeholder = { Text("http://192.168.1.20:11434") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth().testTag("ai-server-address"),
    )
    OutlinedTextField(
        value = settings.serverKey, onValueChange = { hub.settingsStore.set(settings.copy(serverKey = it)) },
        label = { Text(tr("Key (if it needs one)")) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    )
    val find = {
        finding = true
        problem = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { ServerEngine.models(settings.serverAddress, settings.serverKey) } }
            finding = false
            found = result.getOrDefault(emptyList())
            if (found.isNotEmpty()) menu = true
            else problem = result.exceptionOrNull()?.message ?: tr("The server didn't list any models. Type the model's name.")
        }
        Unit
    }
    OutlinedTextField(
        value = settings.serverModel, onValueChange = { hub.settingsStore.set(settings.copy(serverModel = it)) },
        label = { Text(tr("Model")) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("ai-server-model"),
    )
    androidx.compose.foundation.layout.Box {
        TextButton(enabled = settings.serverAddress.isNotBlank() && !finding, onClick = find) {
            Text(if (finding) tr("Looking…") else tr("See the server's models"))
        }
        KoLibMenu(expanded = menu, onDismissRequest = { menu = false }) {
            found.forEach { name ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    menu = false
                    hub.settingsStore.set(hub.settings.value.copy(serverModel = name))
                })
            }
        }
    }
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
    val filled = settings.serverAddress.isNotBlank() && settings.serverModel.isNotBlank()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = filled) { use(hub, settings.copy(source = "server")) }.padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Start,
    ) {
        RadioButton(selected = settings.usesServer, onClick = { use(hub, settings.copy(source = "server")) }, enabled = filled)
        Text(tr("Use this server"), style = MaterialTheme.typography.titleSmall)
    }
}

/** What a file the user picked is called. */
internal fun displayName(context: android.content.Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
