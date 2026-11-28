package dev.aether.ai

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.aether.ai.data.AgentSkill
import dev.aether.ai.data.Agents
import dev.aether.ai.data.ApprovalGrant
import dev.aether.ai.data.ApprovalStore
import dev.aether.ai.data.Attachment
import dev.aether.ai.data.ChatClient
import dev.aether.ai.data.Conversation
import dev.aether.ai.data.ConversationStore
import dev.aether.ai.data.HostBridge
import dev.aether.ai.data.MemoryFact
import dev.aether.ai.data.MemoryPrompt
import dev.aether.ai.data.MemoryStore
import dev.aether.ai.data.Message
import dev.aether.ai.data.RemoteHost
import dev.aether.ai.data.Role
import dev.aether.ai.data.Settings
import dev.aether.ai.data.SettingsStore
import dev.aether.ai.data.Speaker
import dev.aether.ai.data.SyncClient
import dev.aether.ai.data.SyncEngine
import dev.aether.ai.data.SyncScheduler
import dev.aether.ai.data.ToolCall
import dev.aether.ai.data.ToolExchange
import dev.aether.ai.data.ToolLogStore
import dev.aether.ai.data.ToolPrompt
import dev.aether.ai.data.ToolRequest
import dev.aether.ai.data.ToolResult
import dev.aether.ai.data.ToolRun
import dev.aether.ai.data.ToolSpec
import dev.aether.ai.data.UsageEntry
import dev.aether.ai.data.UsageStore
import dev.aether.ai.data.Uploads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

data class ChatUiState(
    val conversations: List<Conversation> = emptyList(),
    val activeId: String? = null,
    val settings: Settings = Settings(),
    val memories: List<MemoryFact> = emptyList(),
    val streaming: Boolean = false,
    val error: String? = null,
    val elapsedMs: Long = 0L,
    val attachment: Attachment? = null,
    val attaching: Boolean = false,
    val usage: UsageEntry = UsageEntry(),
    val usageTotal: UsageEntry = UsageEntry(),
    val speakingId: String? = null,
    val toolRequest: ToolRequest? = null,
    val toolRunning: Boolean = false,
    val lastTool: ToolRun? = null,
    val toolLog: List<ToolRun> = emptyList(),
    val hosts: List<RemoteHost> = emptyList(),
    val approvals: List<ApprovalGrant> = emptyList(),
    val syncing: Boolean = false,
    val syncNote: String? = null,
) {
    val active: Conversation? get() = conversations.firstOrNull { it.id == activeId }
    val messages: List<Message> get() = active?.messages.orEmpty()
}

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    private val settingsStore = SettingsStore(app)
    private val conversationStore = ConversationStore(app)
    private val memoryStore = MemoryStore(app)
    private val usageStore = UsageStore(app)
    private val toolLogStore = ToolLogStore(app)
    private val bridge = HostBridge()
    private val sync = SyncClient()
    private val speaker = Speaker(app)
    private val approvals = ApprovalStore(app)

    /** id -> when it was deleted. Persisted, pushed and pulled with the chats. */
    private var deletions: MutableMap<String, Long> = conversationStore.deletions().toMutableMap()

    private val _state = MutableStateFlow(
        conversationStore.load().let { loaded ->
            val list = loaded.ifEmpty { listOf(Conversation()) }
            val settings = settingsStore.load()
            ChatUiState(
                conversations = list,
                activeId = list.first().id,
                settings = settings,
                memories = memoryStore.load(),
                usage = usageStore.today(settings.provider),
                usageTotal = usageStore.todayTotal(),
                toolLog = toolLogStore.load(),
                approvals = approvals.load(),
            )
        },
    )
    val state = _state.asStateFlow()

    private val jobs = mutableListOf<Job>()
    private var startedAt = 0L
    private var pendingStreams = 0
    private var pushJob: Job? = null

    init {
        // Speech state lives in the same place as everything else the screen
        // observes, so the playing row and the transcript can never disagree.
        speaker.onState = { id -> _state.update { it.copy(speakingId = id) } }
        // Scheduled regardless of pairing: an unpaired run returns immediately,
        // and scheduling on every start would otherwise depend on the user
        // opening Settings first.
        runCatching { SyncScheduler.ensure(getApplication()) }
        if (_state.value.settings.relayReady) {
            refreshHosts()
            syncNow(silent = true)
        }
    }

    /* ------------------------------------------------------------- settings */

    fun updateSettings(settings: Settings) {
        val previous = _state.value.settings
        settingsStore.save(settings)
        _state.update { it.copy(settings = settings, error = null) }
        if (previous.relayUrl != settings.relayUrl || previous.workspaceKey != settings.workspaceKey) {
            refreshHosts()
            if (settings.relayReady) syncNow(silent = true)
        }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    fun dismissSyncNote() = _state.update { it.copy(syncNote = null) }

    /* ------------------------------------------------------------ attachments */

    /**
     * Reads the picked image, enforces the 10 MB cap and runs OCR. The full
     * image stays in memory; only a thumbnail and the OCR text are persisted.
     */
    fun attach(uri: Uri) {
        if (_state.value.attaching) return
        _state.update { it.copy(attaching = true, error = null) }

        viewModelScope.launch {
            try {
                val picked = Uploads.prepare(getApplication(), uri)
                _state.update { it.copy(attaching = false, attachment = picked) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        attaching = false,
                        error = error.message ?: "That image could not be added.",
                    )
                }
            }
        }
    }

    fun clearAttachment() = _state.update { it.copy(attachment = null) }

    /* ----------------------------------------------------------------- memory */

    fun remember(text: String) {
        val clean = text.trim().replace(Regex("\\s+"), " ").take(240)
        if (clean.length < 4) return
        _state.update { state ->
            val exists = state.memories.any { it.text.equals(clean, ignoreCase = true) }
            if (exists) state else state.copy(memories = state.memories + MemoryFact(text = clean))
        }
        memoryStore.save(_state.value.memories)
        schedulePush()
    }

    fun forget(id: String) {
        _state.update { state -> state.copy(memories = state.memories.filterNot { it.id == id }) }
        memoryStore.save(_state.value.memories)
        schedulePush()
    }

    fun forgetAll() {
        _state.update { it.copy(memories = emptyList()) }
        memoryStore.save(emptyList())
        schedulePush()
    }

    /* -------------------------------------------------------- conversations */

    fun newChat() {
        stop()
        val fresh = Conversation()
        _state.update {
            it.copy(
                conversations = listOf(fresh) + it.conversations,
                activeId = fresh.id,
                streaming = false,
                error = null,
                elapsedMs = 0,
                toolRequest = null,
            )
        }
        persist()
    }

    /**
     * Bind a skill pack to the chat that is already open. Picking the agent is
     * the action: there is no second "start session" step, and the next message
     * goes out with that agent's system prompt.
     */
    fun useAgent(agent: AgentSkill) {
        _state.update { state ->
            val current = state.active ?: return@update state
            val bound = current.copy(
                agentId = agent.id,
                title = if (current.messages.isEmpty()) agent.name else current.title,
                updatedAt = System.currentTimeMillis(),
            )
            replaceConversation(state, bound)
        }
        persist()
    }

    fun select(id: String) {
        if (_state.value.streaming) return
        _state.update { it.copy(activeId = id, error = null, toolRequest = null) }
    }

    fun delete(id: String) {
        if (_state.value.streaming && _state.value.activeId == id) stop()
        deletions[id] = System.currentTimeMillis()
        _state.update { state ->
            val remaining = state.conversations.filterNot { it.id == id }
            if (remaining.isEmpty()) {
                val fresh = Conversation()
                state.copy(
                    conversations = listOf(fresh),
                    activeId = fresh.id,
                    streaming = false,
                    error = null,
                )
            } else {
                state.copy(
                    conversations = remaining,
                    activeId = if (state.activeId == id) remaining.first().id else state.activeId,
                    streaming = false,
                )
            }
        }
        persist()
    }

    fun rename(id: String, title: String) {
        val clean = title.trim().take(60)
        if (clean.isEmpty()) return
        _state.update { state ->
            state.copy(
                conversations = state.conversations.map {
                    if (it.id == id) it.copy(title = clean) else it
                },
            )
        }
        persist()
    }

    fun clearAll() {
        stop()
        // Every chat that exists now is tombstoned, otherwise the next sync
        // would faithfully restore the history the user just cleared.
        val now = System.currentTimeMillis()
        _state.value.conversations.forEach { deletions[it.id] = now }
        val fresh = Conversation()
        _state.update {
            it.copy(conversations = listOf(fresh), activeId = fresh.id, streaming = false, error = null)
        }
        persist()
    }

    /** Cancels every in-flight reply but keeps whatever text already arrived. */
    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        _state.update { it.copy(streaming = false) }
    }

    /* ---------------------------------------------------------------- speech */

    fun speak(message: Message) {
        if (_state.value.speakingId == message.id) {
            speaker.stop()
            return
        }
        if (!speaker.available) {
            _state.update { it.copy(error = "No text-to-speech engine is installed on this phone.") }
            return
        }
        speaker.speak(message.id, message.text)
    }

    /* --------------------------------------------------------------- sending */

    fun send(text: String) {
        val prompt = text.trim()
        val snapshot = _state.value
        val picked = snapshot.attachment
        // An image on its own is a valid message.
        if ((prompt.isEmpty() && picked == null) || snapshot.streaming) return

        if (!snapshot.settings.ready) {
            _state.update {
                it.copy(error = "Add an API key in settings, or point the provider at a local server.")
            }
            return
        }

        val conversation = snapshot.active ?: Conversation()
        val history = conversation.messages
            .filter { it.text.isNotBlank() }
            .map { it.role.wire to it.text }

        // OCR text travels in the prompt as well as the image, so text-only
        // models still answer something useful instead of erroring on a picture.
        val wireText = if (picked == null) {
            prompt
        } else {
            buildString {
                if (prompt.isNotEmpty()) append(prompt).append("\n\n")
                append("Attached image: ").append(picked.meta.name)
                append(" (").append(picked.width).append("×").append(picked.height).append(").")
                if (picked.meta.ocr.isNotBlank()) {
                    append("\nText found in the image:\n").append(picked.meta.ocr.take(4000))
                }
            }
        }

        val shown = prompt.ifBlank { "What is in this image?" }
        val userMessage = Message(role = Role.USER, text = shown, image = picked?.meta)
        val models = modelsFor(snapshot.settings)
        val replies = models.map { model ->
            Message(role = Role.ASSISTANT, text = "", streaming = true, model = model)
        }

        val updated = conversation.copy(
            title = if (conversation.messages.isEmpty()) titleFrom(shown) else conversation.title,
            messages = conversation.messages + userMessage + replies,
            updatedAt = System.currentTimeMillis(),
        )

        _state.update {
            replaceConversation(it, updated)
                .copy(streaming = true, error = null, elapsedMs = 0, attachment = null, toolRequest = null)
        }

        val image = picked?.let { ChatClient.ImagePayload(it.mime, it.base64) }
        val wireHistory = history + (Role.USER.wire to wireText)
        replies.forEach { reply ->
            stream(
                history = wireHistory,
                settings = effectiveSettings(
                    updated,
                    snapshot.settings.copy(model = reply.model ?: snapshot.settings.model),
                    wireText,
                ),
                image = image,
                targetId = reply.id,
            )
        }
    }

    /** Drop the last assistant reply and ask again with the same prompt. */
    fun regenerate() {
        val snapshot = _state.value
        if (snapshot.streaming) return
        val conversation = snapshot.active ?: return

        val messages = conversation.messages.dropLastWhile { it.role == Role.ASSISTANT }
        if (messages.isEmpty()) return

        val history = messages
            .filter { it.text.isNotBlank() }
            .map { it.role.wire to it.text }

        val lastPrompt = messages.lastOrNull { it.role == Role.USER }?.text.orEmpty()
        val models = modelsFor(snapshot.settings)
        val replies = models.map { model ->
            Message(role = Role.ASSISTANT, text = "", streaming = true, model = model)
        }

        val updated = conversation.copy(
            messages = messages + replies,
            updatedAt = System.currentTimeMillis(),
        )

        _state.update {
            replaceConversation(it, updated).copy(streaming = true, error = null, elapsedMs = 0, toolRequest = null)
        }

        replies.forEach { reply ->
            stream(
                history = history,
                settings = effectiveSettings(
                    updated,
                    snapshot.settings.copy(model = reply.model ?: snapshot.settings.model),
                    lastPrompt,
                ),
                targetId = reply.id,
            )
        }
    }

    /**
     * With compare mode on, the same prompt goes to a second model and both
     * answers stream into the same turn, labelled by model.
     */
    private fun modelsFor(settings: Settings): List<String> {
        if (!settings.compareEnabled) return listOf(settings.model)
        val second = settings.compareModel.ifBlank {
            settings.provider.models.firstOrNull { it != settings.model }.orEmpty()
        }
        return if (second.isBlank() || second == settings.model) {
            listOf(settings.model)
        } else {
            listOf(settings.model, second)
        }
    }

    /**
     * Edit a sent message and keep the old exchange as a branch.
     *
     * Dropping the previous attempt silently made "I meant something else" a
     * destructive edit. The original conversation stays untouched; the branch is
     * a new chat that starts from the edited point.
     */
    fun editAndResend(messageId: String, newText: String) {
        val clean = newText.trim()
        if (clean.isEmpty() || _state.value.streaming) return
        val conversation = _state.value.active ?: return
        val index = conversation.messages.indexOfFirst {
            it.id == messageId && it.role == Role.USER
        }
        if (index < 0) return

        val branch = conversation.copy(
            id = java.util.UUID.randomUUID().toString(),
            title = conversation.title.take(44) + " · branch",
            messages = conversation.messages.take(index),
            updatedAt = System.currentTimeMillis(),
        )
        _state.update { state ->
            replaceConversation(state, branch).copy(activeId = branch.id)
        }
        persist()
        send(clean)
    }

    /**
     * The active agent's prompt wins over the global one, then retrieved memory
     * is layered on top, then the host action catalog if a relay is paired.
     */
    private fun effectiveSettings(conversation: Conversation, settings: Settings, query: String): Settings {
        val base = Agents.byId(conversation.agentId)?.systemPrompt ?: settings.systemPrompt
        val withMemory = MemoryPrompt.augment(base, _state.value.memories, query)
        // The catalog goes in whenever a machine is paired, because that is
        // also when native tools are offered: the tag instruction is what
        // providers without tool support fall back to.
        val withTools = if (settings.relayReady) {
            withMemory + ToolPrompt.catalog(_state.value.hosts)
        } else {
            withMemory
        }
        return settings.copy(systemPrompt = withTools)
    }

    private fun stream(
        history: List<Pair<String, String>>,
        settings: Settings,
        image: ChatClient.ImagePayload? = null,
        targetId: String? = null,
        toolExchange: ToolExchange? = null,
    ) {
        if (startedAt == 0L) startedAt = System.currentTimeMillis()
        pendingStreams += 1
        val promptTokens = estimatePrompt(settings, history)

        // A tool-result turn is an answer to the call, not a new round of
        // tool proposals, so the catalog is not offered again.
        val tools = if (toolExchange == null) toolSpecs() else emptyList()
        val job = viewModelScope.launch {
            var reported: Pair<Long, Long>? = null
            var native: ToolCall? = null
            try {
                ChatClient.stream(
                    settings = settings,
                    history = history,
                    image = image,
                    tools = tools,
                    toolExchange = toolExchange,
                    onUsage = { prompt, completion -> reported = prompt to completion },
                    onToolCall = { call -> if (native == null) native = call },
                ) { delta -> appendTo(targetId, delta) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _state.update { it.copy(error = error.message ?: "Something went wrong.") }
            } finally {
                finalize(targetId, settings, promptTokens, reported, native)
            }
        }
        jobs += job
    }

    /**
     * The catalog as provider tools, so a capable model calls one natively
     * instead of writing a <run> tag. Only online machines are offered, and
     * only the device the user picked (or the first one online).
     */
    private fun toolSpecs(): List<ToolSpec> {
        val state = _state.value
        if (!state.settings.relayReady) return emptyList()
        val online = state.hosts.filter { it.online && it.actions.isNotEmpty() }
        if (online.isEmpty()) return emptyList()
        val host = online.firstOrNull { it.id == state.settings.deviceId } ?: online.first()
        return host.actions.map { action ->
            ToolSpec(
                name = ToolPrompt.toolName(action.id),
                description = "${action.label} (${action.group}) on ${host.name}",
                actionId = action.id,
            )
        }
    }

    private fun appendTo(targetId: String?, delta: String) {
        _state.update { state ->
            val conversation = state.active ?: return@update state
            val id = targetId ?: conversation.messages.lastOrNull()?.id ?: return@update state
            val updated = conversation.copy(
                messages = conversation.messages.map {
                    if (it.id == id) it.copy(text = it.text + delta) else it
                },
            )
            replaceConversation(state, updated)
        }
    }

    /**
     * One reply finishing. Memory tags and host-action requests are pulled out
     * here, usage is recorded, and the screen only leaves "streaming" when the
     * last reply of a compare pair has finished.
     */
    private fun finalize(
        targetId: String?,
        settings: Settings,
        promptTokens: Long,
        reported: Pair<Long, Long>? = null,
        native: ToolCall? = null,
    ) {
        var learned: String? = null
        var requested: String? = null
        var requestedArgs: JSONObject? = null
        var requestedCall: ToolCall? = null
        var replyTokens = 0L

        _state.update { state ->
            val conversation = state.active ?: return@update state
            val id = targetId ?: conversation.messages.lastOrNull()?.id
            val index = conversation.messages.indexOfFirst { it.id == id }
            if (index < 0) return@update state

            var message = conversation.messages[index]
            if (message.text.contains("<remember", ignoreCase = true)) {
                val (shown, fact) = MemoryPrompt.extract(message.text)
                learned = fact
                message = message.copy(text = shown)
            }
            if (message.text.contains("<run", ignoreCase = true)) {
                val (shown, actionId) = ToolPrompt.extract(message.text)
                requested = actionId
                message = message.copy(text = shown)
            }
            replyTokens = (message.text.length / 4).toLong() + 1

            val messages = conversation.messages.toMutableList().also {
                it[index] = message.copy(streaming = false)
            }
            replaceConversation(state, conversation.copy(messages = messages))
        }

        // A native tool call wins; the tag remains the fallback for providers
        // that cannot call tools at all.
        if (native != null) {
            requested = native.actionId
            requestedArgs = native.arguments.takeIf { it.length() > 0 }
            requestedCall = native
        }

        // Provider numbers when the stream carried them, local estimate otherwise.
        val promptCount = reported?.first?.takeIf { it > 0 } ?: promptTokens
        val replyCount = reported?.second?.takeIf { it > 0 } ?: replyTokens
        usageStore.record(settings.provider, promptCount, replyCount)
        _state.update {
            it.copy(
                usage = usageStore.today(settings.provider),
                usageTotal = usageStore.todayTotal(),
            )
        }

        learned?.let { remember(it) }
        requested?.let { proposeTool(it, requestedArgs, requestedCall) }

        pendingStreams = (pendingStreams - 1).coerceAtLeast(0)
        if (pendingStreams == 0) {
            val elapsed = if (startedAt > 0) System.currentTimeMillis() - startedAt else 0L
            startedAt = 0L
            _state.update { it.copy(streaming = false, elapsedMs = elapsed) }
            persist()
        }
    }

    private fun estimatePrompt(settings: Settings, history: List<Pair<String, String>>): Long =
        ((settings.systemPrompt.length + history.sumOf { it.second.length }) / 4).toLong()

    /* ------------------------------------------------------------ host tools */

    /**
     * The relay catalogue is read once per session (and on settings change) so
     * the prompt can name real action ids instead of invented ones.
     */
    fun refreshHosts() {
        val settings = _state.value.settings
        if (!settings.relayReady) {
            _state.update { it.copy(hosts = emptyList()) }
            return
        }
        viewModelScope.launch {
            runCatching { bridge.hosts(settings) }.onSuccess { hosts ->
                _state.update { state ->
                    val chosen = state.settings.deviceId
                        .takeIf { id -> hosts.any { it.id == id } }
                        ?: hosts.firstOrNull { it.online }?.id
                        ?: hosts.firstOrNull()?.id
                        ?: ""
                    state.copy(hosts = hosts, settings = state.settings.copy(deviceId = chosen))
                }
            }
        }
    }

    private fun proposeTool(
        actionId: String,
        args: JSONObject? = null,
        call: ToolCall? = null,
    ) {
        val host = _state.value.hosts.firstOrNull { candidate ->
            candidate.actions.any { it.id == actionId }
        } ?: return
        val action = host.actions.first { it.id == actionId }
        val request = ToolRequest(action, host, args, call)

        // A standing grant skips the card, but only for actions the catalog does
        // not mark destructive. "Lock screen" can be allowed for an afternoon;
        // "reboot host" always asks.
        if (!action.confirm && approvals.allows(action.id, host.id)) {
            runTool(request)
            return
        }
        _state.update { it.copy(toolRequest = request) }
    }

    fun skipTool() = _state.update { it.copy(toolRequest = null) }

    fun clearApprovals() {
        approvals.clear()
        _state.update { it.copy(approvals = emptyList()) }
    }

    /**
     * Runs the proposed action after the user's approval and reports back.
     * [rememberFor] is how long the standing grant lasts, in milliseconds.
     */
    fun approveTool(rememberFor: Long = 0L) {
        val request = _state.value.toolRequest ?: return
        if (rememberFor > 0) {
            approvals.grant(request.action.id, request.host.id, rememberFor)
            _state.update { it.copy(approvals = approvals.load()) }
        }
        runTool(request)
    }

    private fun runTool(request: ToolRequest) {
        if (_state.value.toolRunning) return
        _state.update { it.copy(toolRunning = true, error = null) }

        val conversationId = _state.value.activeId
        viewModelScope.launch {
            val settings = _state.value.settings
            try {
                val commandId = bridge.queue(settings, request.host.id, request.action.id, request.args)
                val result = bridge.await(settings, commandId)
                val run = ToolRun(
                    action = request.action.id,
                    label = request.action.label,
                    host = request.host.name,
                    ok = result.ok,
                    output = result.output,
                )

                val note = Message(
                    role = Role.ASSISTANT,
                    text = buildString {
                        append("**").append(request.action.label).append("** on ")
                        append(request.host.name)
                        append(if (result.ok) " returned:\n\n" else " failed:\n\n")
                        append("```\n")
                        append(result.output.trim().ifBlank { "No output." }.take(4000))
                        append("\n```")
                    },
                )

                _state.update { state ->
                    val conversation = state.active
                    val log = (state.toolLog + run).takeLast(50)
                    val base = state.copy(
                        toolRunning = false,
                        toolRequest = null,
                        lastTool = run,
                        toolLog = log,
                    )
                    if (conversation == null) {
                        base
                    } else {
                        replaceConversation(
                            base,
                            conversation.copy(
                                messages = conversation.messages + note,
                                updatedAt = System.currentTimeMillis(),
                            ),
                        )
                    }
                }
                toolLogStore.save(_state.value.toolLog)
                persist()
                if (conversationId != null) {
                    continueAfterTool(conversationId, settings, request, result)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _state.update {
                    it.copy(
                        toolRunning = false,
                        error = error.message ?: "The action could not be queued.",
                    )
                }
            }
        }
    }

    /**
     * Hands the action's output back as a tool result, so the model answers the
     * request it was working on instead of stopping at the approval card.
     *
     * Only a native call can be replayed: the tag path exists for providers
     * that cannot carry a tool_use block, so there is nothing to attach to.
     */
    private fun continueAfterTool(
        conversationId: String,
        settings: Settings,
        request: ToolRequest,
        result: ToolResult,
    ) {
        val call = request.call ?: return
        if (!settings.ready || _state.value.activeId != conversationId) return
        val conversation = _state.value.conversations
            .firstOrNull { it.id == conversationId } ?: return

        // Ends on the user turn that prompted the call: the assistant tool call
        // and the tool result are appended by the client as one exchange.
        val history = conversation.messages
            .take(conversation.messages.indexOfLast { it.role == Role.USER } + 1)
            .filter { it.text.isNotBlank() }
            .map { it.role.wire to it.text }

        val reply = Message(role = Role.ASSISTANT, text = "", streaming = true)
        _state.update { state ->
            val current = state.conversations.firstOrNull { it.id == conversationId }
                ?: return@update state
            replaceConversation(
                state,
                current.copy(
                    messages = current.messages + reply,
                    updatedAt = System.currentTimeMillis(),
                ),
            ).copy(streaming = true, error = null)
        }

        stream(
            history = history,
            settings = effectiveSettings(
                conversation,
                settings,
                history.lastOrNull { it.first == Role.USER.wire }?.second.orEmpty(),
            ),
            targetId = reply.id,
            toolExchange = ToolExchange(
                call = call,
                result = result.output.trim().ifBlank { "No output." }.take(12_000),
                ok = result.ok,
            ),
        )
    }

    /* ------------------------------------------------------------------ sync */

    /**
     * Pushes local conversations and memory, then merges anything newer from
     * the relay. Last write wins per conversation; memory is unioned by text.
     */
    fun syncNow(silent: Boolean = false) {
        val settings = _state.value.settings
        if (!settings.relayReady) {
            if (!silent) _state.update { it.copy(syncNote = "Add a workspace key to sync history.") }
            return
        }
        if (_state.value.syncing) return
        _state.update { it.copy(syncing = true, syncNote = null) }

        viewModelScope.launch {
            try {
                val merged = SyncEngine.run(
                    settings = settings,
                    conversations = _state.value.conversations,
                    facts = _state.value.memories,
                    deletions = deletions,
                )
                deletions = merged.deletions.toMutableMap()

                _state.update { state ->
                    val list = merged.conversations.ifEmpty { listOf(Conversation()) }
                    val active = state.activeId?.takeIf { id -> list.any { it.id == id } }
                        ?: list.first().id
                    state.copy(
                        conversations = list,
                        activeId = active,
                        memories = merged.facts,
                        syncing = false,
                        syncNote = "Synced · ${list.size} chats",
                    )
                }

                val current = _state.value
                conversationStore.save(current.conversations)
                conversationStore.saveDeletions(deletions)
                memoryStore.save(current.memories)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                _state.update {
                    it.copy(syncing = false, syncNote = error.message ?: "Sync failed.")
                }
            }
        }
    }

    /** Batches writes: a stream of tokens must not become a stream of uploads. */
    private fun schedulePush() {
        if (!_state.value.settings.relayReady) return
        pushJob?.cancel()
        pushJob = viewModelScope.launch {
            delay(1_500)
            runCatching {
                sync.push(
                    _state.value.settings,
                    _state.value.conversations,
                    _state.value.memories,
                    deletions,
                )
            }
        }
    }

    /* -------------------------------------------------------------- helpers */

    private fun replaceConversation(state: ChatUiState, conversation: Conversation): ChatUiState {
        val exists = state.conversations.any { it.id == conversation.id }
        val list = if (exists) {
            state.conversations.map { if (it.id == conversation.id) conversation else it }
        } else {
            listOf(conversation) + state.conversations
        }
        return state.copy(conversations = list.sortedByDescending { it.updatedAt })
    }

    private fun titleFrom(prompt: String): String {
        val line = prompt.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
        return if (line.length <= 42) line else line.take(42).trimEnd() + "…"
    }

    private fun persist() {
        conversationStore.save(_state.value.conversations)
        conversationStore.saveDeletions(deletions)
        schedulePush()
    }

    override fun onCleared() {
        jobs.forEach { it.cancel() }
        speaker.shutdown()
        conversationStore.save(_state.value.conversations)
        super.onCleared()
    }
}
