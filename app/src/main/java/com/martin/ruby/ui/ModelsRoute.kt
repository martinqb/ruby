package com.martin.ruby.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.martin.ruby.ai.AiEngine
import com.martin.ruby.ai.AiSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.martin.ruby.ai.models.LocalModels
import com.martin.ruby.ai.models.ModelEngine
import com.martin.ruby.ai.models.LocalNetworkPermission
import com.martin.ruby.ai.models.RemoteEndpoint
import com.martin.ruby.ai.models.LocalServer
import com.martin.ruby.ai.models.ModelCatalog
import com.martin.ruby.ai.models.ModelChoices
import com.martin.ruby.ai.models.ModelStore
import com.martin.ruby.ai.models.OpenAiChat
import com.martin.ruby.chat.ClaudeChat
import com.martin.ruby.log.SensingLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The Models screen with its state and what its buttons do. */
@Composable
fun ModelsRoute(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val store = remember { ModelStore(context) }
    val scope = rememberCoroutineScope()
    val engine by remember { AiSettings(context).engine }.collectAsState(initial = AiEngine.CLAUDE)
    val choices by store.choices.collectAsState(initial = ModelChoices())
    val states by LocalModels.states.collectAsState()
    val server by LocalServer.status.collectAsState()
    var keys by remember { mutableStateOf(emptySet<String>()) }
    // Android 17+: "Local network access", asked for the first time Ruby reaches the PC.
    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        SensingLog.add("Models: local network access " + if (granted) "allowed." else "not allowed.")
    }
    fun needsLocalNetwork(e: RemoteEndpoint): Boolean =
        LocalNetworkPermission.neededFor(e.baseUrl) && !LocalNetworkPermission.granted(context)
    var freeBytes by remember { mutableStateOf(0L) }

    // While the screen is open: download progress, free space and memory, once a second.
    LaunchedEffect(choices.local) {
        while (true) {
            LocalModels.refresh(context, choices.local)
            freeBytes = LocalModels.freeBytes(context)
            keys = choices.remote.filter { store.hasKey(it.id) }.map { it.id }.toSet()
            delay(1_000)
        }
    }

    val ui = ModelsUi(
        engine = engine,
        choices = choices,
        states = states,
        server = server,
        freeBytes = freeBytes,
        totalRam = LocalModels.totalRam(context),
        fits = choices.local.associate { it.id to LocalModels.fit(context, it) },
        localPossible = LocalServer.available(context),
        keys = keys,
    )
    val actions = ModelsActions(
        onUseEngine = { e ->
            scope.launch {
                AiSettings(context).save(e)
                SensingLog.add("AI engine: ${e.label}.")
                if (e != AiEngine.LOCAL) LocalServer.stop()
            }
        },
        onChooseLocal = { m ->
            scope.launch {
                store.chooseLocal(m.id)
                AiSettings(context).save(AiEngine.LOCAL)
                SensingLog.add("AI engine: on-phone model ${m.name}.")
            }
        },
        onDownload = { m ->
            LocalModels.download(context, m, choices.wifiOnly)?.let { problem -> SensingLog.add("Models: $problem") }
        },
        onDelete = { m ->
            scope.launch {
                // Stop it first if it's loaded, so its memory is freed before the file goes.
                if (LocalServer.isLoaded(m.id)) LocalServer.stop()
                if (choices.chosenLocal == m.id) store.chooseLocal(null)
                LocalModels.delete(context, m)
            }
        },
        onWifiOnly = { on -> scope.launch { store.setWifiOnly(on) } },
        onAddLink = { link, name ->
            ModelCatalog.fromLink(link, name).fold(
                onSuccess = { m ->
                    if (choices.local.any { it.fileName == m.fileName }) "That model is already in the list."
                    else {
                        scope.launch { store.addLocal(m) }
                        null
                    }
                },
                onFailure = { it.message },
            )
        },
        onRemoveLocal = { m ->
            scope.launch {
                if (LocalServer.isLoaded(m.id)) LocalServer.stop()
                if (choices.chosenLocal == m.id) store.chooseLocal(null)
                LocalModels.delete(context, m)
                store.removeLocal(m.id)
            }
        },
        onChooseRemote = { e ->
            if (needsLocalNetwork(e)) askLocalNetwork.launch(LocalNetworkPermission.NAME)
            scope.launch {
                store.chooseRemote(e.id)
                AiSettings(context).save(AiEngine.REMOTE)
                LocalServer.stop()
                SensingLog.add("AI engine: ${e.name}.")
            }
        },
        onSaveRemote = { e, key ->
            scope.launch {
                store.saveRemote(e)
                if (key != null) store.saveKey(e.id, key)
            }
        },
        onRemoveRemote = { e -> scope.launch { store.removeRemote(e.id) } },
        onTest = { e, typedKey ->
            if (ModelCatalog.baseUrlProblem(e.baseUrl) == null && needsLocalNetwork(e)) {
                askLocalNetwork.launch(LocalNetworkPermission.NAME)
                LocalNetworkPermission.ASK
            } else ModelCatalog.baseUrlProblem(e.baseUrl) ?: try {
                val key = typedKey ?: store.loadKey(e.id)
                val chat = OpenAiChat(e.baseUrl, key, e.model, e.name)
                val connected = chat.testConnection()
                if (e.model.isBlank()) connected else {
                    val tools = chat.canUseTools()
                    store.setTools(ModelChoices.remoteKey(e), tools)
                    connected + if (tools) " It can use tools." else " It can't use tools, so actions will be off with it."
                }
            } catch (err: ClaudeChat.ChatError) {
                err.message ?: "It didn't work."
            } catch (err: kotlinx.coroutines.CancellationException) {
                throw err
            } catch (err: Exception) {
                // Never a crash: the real error, on screen.
                SensingLog.add("Models: Test connection failed: $err")
                "It didn't work: ${err.message ?: err.javaClass.simpleName}"
            }
        },
        onCheckToolsLocal = { m -> ModelEngine.checkTools(context, m) },
        onCheckToolsRemote = { e ->
            if (needsLocalNetwork(e)) {
                askLocalNetwork.launch(LocalNetworkPermission.NAME)
                LocalNetworkPermission.ASK
            } else ModelEngine.checkTools(context, e)
        },
        onBack = onBack,
    )
    ModelsScreen(ui, actions, modifier)
}
