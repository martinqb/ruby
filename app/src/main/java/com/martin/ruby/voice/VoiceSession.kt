package com.martin.ruby.voice

import android.content.Context
import android.os.SystemClock
import com.martin.ruby.decision.ContextState
import com.martin.ruby.decision.ContextStatus
import com.martin.ruby.log.SensingLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the screen shows about Ruby's voice and ears. */
data class VoiceUi(
    val prefs: VoicePrefs = VoicePrefs(),
    val speaking: Boolean = false,
    val listening: Boolean = false,
    /** The words heard so far while listening. */
    val heard: String = "",
    /** A short note after listening, e.g. "Didn't catch that", or null. */
    val note: String? = null,
    /** Why Ruby can't speak, or null. */
    val problem: String? = null,
    /**
     * The voice actually speaking: Android text-to-speech stands in for Kokoro until
     * Kokoro is downloaded. Null before the settings are read.
     */
    val usingEngine: VoiceEngine? = null,
    val canListen: Boolean = true,
    /** True once her voice can actually be heard (not while the first words are being made). */
    val sounding: Boolean = false,
    /** True while the voice itself is loading. */
    val loading: Boolean = false,
    /** True while a reply is being read aloud as it arrives. */
    val readingReply: Boolean = false,
    /** True if speech recognition happens on the phone. */
    val listensOnDevice: Boolean = true,
)

/**
 * Ruby's voice and ears for the whole app: which [RubyVoice] is in use, when replies are
 * read aloud ([SpeakMode]), and listening with [RubyEars]. Everything here runs on the
 * main thread.
 */
object VoiceSession {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _ui = MutableStateFlow(VoiceUi())
    val ui: StateFlow<VoiceUi> = _ui.asStateFlow()

    private var appContext: Context? = null
    private var voice: RubyVoice? = null
    /** What the current [voice] was made for. Changing Kokoro's speaker keeps the voice (it's instant). */
    private var voiceKey: VoiceEngine? = null

    /** A Kokoro voice just for samples in the voice browser, when Ruby's own voice isn't Kokoro. */
    private var sampler: KokoroVoice? = null
    private var lastPrefs: VoicePrefs? = null
    private var voiceWatch: Job? = null
    private var ears: RubyEars? = null

    /** The car's pause button and the like stop her while she talks. */
    private var buttons: MediaButtons? = null

    /** What she's saying, for the car's screen while she talks. */
    private var talkingAbout = DEFAULT_TALKING

    /** Splits the reply being spoken into sentences; null when this reply isn't spoken. */
    private var chunker: SpeechChunker? = null

    /** Starts watching the voice settings. Safe to call more than once. */
    fun start(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        buttons = MediaButtons(app) { stopSpeaking() }
        ears = AndroidSpeechEars(app).also { e ->
            _ui.update { it.copy(canListen = e.available, listensOnDevice = e.onDevice) }
        }
        scope.launch {
            VoiceSettings(app).prefs.collect { prefs ->
                _ui.update { it.copy(prefs = prefs) }
                useVoice(app, prefs)
            }
        }
    }

    fun save(context: Context, prefs: VoicePrefs) {
        scope.launch { VoiceSettings(context.applicationContext).save(prefs) }
    }

    /** Whether to read the coming reply aloud. [spoken] means the user talked rather than typed. */
    fun shouldSpeak(spoken: Boolean): Boolean = when (_ui.value.prefs.mode) {
        SpeakMode.OFF -> false
        SpeakMode.ALWAYS -> true
        SpeakMode.AUTO -> spoken || inVehicle()
    }

    /** A reply is starting; read it aloud as it arrives if [speak]. */
    fun replyStarted(speak: Boolean) = onMain {
        voice?.stop()
        chunker = if (speak) SpeechChunker() else null
        replyArrived = false
        _ui.update { it.copy(readingReply = speak) }
    }

    /** Whether this reply's first words have arrived yet (for timing the first sound). */
    private var replyArrived = false

    /** More of the reply has arrived. Can be called from any thread. */
    fun replyProgress(soFar: String) {
        val now = SystemClock.elapsedRealtime()
        onMain {
            if (chunker != null && !replyArrived && soFar.isNotBlank()) {
                replyArrived = true
                voice?.noteReplyArrived(now)
            }
            chunker?.feed(soFar)?.forEach { say(it) }
        }
    }

    fun replyFinished() = onMain {
        chunker?.finish()?.forEach { say(it) }
        chunker = null
        _ui.update { it.copy(readingReply = false) }
    }

    /** The reply failed; if it was being spoken, say why instead. */
    fun replyFailed(message: String) = onMain {
        if (chunker != null) {
            voice?.stop()
            say(if (message.startsWith("Sorry")) message else "Sorry. $message")
        }
        chunker = null
        _ui.update { it.copy(readingReply = false) }
    }

    /** Reads [text] aloud now, e.g. the Play button on a reply. */
    fun play(text: String) {
        chunker = null
        voice?.stop()
        val c = SpeechChunker()
        (c.feed(text) + c.finish()).forEach { say(it) }
    }

    /** What she has said lately (the last few sentences), so listening can tell her own echo from the user. */
    private val said = StringBuilder()

    private fun say(text: String) {
        said.append(' ').append(text)
        if (said.length > SAID_KEPT) said.delete(0, said.length - SAID_KEPT)
        voice?.say(text)
    }

    /** Her last few sentences (see [said]). Main thread. */
    fun recentlySaid(): String = said.toString()

    /** Shows a short note under the Talk button, like after listening. */
    fun showNote(text: String) = _ui.update { it.copy(note = text) }

    /**
     * Speaks [text] from anywhere, even with Ruby's screen closed (the morning briefing):
     * starts the voice if it isn't yet, waits for it, then speaks.
     */
    suspend fun speakWhenReady(context: Context, text: String, what: String = DEFAULT_TALKING) {
        withContext(Dispatchers.Main) { start(context) }
        withTimeoutOrNull(10_000) { ui.first { it.usingEngine != null } }
        withContext(Dispatchers.Main) {
            talkingAbout = what
            play(text)
        }
    }

    /** When she was last stopped (Stop talking, the car's controls, talking over her...), elapsedRealtime. */
    @Volatile var lastStoppedAt = 0L
        private set

    fun stopSpeaking() {
        lastStoppedAt = SystemClock.elapsedRealtime()
        chunker = null
        voice?.stop()
        _ui.update { it.copy(readingReply = false) }
    }

    /**
     * How loud things are right now, for the orb: the user while listening, Ruby while she
     * can be heard, else -1 (none). Main thread; called every frame.
     */
    fun liveLevel(): Float {
        val ui = _ui.value
        return when {
            ui.listening -> ears?.level ?: -1f
            ui.speaking && ui.sounding -> voice?.level() ?: -1f
            else -> -1f
        }
    }

    /**
     * Listens once; [onHeard] gets what the user said, or [onNothing] is called if nothing usable
     * was heard. Needs the microphone permission.
     */
    fun listen(onNothing: () -> Unit = {}, onHeard: (String) -> Unit) {
        val e = ears ?: return
        stopSpeaking() // so she doesn't hear herself
        _ui.update { it.copy(listening = true, heard = "", note = null, listensOnDevice = e.onDevice) }
        e.listen(object : RubyEars.Listener {
            override fun onPartial(text: String) = _ui.update { it.copy(heard = text) }

            override fun onResult(text: String) {
                _ui.update { it.copy(listening = false, heard = "", listensOnDevice = e.onDevice) }
                onHeard(text)
            }

            override fun onError(message: String) {
                _ui.update { it.copy(listening = false, heard = "", note = message, listensOnDevice = e.onDevice) }
                onNothing()
            }
        })
    }

    /** Stops listening and uses what was heard so far. */
    fun finishListening() {
        ears?.stop()
    }

    fun cancelListening() {
        ears?.cancel()
        _ui.update { it.copy(listening = false, heard = "") }
    }

    fun dismissNote() = _ui.update { it.copy(note = null) }

    /**
     * Plays [speaker]'s sample line, on the phone and offline, for the voice browser. Uses Ruby's
     * own Kokoro voice when that's what she speaks with (so the model is already loaded), or a
     * separate one otherwise. Returns false if Kokoro isn't downloaded.
     */
    fun sample(context: Context, speaker: KokoroSpeaker): Boolean {
        val app = context.applicationContext
        if (!KokoroModel.isInstalled(app)) return false
        onMain {
            val own = voice as? KokoroVoice
            val v = own ?: sampler ?: KokoroVoice(app, speaker).also { sampler = it }
            if (own == null) voice?.stop()
            v.sample(speaker.language.sample(speaker.label), speaker)
        }
        return true
    }

    /** Stops a sample; the voice browser calls it when it closes. */
    fun stopSample() = onMain {
        sampler?.close()
        sampler = null
        (voice as? KokoroVoice)?.stop()
    }

    /** The Kokoro model finished downloading: switch to it if it's the chosen voice. */
    fun kokoroInstalled(context: Context) = onMain {
        lastPrefs?.let { useVoice(context.applicationContext, it) }
    }

    private fun useVoice(context: Context, prefs: VoicePrefs) {
        lastPrefs = prefs
        // Kokoro needs its model; until it's downloaded, Android text-to-speech speaks.
        val engine = if (prefs.engine == VoiceEngine.KOKORO && !KokoroModel.isInstalled(context)) VoiceEngine.ANDROID else prefs.engine
        val key = engine
        val speakerChanged = (voice as? KokoroVoice)?.let { it.speaker != prefs.kokoroSpeaker } == true
        if (speakerChanged) {
            (voice as KokoroVoice).setSpeaker(prefs.kokoroSpeaker)
            SensingLog.add("Voice: Kokoro ${prefs.kokoroSpeaker.label} (${prefs.kokoroSpeaker.id}).")
        }
        if (voiceKey != key || voice == null) {
            voice?.close()
            voiceWatch?.cancel()
            val v = engine.create(context, prefs)
            voice = v
            voiceKey = key
            _ui.update { it.copy(usingEngine = engine) }
            SensingLog.add(
                "Voice: using ${engine.label}" + if (engine == VoiceEngine.KOKORO) " (${prefs.kokoroSpeaker.label})." else "."
            )
            voiceWatch = scope.launch {
                launch {
                    v.speaking.collect { s ->
                        _ui.update { it.copy(speaking = s) }
                        buttons?.talking(s, talkingAbout)
                        if (!s) talkingAbout = DEFAULT_TALKING
                    }
                }
                launch { v.problem.collect { p -> _ui.update { it.copy(problem = p) } } }
                launch { v.sounding.collect { s -> _ui.update { it.copy(sounding = s) } } }
                launch { v.loading.collect { l -> _ui.update { it.copy(loading = l) } } }
            }
        }
        voice?.setStyle(prefs.style)
    }

    private fun inVehicle(): Boolean = ContextStatus.reading.value?.state?.kind in
        setOf(ContextState.Kind.DRIVING, ContextState.Kind.IN_VEHICLE)

    private const val DEFAULT_TALKING = "Ruby is talking"
    private const val SAID_KEPT = 600

    private fun onMain(block: () -> Unit) {
        scope.launch { block() }
    }
}
