package com.martin.ruby.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.martin.ruby.log.SensingLog
import com.martin.ruby.voice.KokoroLanguage
import com.martin.ruby.voice.KokoroModel
import com.martin.ruby.voice.KokoroSpeaker
import com.martin.ruby.voice.VoiceSession

/** The voice browser's words, kept apart for tests. */
object VoiceBrowserText {

    /** What a Spanish voice does with Ruby's replies, shown when one is chosen. */
    fun spanishNote(voice: KokoroSpeaker): String =
        "${voice.label} speaks Spanish replies in Spanish, with Spanish pronunciation. Ruby still answers in " +
            "English unless you ask her to answer in Spanish, and English replies in this voice sound like " +
            "English with a Spanish accent."

    fun heading(language: KokoroLanguage, count: Int) = "${language.label} ($count)"

    fun line(voice: KokoroSpeaker, chosen: Boolean): String =
        "${voice.sex} · ${voice.id}" + (if (voice == KokoroSpeaker.DEFAULT) " · Ruby's default" else "") +
            if (chosen) " · In use" else ""
}

/**
 * Every Kokoro voice Ruby offers, by language: each with Play sample (a short line in its own
 * language, made on the phone, offline) and Use this voice (instant: all the voices are in the one
 * file Kokoro already has loaded). A new language shows up here as a new section by itself.
 */
@Composable
fun VoiceBrowser(chosen: KokoroSpeaker?, onUse: (KokoroSpeaker) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val count = remember { KokoroModel.voiceCount(context) }
    var justChosen by remember { mutableStateOf<KokoroSpeaker?>(null) }
    DisposableEffect(Unit) {
        SensingLog.add("Voice browser: the voices file has ${count ?: "an unreadable number of"} voices.")
        onDispose { VoiceSession.stopSample() }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Browse voices", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("Done") }
                }
                Text(
                    "All made on this phone and work offline. Play a sample, then Use this voice.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val spanishChosen = (justChosen ?: chosen)?.takeIf { it.language == KokoroLanguage.SPANISH }
                spanishChosen?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(VoiceBrowserText.spanishNote(it), style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.weight(1f)) {
                    KokoroSpeaker.byLanguage().forEach { (language, voices) ->
                        item(key = language.name) {
                            Text(
                                VoiceBrowserText.heading(language, voices.size),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                            )
                        }
                        items(voices, key = { it.name }) { voice ->
                            VoiceRow(
                                voice = voice,
                                inUse = voice == (justChosen ?: chosen),
                                installed = voice.installed(count),
                                onPlay = { VoiceSession.sample(context, voice) },
                                onUse = {
                                    justChosen = voice
                                    onUse(voice)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(voice: KokoroSpeaker, inUse: Boolean, installed: Boolean, onPlay: () -> Unit, onUse: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("voice-${voice.id}")) {
        Text(
            voice.label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (inUse) FontWeight.Bold else FontWeight.Normal,
        )
        Text(
            if (installed) VoiceBrowserText.line(voice, inUse) else "${voice.id}: not in the voices file on this phone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
            OutlinedButton(onClick = onPlay, enabled = installed) { Text("Play sample") }
            if (inUse) {
                Button(onClick = {}, enabled = false) { Text("In use") }
            } else {
                Button(onClick = onUse, enabled = installed) { Text("Use this voice") }
            }
        }
        Spacer(Modifier.width(1.dp))
        HorizontalDivider(Modifier.padding(top = 6.dp))
    }
}
