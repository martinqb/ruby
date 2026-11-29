package com.martin.ruby.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.martin.ruby.BuildConfig
import com.martin.ruby.ai.AiEngine
import com.martin.ruby.chat.ApiKeyStore
import com.martin.ruby.chat.ChatSession
import com.martin.ruby.chat.ChatTurn
import com.martin.ruby.chat.ChatUi
import com.martin.ruby.ui.orb.OrbTheme
import com.martin.ruby.voice.KokoroModel
import com.martin.ruby.voice.KokoroLanguage
import com.martin.ruby.voice.KokoroSpeaker
import com.martin.ruby.voice.SpeakMode
import com.martin.ruby.voice.VoiceEngine
import com.martin.ruby.voice.VoicePrefs
import com.martin.ruby.voice.VoiceStyle
import com.martin.ruby.voice.VoiceUi

/** Everything the user can do on the chat screen. */
data class ChatActions(
    val onSend: (String) -> Boolean = { false },
    val onSaveKey: (String) -> Unit = {},
    val onForgetKey: () -> Unit = {},
    val onNewConversation: () -> Unit = {},
    val onDismissError: () -> Unit = {},
    /** Start listening (the microphone permission is already granted). */
    val onTalk: () -> Unit = {},
    /** Ask Android for the microphone permission, then start listening if granted. */
    val onAllowMic: () -> Unit = {},
    val onDoneTalking: () -> Unit = {},
    val onCancelTalking: () -> Unit = {},
    val onDismissNote: () -> Unit = {},
    val onPlay: (String) -> Unit = {},
    /** Stops an on-phone model that's loading or thinking. */
    val onCancelReply: () -> Unit = {},
    val onStopSpeaking: () -> Unit = {},
    val onSaveVoice: (VoicePrefs) -> Unit = {},
    val onTestVoice: () -> Unit = {},
    val onDownloadKokoro: () -> Unit = {},
    val onCancelKokoro: () -> Unit = {},
    val onBack: () -> Unit = {},
    /** Claude or Free mode. */
    val onChooseEngine: (AiEngine) -> Unit = {},
    /** Checks whether Free mode is on this phone (quick). */
    val onCheckFreeMode: () -> Unit = {},
    /** Downloads Free mode's model (asked for by the user). */
    val onDownloadFree: () -> Unit = {},
    /** "Use Claude for this one": a reminder Free mode couldn't do. */
    val onUseClaude: () -> Unit = {},
    val onDeclineOffer: () -> Unit = {},
    /** Opens the Models screen (on-phone and cloud/PC models). */
    val onOpenModels: () -> Unit = {},
)

/** Chatting with Claude, as Ruby, by typing or talking. Asks for an API key first if there isn't one. */
@Composable
fun ChatScreen(
    ui: ChatUi,
    voice: VoiceUi,
    hasMicPermission: Boolean,
    context: String?,
    actions: ChatActions,
    modifier: Modifier = Modifier,
) {
    var changingKey by rememberSaveable { mutableStateOf(false) }
    var showVoice by rememberSaveable { mutableStateOf(false) }
    var showAi by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize().imePadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            TextButton(onClick = actions.onBack) { Text("Back") }
            // Wraps onto a second line on narrow phones.
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                if (voice.speaking) TextButton(onClick = actions.onStopSpeaking) { Text("Stop talking") }
                TextButton(onClick = { showAi = true }) { Text("AI") }
                if (ui.canChat && !changingKey) {
                    TextButton(onClick = actions.onNewConversation, enabled = !ui.sending && ui.turns.isNotEmpty()) {
                        Text("New chat")
                    }
                    TextButton(onClick = { showVoice = true }) { Text("Voice") }
                    if (BuildConfig.DEBUG && ui.turns.isNotEmpty()) {
                        // Checks the safety net for Anthropic refusing earlier thinking.
                        var armed by remember(ui.turns.size) { mutableStateOf(ChatSession.breakNextMessage) }
                        TextButton(onClick = {
                            ChatSession.breakNextMessage = true
                            armed = true
                        }) { Text(if (armed) "Next message: changed tools" else "Test: change tools (debug)") }
                    }
                    if (ui.hasKey == true) TextButton(onClick = { changingKey = true }) { Text("Change key") }
                }
            }
        }
        Text(
            "Chat with Ruby" + if (ui.engine != AiEngine.CLAUDE) " · " + ui.engineLabel else "",
            style = MaterialTheme.typography.headlineSmall,
        )

        when {
            ui.hasKey == null && ui.engine == AiEngine.CLAUDE -> Unit // still checking
            !ui.canChat || changingKey -> ApiKeyForm(
                replacing = ui.hasKey == true,
                onSave = { key ->
                    actions.onSaveKey(key)
                    changingKey = false
                },
                onForget = {
                    actions.onForgetKey()
                    changingKey = false
                },
                onCancel = { changingKey = false },
            )
            else -> Conversation(ui, voice, hasMicPermission, context, actions, Modifier.weight(1f))
        }
    }

    ChatErrorDialog(ui, actions.onDismissError)
    if (showVoice) VoiceSettingsDialog(voice, actions, onClose = { showVoice = false })
    if (showAi) AiEngineDialog(ui, actions, onClose = { showAi = false })
}

/** Shown when a reply failed, on whichever screen the chat is on. */
@Composable
internal fun ChatErrorDialog(ui: ChatUi, onDismiss: () -> Unit) {
    ui.error?.let { error ->
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Ruby couldn't answer") },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        )
    }
}

/** Ruby's voice and orb settings. */
@Composable
internal fun VoiceSettingsDialog(voice: VoiceUi, actions: ChatActions, onClose: () -> Unit) {
    val appContext = LocalContext.current.applicationContext
    val kokoroFlow = remember { KokoroModel.state(appContext) }
    val kokoro by kokoroFlow.collectAsState(initial = KokoroModel.State.NotInstalled)
    VoiceDialog(
        voice = voice,
        kokoro = kokoro,
        onSave = actions.onSaveVoice,
        onTest = actions.onTestVoice,
        onDownloadKokoro = actions.onDownloadKokoro,
        onCancelKokoro = actions.onCancelKokoro,
        onClose = onClose,
    )
}

@Composable
private fun Conversation(
    ui: ChatUi,
    voice: VoiceUi,
    hasMicPermission: Boolean,
    context: String?,
    actions: ChatActions,
    modifier: Modifier,
) {
    val listState = rememberLazyListState()
    val itemCount = ui.turns.size + if (ui.replying != null) 1 else 0

    // Keep the newest message in view, including while a reply streams in.
    LaunchedEffect(itemCount, ui.replying?.length) {
        if (itemCount > 0) listState.scrollToItem(itemCount - 1, Int.MAX_VALUE)
    }

    Text(
        if (ui.engine == AiEngine.FREE) {
            "Free mode: Gemini Nano answers on this phone, with what Ruby senses you're doing" +
                (if (context != null) " (now: $context)" else "") + " and a few related past messages from " +
                "memory. Nothing is sent to Claude unless Free mode isn't available or you say yes."
        } else {
            "Each message goes to Anthropic's Claude along with what Ruby senses you're doing" +
                (if (context != null) " (now: $context)" else "") + " and a few related past messages " +
                "from memory. Nothing else from the phone's sensors is sent."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(12.dp))

    Box(modifier.fillMaxWidth()) {
        if (itemCount == 0) {
            Text(
                "Ask Ruby anything: type, or tap Talk. Messages and replies are saved to memory.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(ui.turns) { _, turn -> Bubble(turn, onPlay = actions.onPlay) }
            ui.replying?.let { soFar ->
                item { Bubble(ChatTurn(fromUser = false, text = soFar.ifEmpty { "…" }), onPlay = null) }
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    ChatInput(ui, voice, hasMicPermission, actions)
}

/**
 * While an on-phone model loads or thinks: "Thinking… 12 s" (or "Loading Gemma 4 E2B… 5 s"),
 * counting up each second, with Cancel. Ruby stops it herself after a minute without an answer.
 */
@Composable
private fun Waiting(waiting: com.martin.ruby.chat.Waiting, onCancel: () -> Unit) {
    var now by remember(waiting) { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(waiting) {
        while (true) {
            now = android.os.SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(1_000)
        }
    }
    val seconds = ((now - waiting.since) / 1000).coerceAtLeast(0)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("waiting")) {
        Text(
            (waiting.loading?.let { "Loading $it…" } ?: "Thinking…") + " $seconds s",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onCancel, modifier = Modifier.testTag("cancel-reply")) { Text("Cancel") }
    }
    Spacer(Modifier.height(4.dp))
}

/**
 * The chat box: type and Send, or tap Talk and speak; while listening, what's heard so far
 * with Done and Cancel. Used on the chat screen and under Ruby's orb on the main screen.
 */
@Composable
internal fun ChatInput(ui: ChatUi, voice: VoiceUi, hasMicPermission: Boolean, actions: ChatActions) {
    var draft by rememberSaveable { mutableStateOf("") }
    var explainMic by remember { mutableStateOf(false) }
    if (voice.listening) {
        Listening(voice, actions)
        return
    }
    if (ui.claudeOffer != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = actions.onUseClaude, enabled = !ui.sending) { Text("Use Claude for this one") }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = actions.onDeclineOffer) { Text("No thanks") }
        }
        Spacer(Modifier.height(4.dp))
    }
    ui.waiting?.let { waiting -> Waiting(waiting, actions.onCancelReply) }
    voice.note?.let { note ->
        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(4.dp))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = draft,
            onValueChange = {
                draft = it
                if (voice.note != null) actions.onDismissNote()
            },
            label = { Text("Message") },
            maxLines = 5,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        // One button: Talk when there's nothing typed, Send when there is.
        if (draft.isBlank() && voice.canListen) {
            Button(
                onClick = { if (hasMicPermission) actions.onTalk() else explainMic = true },
                enabled = !ui.sending,
            ) { Text("Talk") }
        } else {
            Button(
                onClick = { if (actions.onSend(draft)) draft = "" },
                enabled = draft.isNotBlank() && !ui.sending,
            ) { Text(if (ui.sending) "…" else "Send") }
        }
    }

    if (explainMic) {
        AlertDialog(
            onDismissRequest = { explainMic = false },
            title = { Text("Talk to Ruby") },
            text = {
                Text(
                    "Ruby needs the microphone to hear you. She only listens after you tap Talk, " +
                        "until you stop speaking."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    explainMic = false
                    actions.onAllowMic()
                }) { Text("Allow microphone") }
            },
            dismissButton = { TextButton(onClick = { explainMic = false }) { Text("Not now") } },
        )
    }
}

@Composable
private fun Listening(voice: VoiceUi, actions: ChatActions) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        Text(
            "Listening…",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        Text(
            voice.heard.ifEmpty { "Go ahead." },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        Text(
            if (voice.listensOnDevice) "Your voice is turned into text on this phone."
            else "This phone's speech service turns your voice into text; it may send the audio to its maker.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        Spacer(Modifier.height(8.dp))
        Row {
            Button(onClick = actions.onDoneTalking) { Text("Done") }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = actions.onCancelTalking) { Text("Cancel") }
        }
    }
}

@Composable
private fun Bubble(turn: ChatTurn, onPlay: ((String) -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (turn.fromUser) Alignment.End else Alignment.Start) {
        SelectionContainer {
            Text(
                turn.text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (turn.fromUser) colors.onPrimaryContainer else colors.onSurface,
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .background(
                        if (turn.fromUser) colors.primaryContainer else colors.surfaceVariant,
                        RoundedCornerShape(16.dp),
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
        if (turn.memoriesUsed > 0) {
            Text(
                if (turn.memoriesUsed == 1) "Used 1 memory" else "Used ${turn.memoriesUsed} memories",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, end = 4.dp),
            )
        }
        turn.actions.forEach { action ->
            Text(
                action,
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp),
            )
        }
        if (!turn.fromUser && onPlay != null) {
            TextButton(onClick = { onPlay(turn.text) }) { Text("Play") }
        }
    }
}

/** When Ruby speaks, which voice she uses, and how she sounds. */
@Composable
private fun VoiceDialog(
    voice: VoiceUi,
    kokoro: KokoroModel.State,
    onSave: (VoicePrefs) -> Unit,
    onTest: () -> Unit,
    onDownloadKokoro: () -> Unit,
    onCancelKokoro: () -> Unit,
    onClose: () -> Unit,
) {
    val prefs = voice.prefs
    var speed by remember { mutableFloatStateOf(prefs.style.speed) }
    var pitch by remember { mutableFloatStateOf(prefs.style.pitch) }
    val usingKokoro = voice.usingEngine == VoiceEngine.KOKORO

    fun saveStyle() = onSave(prefs.copy(style = VoiceStyle(speed = speed, pitch = pitch)))

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Ruby's voice and orb") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Read replies aloud", style = MaterialTheme.typography.titleSmall)
                SpeakMode.entries.forEach { mode ->
                    Choice(mode.label, mode.explained, selected = prefs.mode == mode) { onSave(prefs.copy(mode = mode)) }
                }

                Spacer(Modifier.height(12.dp))
                Text("Voice", style = MaterialTheme.typography.titleSmall)
                // The Kokoro voices' status sits with them, whichever voice is chosen, so it's clear
                // what it belongs to (and Kokoro can be downloaded before switching to it).
                KokoroDownload(kokoro, onDownloadKokoro, onCancelKokoro)
                val chosen = prefs.kokoroSpeaker
                Choice(
                    "Kokoro: ${chosen.label}" + if (chosen == KokoroSpeaker.DEFAULT) " (Ruby's default)" else "",
                    "${chosen.sex}, ${chosen.language.label}. Made on this phone; works offline.",
                    selected = prefs.engine == VoiceEngine.KOKORO,
                ) { onSave(prefs.copy(engine = VoiceEngine.KOKORO)) }
                if (chosen.language == KokoroLanguage.SPANISH) {
                    Text(VoiceBrowserText.spanishNote(chosen), style = MaterialTheme.typography.bodySmall)
                }
                var browsing by rememberSaveable { mutableStateOf(false) }
                OutlinedButton(onClick = { browsing = true }, enabled = kokoro == KokoroModel.State.Installed) {
                    Text("Browse voices (${KokoroSpeaker.entries.size})")
                }
                if (browsing) {
                    VoiceBrowser(
                        chosen = if (prefs.engine == VoiceEngine.KOKORO) chosen else null,
                        onUse = { onSave(prefs.copy(engine = VoiceEngine.KOKORO, kokoroSpeaker = it)) },
                        onClose = { browsing = false },
                    )
                }
                Choice(
                    VoiceEngine.ANDROID.label,
                    "The phone's own voice, set in Android's text-to-speech settings.",
                    selected = prefs.engine == VoiceEngine.ANDROID,
                ) { onSave(prefs.copy(engine = VoiceEngine.ANDROID)) }

                Spacer(Modifier.height(12.dp))
                Text("Speed: %.1f×".format(speed), style = MaterialTheme.typography.titleSmall)
                Slider(value = speed, onValueChange = { speed = it }, onValueChangeFinished = ::saveStyle, valueRange = 0.5f..2.0f)
                // Kokoro has no pitch setting.
                if (!usingKokoro) {
                    Text("Pitch: %.1f×".format(pitch), style = MaterialTheme.typography.titleSmall)
                    Slider(value = pitch, onValueChange = { pitch = it }, onValueChangeFinished = ::saveStyle, valueRange = 0.5f..1.5f)
                }
                voice.problem?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onTest) { Text("Test voice") }

                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(value = prefs.showOrb, role = Role.Switch) { onSave(prefs.copy(showOrb = it)) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Show Ruby's orb", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "An animated orb on the main screen that shows when she's listening, thinking " +
                                "or talking. It only moves while Ruby is open on screen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = prefs.showOrb, onCheckedChange = null)
                }
                if (prefs.showOrb) {
                    Spacer(Modifier.height(8.dp))
                    Text("Orb colors", style = MaterialTheme.typography.titleSmall)
                    OrbTheme.entries.forEach { theme ->
                        Choice(theme.label, theme.explained, selected = prefs.orbTheme == theme) {
                            onSave(prefs.copy(orbTheme = theme))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}

/** A radio-button row with a line of explanation. */
@Composable
private fun Choice(label: String, explained: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(explained, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Whether the Kokoro voices are downloaded, and the button to do it; shown above them. */
@Composable
private fun KokoroDownload(state: KokoroModel.State, onDownload: () -> Unit, onCancel: () -> Unit) {
    val small = MaterialTheme.typography.bodySmall
    Column(Modifier.padding(top = 4.dp, bottom = 2.dp)) {
        when (state) {
            KokoroModel.State.Installed -> Text("Kokoro voices: downloaded.", style = small)
            KokoroModel.State.NotInstalled -> {
                Text(
                    "Kokoro voices: not downloaded yet. A one-time download of 126 MB (about 150 MB on the " +
                        "phone), over Wi-Fi. Until then, Ruby uses the phone's own voice.",
                    style = small,
                )
                OutlinedButton(onClick = onDownload) { Text("Download Kokoro voice") }
            }
            is KokoroModel.State.Downloading -> {
                Text(
                    "Kokoro voices: " + when {
                        state.waitingForWifi -> "waiting for Wi-Fi to download…"
                        state.fraction == null -> "starting the download…"
                        state.fraction >= 1f -> "unpacking…"
                        else -> "downloading, ${(state.fraction * 100).toInt()}%"
                    },
                    style = small,
                )
                state.fraction?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
            is KokoroModel.State.Failed -> {
                Text("Kokoro voices: the download didn't work. ${state.why}", style = small, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = onDownload) { Text("Try again") }
            }
        }
    }
}

@Composable
private fun ApiKeyForm(replacing: Boolean, onSave: (String) -> Unit, onForget: () -> Unit, onCancel: () -> Unit) {
    var key by remember { mutableStateOf("") }
    val looksRight = key.trim().startsWith(ApiKeyStore.KEY_PREFIX)

    Spacer(Modifier.height(16.dp))
    Text(
        "Ruby talks to Claude with your own Anthropic API key. Make one at console.anthropic.com " +
            "(API keys), then paste it here. It's saved encrypted on this phone only and isn't " +
            "included in backups.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = key,
        onValueChange = { key = it },
        label = { Text("API key") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        isError = key.isNotBlank() && !looksRight,
        supportingText = {
            if (key.isNotBlank() && !looksRight) Text("Anthropic keys start with ${ApiKeyStore.KEY_PREFIX}")
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    Row {
        Button(onClick = { onSave(key) }, enabled = looksRight) { Text("Save key") }
        if (replacing) {
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onCancel) { Text("Cancel") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onForget) { Text("Remove key", color = MaterialTheme.colorScheme.error) }
        }
    }
}
