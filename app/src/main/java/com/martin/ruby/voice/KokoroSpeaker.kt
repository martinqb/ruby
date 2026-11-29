package com.martin.ruby.voice

/**
 * The languages the voice browser groups Kokoro's voices by. Kokoro names its voices by
 * language and sex: "af_heart" is American English, female; "em_alex" is Spanish, male. Adding
 * a language later (British English, French, ...) is a new entry here, its voices in
 * [KokoroSpeaker], and, unless it's English, a way to turn its text into sounds (as
 * [KokoroSpanish] does for Spanish).
 */
enum class KokoroLanguage(val label: String) {
    AMERICAN_ENGLISH("American English"),
    SPANISH("Spanish");

    /** The line a voice says when you tap Play sample: in its own language. */
    fun sample(name: String): String = when (this) {
        AMERICAN_ENGLISH -> "Hi, I'm $name. This is how Ruby would sound with my voice."
        SPANISH -> "Hola, soy $name. Así sonaría Ruby con mi voz. ¿Qué tal el día de hoy?"
    }
}

/**
 * A Kokoro voice Ruby can use. [sid] is its speaker number in Kokoro v1.0's voices file (as
 * sherpa-onnx packs it), [id] Kokoro's own name for it. The enum's names are what the settings
 * save, so HEART and NICOLE, the first two, keep their names.
 *
 * All 20 American English voices and the 3 Spanish ones. The voices file on the phone already
 * has all 54 of Kokoro's voices; the other languages are left out for now.
 */
enum class KokoroSpeaker(val sid: Int, val id: String, val female: Boolean, val language: KokoroLanguage) {
    HEART(3, "af_heart", true, KokoroLanguage.AMERICAN_ENGLISH),
    NICOLE(6, "af_nicole", true, KokoroLanguage.AMERICAN_ENGLISH),
    ALLOY(0, "af_alloy", true, KokoroLanguage.AMERICAN_ENGLISH),
    AOEDE(1, "af_aoede", true, KokoroLanguage.AMERICAN_ENGLISH),
    BELLA(2, "af_bella", true, KokoroLanguage.AMERICAN_ENGLISH),
    JESSICA(4, "af_jessica", true, KokoroLanguage.AMERICAN_ENGLISH),
    KORE(5, "af_kore", true, KokoroLanguage.AMERICAN_ENGLISH),
    NOVA(7, "af_nova", true, KokoroLanguage.AMERICAN_ENGLISH),
    RIVER(8, "af_river", true, KokoroLanguage.AMERICAN_ENGLISH),
    SARAH(9, "af_sarah", true, KokoroLanguage.AMERICAN_ENGLISH),
    SKY(10, "af_sky", true, KokoroLanguage.AMERICAN_ENGLISH),
    ADAM(11, "am_adam", false, KokoroLanguage.AMERICAN_ENGLISH),
    ECHO(12, "am_echo", false, KokoroLanguage.AMERICAN_ENGLISH),
    ERIC(13, "am_eric", false, KokoroLanguage.AMERICAN_ENGLISH),
    FENRIR(14, "am_fenrir", false, KokoroLanguage.AMERICAN_ENGLISH),
    LIAM(15, "am_liam", false, KokoroLanguage.AMERICAN_ENGLISH),
    MICHAEL(16, "am_michael", false, KokoroLanguage.AMERICAN_ENGLISH),
    ONYX(17, "am_onyx", false, KokoroLanguage.AMERICAN_ENGLISH),
    PUCK(18, "am_puck", false, KokoroLanguage.AMERICAN_ENGLISH),
    SANTA(19, "am_santa", false, KokoroLanguage.AMERICAN_ENGLISH),
    DORA(28, "ef_dora", true, KokoroLanguage.SPANISH),
    ALEX(29, "em_alex", false, KokoroLanguage.SPANISH),
    SANTA_ES(53, "em_santa", false, KokoroLanguage.SPANISH);

    /** "Heart", "Santa": the name after Kokoro's prefix. */
    val label: String get() = id.substringAfter('_').replaceFirstChar { it.uppercase() }

    val sex: String get() = if (female) "Female" else "Male"

    /** Whether the voices file on the phone (with [count] voices) has this one. */
    fun installed(count: Int?): Boolean = count != null && sid < count

    companion object {
        val DEFAULT = HEART

        /** By language, in the order the browser shows them: female voices first, then by name. */
        fun byLanguage(): Map<KokoroLanguage, List<KokoroSpeaker>> =
            KokoroLanguage.entries.associateWith { lang ->
                entries.filter { it.language == lang }.sortedWith(compareBy({ !it.female }, { it.label }))
            }

        fun fromName(name: String?): KokoroSpeaker = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
