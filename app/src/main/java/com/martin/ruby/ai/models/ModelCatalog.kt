package com.martin.ruby.ai.models

import java.net.URI
import java.util.Locale

/**
 * The AI models Ruby can use besides Claude and Free mode, without Android in it (easy to test):
 * on-phone GGUF models run with llama.cpp ([LocalModel]), and cloud or PC models that speak the
 * OpenAI-compatible chat API ([RemoteEndpoint]).
 */

/** How an on-phone model runs. */
enum class Runtime(val label: String) {
    /** Google's LiteRT-LM (.litertlm files), on the phone's GPU; the fastest on phones. */
    LITERT_LM("LiteRT-LM, on the GPU"),
    /** llama.cpp's llama-server (.gguf files), on the processor. */
    LLAMA_CPP("llama.cpp, on the processor"),
}

/** A model file (GGUF or LiteRT-LM) Ruby can download and run on the phone. */
data class LocalModel(
    val id: String,
    val name: String,
    val url: String,
    val fileName: String,
    /** The file's size in bytes, if known (presets); a link the user added learns it when downloading. */
    val bytes: Long? = null,
    /** Its SHA-256 (from Hugging Face), checked after downloading; null for links the user added. */
    val sha256: String? = null,
    /** Only in Martin's own build (see [ModelCatalog.localPresets]). */
    val personalOnly: Boolean = false,
    val note: String? = null,
    /** Added by the user (can be removed), not a preset. */
    val custom: Boolean = false,
    val runtime: Runtime = Runtime.LLAMA_CPP,
    /** No longer a phone preset (too big); still listed while its file is on the phone, so it can be deleted. */
    val retired: Boolean = false,
    /**
     * llama.cpp only: a chat template bundled in the app's assets, used instead of the one inside
     * the GGUF file (for example when that one has no tool calling).
     */
    val chatTemplate: String? = null,
)

/** A cloud service or a PC that answers OpenAI-compatible chat requests (OpenRouter, Ollama, LM Studio...). */
data class RemoteEndpoint(
    val id: String,
    val name: String,
    val baseUrl: String,
    val model: String,
    /** Whether it needs an API key (stored encrypted, apart from this). */
    val needsKey: Boolean,
)

object ModelCatalog {

    /**
     * The main on-phone model: Gemma 4 E2B for LiteRT-LM, which runs on the phone's GPU. Google's
     * published test on an S26 Ultra: about 1.8 s to the first token.
     */
    val GEMMA_4_E2B = LocalModel(
        id = "gemma-4-e2b-litertlm",
        name = "Gemma 4 E2B",
        url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
        fileName = "gemma-4-E2B-it.litertlm",
        bytes = 2_588_147_712,
        sha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
        runtime = Runtime.LITERT_LM,
        note = "The best fit for a phone: runs on the GPU, quick to answer.",
    )

    val QWEN_3_5_4B = LocalModel(
        id = "qwen3.5-4b-q4km",
        name = "Qwen 3.5 4B",
        url = "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_K_M.gguf",
        fileName = "Qwen3.5-4B-Q4_K_M.gguf",
        bytes = 2_740_937_888,
        sha256 = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
    )

    val QWEN_3_5_2B = LocalModel(
        id = "qwen3.5-2b-q4km",
        name = "Qwen 3.5 2B",
        url = "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf",
        fileName = "Qwen3.5-2B-Q4_K_M.gguf",
        bytes = 1_280_835_840,
        sha256 = "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223",
        note = "The smallest and quickest; simpler answers.",
    )

    val HERMES_3_LLAMA_3_2_3B = LocalModel(
        id = "hermes-3-llama-3.2-3b-q4km",
        name = "Hermes 3 Llama 3.2 3B",
        url = "https://huggingface.co/NousResearch/Hermes-3-Llama-3.2-3B-GGUF/resolve/main/Hermes-3-Llama-3.2-3B.Q4_K_M.gguf",
        fileName = "Hermes-3-Llama-3.2-3B.Q4_K_M.gguf",
        bytes = 2_019_373_888,
        sha256 = "91776fe0f6cd7483d9d5e06162fdd1f8f0262c15ced269791b4d96a655e8a5a2",
        // The GGUF's own template is plain ChatML with no tools, so llama.cpp couldn't give Hermes
        // its tools in the <tool_call> format it was trained on (checked Nov 28, 2026).
        chatTemplate = HERMES_TOOL_TEMPLATE,
    )

    /** Hermes 3's own tool-use chat template, in the app's assets. */
    const val HERMES_TOOL_TEMPLATE = "chat-templates/hermes-3-tool-use.jinja"

    const val RETIRED_NOTE = "Too big for a phone: it warns about memory and can stall. Better on your PC with Ollama " +
        "(see the PC suggestions below). Delete it to free the space."

    /** Too big for a phone (Nov 28, 2026: memory warnings, and Gemma 4 E4B never answered). Now PC suggestions. */
    val GEMMA_4_E4B_UNCENSORED = LocalModel(
        id = "gemma-4-e4b-uncensored-q4km",
        name = "Gemma 4 E4B Uncensored Aggressive",
        url = "https://huggingface.co/HauhauCS/Gemma-4-E4B-Uncensored-HauhauCS-Aggressive/resolve/main/" +
            "Gemma-4-E4B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf",
        fileName = "Gemma-4-E4B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf",
        bytes = 5_335_285_728,
        sha256 = "d0027dd3a9128d9323e9f282c8bf010a8526c46477584535991dc1a869b56e96",
        personalOnly = true,
        note = RETIRED_NOTE,
        retired = true,
    )

    val QWEN_3_5_9B = LocalModel(
        id = "qwen3.5-9b-q4km",
        name = "Qwen 3.5 9B",
        url = "https://huggingface.co/unsloth/Qwen3.5-9B-GGUF/resolve/main/Qwen3.5-9B-Q4_K_M.gguf",
        fileName = "Qwen3.5-9B-Q4_K_M.gguf",
        bytes = 5_680_522_464,
        sha256 = "03b74727a860a56338e042c4420bb3f04b2fec5734175f4cb9fa853daf52b7e8",
        note = RETIRED_NOTE,
        retired = true,
    )

    /**
     * The pre-filled on-phone models, Gemma 4 E2B first. Personal-only models are only listed in
     * Martin's own build ([personalBuild]); a public build never shows them.
     */
    fun localPresets(personalBuild: Boolean): List<LocalModel> =
        listOf(GEMMA_4_E2B, QWEN_3_5_4B, QWEN_3_5_2B, HERMES_3_LLAMA_3_2_3B).filter { personalBuild || !it.personalOnly }

    /** Former presets, listed only while their file is still on the phone (to use or delete). */
    fun retiredPresets(personalBuild: Boolean): List<LocalModel> =
        listOf(GEMMA_4_E4B_UNCENSORED, QWEN_3_5_9B).filter { personalBuild || !it.personalOnly }

    /** A model that's better run on the PC with Ollama: what to type as the model name, and what it is. */
    data class PcSuggestion(val model: String, val about: String, val personalOnly: Boolean = false)

    /** The bigger models, for "My PC with Ollama" (pull each first on the PC with "ollama pull <model>"). */
    fun pcSuggestions(personalBuild: Boolean): List<PcSuggestion> = listOf(
        PcSuggestion("qwen3:8b", "Qwen 3 8B"),
        PcSuggestion("qwen3.5:9b", "Qwen 3.5 9B"),
        PcSuggestion("gemma4:e4b", "Gemma 4 E4B"),
        PcSuggestion(
            "hf.co/HauhauCS/Gemma-4-E4B-Uncensored-HauhauCS-Aggressive:Q4_K_M",
            "Gemma 4 E4B Uncensored Aggressive (it doesn't refuse; the phone still enforces Ruby's safety rules)",
            personalOnly = true,
        ),
    ).filter { personalBuild || !it.personalOnly }

    const val PC_IP = "<PC IP>"

    /** The pre-filled cloud and PC entries; the user fills in a key or the PC's address. */
    val REMOTE_PRESETS = listOf(
        RemoteEndpoint("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", model = "", needsKey = true),
        RemoteEndpoint("pc-ollama", "My PC with Ollama", "http://$PC_IP:11434/v1", model = "", needsKey = false),
        RemoteEndpoint("pc-lmstudio", "My PC with LM Studio", "http://$PC_IP:1234/v1", model = "", needsKey = false),
    )

    /**
     * An on-phone model from a link the user pasted, or why it can't be one. The link must be
     * https and end in a .gguf file (llama.cpp) or a .litertlm file (LiteRT-LM); Hugging Face
     * "resolve" links do.
     */
    fun fromLink(link: String, name: String? = null): Result<LocalModel> {
        val url = link.trim()
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("That isn't a link."))
        }
        if (uri.scheme?.lowercase(Locale.ROOT) != "https" || uri.host.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("The link must start with https://."))
        }
        val file = uri.path.orEmpty().substringAfterLast('/')
        val lower = file.lowercase(Locale.ROOT)
        val runtime = when {
            lower.endsWith(".gguf") && file.length > 5 -> Runtime.LLAMA_CPP
            lower.endsWith(".litertlm") && file.length > 9 -> Runtime.LITERT_LM
            else -> return Result.failure(IllegalArgumentException("The link must point to a .gguf or .litertlm file."))
        }
        if (file.contains("..") || file.contains('\\')) return Result.failure(IllegalArgumentException("That file name won't do."))
        val shown = name?.trim()?.takeIf { it.isNotEmpty() } ?: file.substringBeforeLast('.')
        val id = "custom-" + lower.replace(Regex("[^a-z0-9.]+"), "-")
        return Result.success(LocalModel(id = id, name = shown, url = url, fileName = file, custom = true, runtime = runtime))
    }

    /** Whether [baseUrl] still has the "<PC IP>" placeholder, or isn't a usable http(s) address. */
    fun baseUrlProblem(baseUrl: String): String? {
        val url = baseUrl.trim()
        if (url.contains(PC_IP)) return "Put your PC's address in place of $PC_IP (for example its Tailscale or home Wi-Fi address)."
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            return "That isn't an address."
        }
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) return "The address must start with http:// or https://."
        return null
    }

    /** The chat completions address for [baseUrl] ("…/v1" becomes "…/v1/chat/completions"). */
    fun chatUrl(baseUrl: String): String = baseUrl.trim().trimEnd('/') + "/chat/completions"

    /** The model list address for [baseUrl] (used by "Test connection"). */
    fun modelsUrl(baseUrl: String): String = baseUrl.trim().trimEnd('/') + "/models"
}

/** Whether a model fits in the phone's memory. */
enum class RamFit { FITS, TIGHT, TOO_BIG }

object RamCheck {

    /** Room for the conversation (the context) and the runtime itself, on top of the model's weights. */
    const val OVERHEAD_BYTES = 1_200_000_000L

    /**
     * Whether a [modelBytes] model fits: it needs about its size plus [OVERHEAD_BYTES]. Android
     * and other apps need room too, so more than 75% of [totalRam] won't fit; more than what's
     * [availableRam] right now is tight (it may be slow, or Android may close other apps).
     */
    fun fit(modelBytes: Long, totalRam: Long, availableRam: Long): RamFit {
        val needs = modelBytes + OVERHEAD_BYTES
        return when {
            needs > totalRam * 3 / 4 -> RamFit.TOO_BIG
            needs > availableRam -> RamFit.TIGHT
            else -> RamFit.FITS
        }
    }

    fun warning(fit: RamFit, modelBytes: Long, totalRam: Long): String? = when (fit) {
        RamFit.FITS -> null
        RamFit.TIGHT -> "This model needs about ${gb(modelBytes + OVERHEAD_BYTES)} of memory, more than is free right now. " +
            "It may load slowly, and Android may close other apps."
        RamFit.TOO_BIG -> "This model needs about ${gb(modelBytes + OVERHEAD_BYTES)} of memory, too much for this phone " +
            "(${gb(totalRam)} in all). Pick a smaller one."
    }

    /** "5.3 GB" (decimal gigabytes, as phones and Hugging Face show sizes). */
    fun gb(bytes: Long): String = String.format(Locale.US, "%.1f GB", bytes / 1_000_000_000.0)
}
