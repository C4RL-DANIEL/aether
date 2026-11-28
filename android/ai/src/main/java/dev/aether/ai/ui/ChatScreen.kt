package dev.aether.ai.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.aether.ai.ChatViewModel
import dev.aether.ai.data.Agents
import dev.aether.ai.data.Conversation
import dev.aether.ai.data.Message
import dev.aether.ai.data.MessageHit
import dev.aether.ai.data.MessageSearch
import dev.aether.ai.data.PromptIdeas
import dev.aether.ai.data.ToolRequest
import dev.aether.ai.data.Role
import dev.aether.ai.data.Attachment
import dev.aether.ai.data.Uploads
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(
    vm: ChatViewModel,
    incoming: Uri? = null,
    onIncomingHandled: () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val accent = accentFor(state.settings.accent)
    val context = LocalContext.current

    var showSettings by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }
    var showAgents by remember { mutableStateOf(false) }
    var showMemory by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Message?>(null) }
    // rememberSaveable so a half-typed message survives rotation.
    var draft by rememberSaveable { mutableStateOf("") }

    val activeAgent = Agents.byId(state.active?.agentId)

    // GetContent hands back a Uri the app never copies to disk: Uploads reads it
    // once, keeps a thumbnail, and the original stays where it was.
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) vm.attach(uri)
    }

    // The camera writes through this app's own FileProvider: the full frame
    // never lands in shared storage, and the app still only keeps a thumbnail.
    var shotUri by remember { mutableStateOf<Uri?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) shotUri?.let(vm::attach) else shotUri = null
    }

    // Anything shared into Aether from another app becomes the attachment.
    LaunchedEffect(incoming) {
        if (incoming != null) {
            vm.attach(incoming)
            onIncomingHandled()
        }
    }

    // On a device, back should close the open sheet instead of leaving the app.
    BackHandler(enabled = showSettings || showAgents || showHistory || showMemory || editing != null) {
        when {
            showSettings -> showSettings = false
            showAgents -> showAgents = false
            showMemory -> showMemory = false
            editing != null -> editing = null
            else -> showHistory = false
        }
    }

    AuroraBackground(accent, state.settings.animations) {
        Column(
            // safeDrawing is the union of system bars and the keyboard, so the
            // composer sits exactly above the keyboard with no double padding.
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            ChatTopBar(
                accent = accent,
                title = state.active?.title ?: "Aether",
                subtitle = state.settings.model,
                provider = state.settings.provider.short,
                streaming = state.streaming,
                agentName = activeAgent?.name,
                onHistory = { showHistory = true },
                onAgents = { showAgents = true },
                onNewChat = {
                    vm.newChat()
                    draft = ""
                },
                onSettings = { showSettings = true },
            )

            Box(Modifier.weight(1f)) {
                if (state.messages.isEmpty()) {
                    EmptyState(
                        accent = accent,
                        onIdea = { draft = it },
                    )
                } else {
                    MessageList(
                        messages = state.messages,
                        accent = accent,
                        streaming = state.streaming,
                        animations = state.settings.animations,
                        speakingId = state.speakingId,
                        onSpeak = vm::speak,
                        onEdit = { editing = it },
                        onRegenerate = vm::regenerate,
                    )
                }
            }

            state.toolRequest?.let { request ->
                ToolApprovalCard(
                    request = request,
                    running = state.toolRunning,
                    accent = accent,
                        onApprove = { vm.approveTool() },
                    onRemember = { vm.approveTool(rememberFor = 8 * 60 * 60 * 1000L) },
                    onSkip = vm::skipTool,
                )
            }

            Composer(
                value = draft,
                onValueChange = { draft = it },
                accent = accent,
                streaming = state.streaming,
                ready = state.settings.ready,
                tokens = state.messages.sumOf { it.tokens },
                elapsedMs = state.elapsedMs,
                attachment = state.attachment,
                attaching = state.attaching,
                                    onPick = { pickImage.launch("image/*") },
                    onCamera = {
                        val uri = newShotUri(context)
                        if (uri != null) {
                            shotUri = uri
                            takePicture.launch(uri)
                        }
                    },
                    onClearAttachment = vm::clearAttachment,
                onSend = {
                    val text = draft
                    if (text.isNotBlank() || state.attachment != null) {
                        vm.send(text)
                        draft = ""
                    }
                },
                onStop = vm::stop,
            )
        }

        /* ------------------------------------------------------------ errors */

        state.error?.let { error ->
            ErrorBar(error = error, onDismiss = vm::dismissError)
        }

        /* ---------------------------------------------------------- overlays */

        AnimatedVisibility(
            visible = showHistory,
            enter = Motion.softIn(),
            exit = Motion.softOut(),
        ) {
            HistoryOverlay(
                conversations = state.conversations,
                activeId = state.activeId,
                accent = accent,
                onSelect = {
                    vm.select(it)
                    showHistory = false
                },
                onDelete = vm::delete,
                onNew = {
                    vm.newChat()
                    showHistory = false
                },
                onClose = { showHistory = false },
            )
        }

        AnimatedVisibility(
            visible = showSettings,
            enter = Motion.pushIn(),
            exit = Motion.pushOut(),
        ) {
            SettingsScreen(
                settings = state.settings,
                accent = accent,
                onApply = {
                    vm.updateSettings(it)
                    showSettings = false
                },
                onClose = { showSettings = false },
                onClearAll = {
                    vm.clearAll()
                    showSettings = false
                },
                memoryCount = state.memories.size,
                onOpenMemory = {
                    showSettings = false
                    showMemory = true
                },
                usage = state.usage,
                usageTotal = state.usageTotal,
                hostNames = state.hosts.map { it.name },
                syncing = state.syncing,
                syncNote = state.syncNote,
                onSync = { vm.syncNow() },
                approvalCount = state.approvals.size,
                onClearApprovals = vm::clearApprovals,
            )
        }

        AnimatedVisibility(
            visible = showMemory,
            enter = Motion.pushIn(),
            exit = Motion.pushOut(),
        ) {
            MemoryScreen(
                accent = accent,
                facts = state.memories,
                onForget = vm::forget,
                onForgetAll = vm::forgetAll,
                onClose = { showMemory = false },
            )
        }

                        AnimatedVisibility(
            visible = editing != null,
            enter = Motion.sheetIn(),
            exit = Motion.sheetOut(),
        ) {
            editing?.let { message ->
                EditSheet(
                    message = message,
                    accent = accent,
                    onCancel = { editing = null },
                    onSend = { text ->
                        vm.editAndResend(message.id, text)
                        editing = null
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = showAgents,
            enter = Motion.sheetIn(),
            exit = Motion.sheetOut(),
        ) {
            AgentsScreen(
                accent = accent,
                activeAgentId = state.active?.agentId,
                onUse = { agent ->
                    vm.useAgent(agent)
                    showAgents = false
                },
                onClose = { showAgents = false },
            )
        }
    }
}

/* --------------------------------------------------------------- top bar */

@Composable
private fun ChatTopBar(
    accent: Accent,
    title: String,
    subtitle: String,
    provider: String,
    streaming: Boolean,
    agentName: String?,
    onHistory: () -> Unit,
    onAgents: () -> Unit,
    onNewChat: () -> Unit,
    onSettings: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AetherIconButton(Icons.Rounded.History, "History", onHistory)

        Spacer(Modifier.width(10.dp))

        Column(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(14.dp))
                .bounceClick(onClick = onSettings)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulseDot(if (streaming) accent.secondary else Success, size = 5.dp, animated = streaming)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = agentName ?: "$provider · $subtitle",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (agentName != null) accent.primary else TextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        // Mode, not an action: the agent button is tinted while one is bound.
        AetherIconButton(
            Icons.Rounded.AutoAwesome,
            "Agent skills",
            onAgents,
            accent = accent,
            tone = if (agentName != null) ButtonTone.Tinted else ButtonTone.Quiet,
        )

        Spacer(Modifier.width(8.dp))

        // The only filled control in the header: starting a new chat.
        AetherIconButton(
            Icons.Rounded.Add,
            "New chat",
            onNewChat,
            accent = accent,
            tone = ButtonTone.Primary,
        )
    }
}

@Composable
fun CircleIcon(
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
    accent: Accent? = null,
) {
    // Older screens still call this; it renders through the button system so
    // size, press feedback and colour cannot drift away from the rest.
    AetherIconButton(
        onClick = onClick,
        accent = accent ?: DefaultAccent,
        tone = if (accent != null) ButtonTone.Tinted else ButtonTone.Quiet,
    ) {
        icon(accent?.primary ?: TextMuted)
    }
}

/* ------------------------------------------------------------ empty state */

@Composable
private fun EmptyState(accent: Accent, onIdea: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            // Scrollable: on a 5" screen the greeting plus chips is taller than
            // the space above the composer.
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 26.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(58.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(accent.primary.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = Ink,
                modifier = Modifier.size(28.dp),
            )
        }

        Spacer(Modifier.height(22.dp))

        Text(
            text = "What should\nwe work on?",
            style = MaterialTheme.typography.displaySmall,
            color = TextPrimary,
        )

        Spacer(Modifier.height(10.dp))

        Text(
            text = "Pick a starting point, or just start typing. Every conversation is saved on this device.",
            style = MaterialTheme.typography.bodyLarge,
            color = TextMuted,
        )

        Spacer(Modifier.height(26.dp))

        PromptChips(accent = accent, onPick = onIdea)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PromptChips(accent: Accent, onPick: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PromptIdeas.forEach { idea ->
            Row(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.045f))
                    .border(1.dp, Line, RoundedCornerShape(14.dp))
                    .bounceClick { onPick(idea.prompt) }
                    .padding(horizontal = 13.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(accent.primary),
                )
                Spacer(Modifier.width(8.dp))
                Text(idea.label, style = MaterialTheme.typography.labelLarge, color = TextPrimary)
            }
        }
    }
}

/* ----------------------------------------------------------- message list */

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageList(
    messages: List<Message>,
    accent: Accent,
    streaming: Boolean,
    animations: Boolean,
    speakingId: String?,
    onSpeak: (Message) -> Unit,
    onEdit: (Message) -> Unit,
    onRegenerate: () -> Unit,
) {
    val listState = rememberLazyListState()

    // Two replies to the same turn are shown as two columns, not one after the
    // other: the point of compare mode is reading them against each other.
    val rows = remember(messages) {
        val grouped = mutableListOf<List<Message>>()
        var index = 0
        while (index < messages.size) {
            val current = messages[index]
            val next = messages.getOrNull(index + 1)
            val pair = current.role == Role.ASSISTANT &&
                next?.role == Role.ASSISTANT &&
                current.model != null &&
                next.model != null &&
                current.model != next.model
            if (pair) {
                grouped += listOf(current, next!!)
                index += 2
            } else {
                grouped += listOf(current)
                index += 1
            }
        }
        grouped
    }

    // Rows, not messages: a compare pair is one item in the list.
    LaunchedEffect(rows.size) {
        if (rows.isNotEmpty()) {
            listState.animateScrollToItem(rows.lastIndex)
        }
    }

    val lastLength = messages.lastOrNull()?.text?.length ?: 0
    LaunchedEffect(lastLength) {
        if (streaming && rows.isNotEmpty()) {
            listState.scrollToItem(rows.lastIndex)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 6.dp,
            bottom = 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(rows, key = { row -> row.joinToString("|") { it.id } }) { row ->
            if (row.size == 1) {
                val message = row.first()
                MessageBubble(
                    modifier = Modifier.animateItemPlacement(animationSpec = Motion.settle()),
                    message = message,
                    accent = accent,
                    isLast = message.id == messages.lastOrNull()?.id,
                    streaming = streaming && message.streaming,
                    animations = animations,
                    speakingId = speakingId,
                    onSpeak = onSpeak,
                    onEdit = onEdit,
                    onRegenerate = onRegenerate,
                )
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .animateItemPlacement(animationSpec = Motion.settle()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { message ->
                        MessageBubble(
                            modifier = Modifier.weight(1f),
                            message = message,
                            accent = accent,
                            isLast = false,
                            streaming = streaming && message.streaming,
                            animations = animations,
                            compact = true,
                            speakingId = speakingId,
                            onSpeak = onSpeak,
                            onEdit = onEdit,
                            onRegenerate = onRegenerate,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: Message,
    accent: Accent,
    isLast: Boolean,
    streaming: Boolean,
    animations: Boolean,
    speakingId: String?,
    onSpeak: (Message) -> Unit,
    onEdit: (Message) -> Unit,
    onRegenerate: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    val visibleState = remember {
        MutableTransitionState(!animations).apply { targetState = true }
    }

    AnimatedVisibility(
        visibleState = visibleState,
        modifier = modifier,
        enter = Motion.riseIn(),
    ) {
        if (message.role == Role.USER) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                Box(
                    Modifier
                        .fillMaxWidth(0.86f)
                        .clip(RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp))
                        .background(accent.primary)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    message.image?.let { image ->
                        BubbleThumb(thumbnail = image.thumbnail, label = image.name)
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = Ink,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (!streaming) {
                    Spacer(Modifier.height(4.dp))
                    MiniAction(
                        label = "Edit",
                        icon = {
                            Icon(
                                Icons.Rounded.Edit,
                                contentDescription = null,
                                tint = TextDim,
                                modifier = Modifier.size(13.dp),
                            )
                        },
                    ) { onEdit(message) }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                                            Box(
                            Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(accent.primary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                        Icon(
                            Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = Ink,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "AETHER",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextDim,
                    )
                    // With compare on, the model is part of the answer.
                    if (message.model != null && compact) {
                        Spacer(Modifier.width(5.dp))
                        Text(
                            message.model.substringAfterLast('/'),
                            style = MaterialTheme.typography.labelSmall,
                            color = accent.primary.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (streaming) {
                        Spacer(Modifier.width(8.dp))
                        PulseDot(accent.primary, size = 5.dp)
                    }
                }

                Spacer(Modifier.height(8.dp))

                if (message.text.isEmpty() && streaming) {
                    TypingDots(accent)
                } else {
                    MarkdownText(
                        source = message.text,
                        accent = accent,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (streaming) {
                        BlinkingCaret(accent)
                    }
                }

                if (!streaming && message.text.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // Read aloud, from the same row the text sits in.
                        MiniAction(
                            label = if (speakingId == message.id) "Stop" else "Listen",
                            icon = {
                                Icon(
                                    Icons.Rounded.VolumeUp,
                                    contentDescription = null,
                                    tint = if (speakingId == message.id) accent.primary else TextDim,
                                    modifier = Modifier.size(13.dp),
                                )
                            },
                        ) { onSpeak(message) }
                        Spacer(Modifier.width(6.dp))
                        MiniAction(
                            label = if (copied) "Copied" else "Copy",
                            icon = {
                                Icon(
                                    if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    tint = TextDim,
                                    modifier = Modifier.size(13.dp),
                                )
                            },
                        ) {
                            clipboard.setText(AnnotatedString(message.text))
                            copied = true
                        }
                        if (isLast) {
                            Spacer(Modifier.width(6.dp))
                            MiniAction(
                                label = "Retry",
                                icon = {
                                    Icon(
                                        Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        tint = TextDim,
                                        modifier = Modifier.size(13.dp),
                                    )
                                },
                                onClick = onRegenerate,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        MiniAction(
                            label = "Share",
                            icon = {
                                Icon(
                                    Icons.Rounded.Share,
                                    contentDescription = null,
                                    tint = TextDim,
                                    modifier = Modifier.size(13.dp),
                                )
                            },
                        ) {
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, message.text)
                            }
                            context.startActivity(Intent.createChooser(intent, "Share reply"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniAction(
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .bounceClick(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(5.dp))
        Text(label, fontSize = 10.5.sp, color = TextDim)
    }
}

@Composable
private fun TypingDots(accent: Accent) {
    val transition = rememberInfiniteTransition(label = "dots")
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val alpha by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        Motion.TYPING_MS,
                        delayMillis = index * Motion.TYPING_STAGGER_MS,
                    ),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "dot$index",
            )
            Box(
                Modifier
                    .padding(horizontal = 2.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(accent.primary.copy(alpha = alpha)),
            )
        }
    }
}

@Composable
private fun BlinkingCaret(accent: Accent) {
    val transition = rememberInfiniteTransition(label = "caret")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.1f,
        animationSpec = infiniteRepeatable(tween(Motion.CARET_MS), RepeatMode.Reverse),
        label = "alpha",
    )
    Box(
        Modifier
            .padding(top = 2.dp)
            .width(8.dp)
            .height(16.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(accent.primary.copy(alpha = alpha)),
    )
}

/* -------------------------------------------------------------- composer */

/** The thumbnail saved with the message, so history still shows the image. */
@Composable
private fun BubbleThumb(thumbnail: String, label: String) {
    val bitmap = remember(thumbnail) {
        thumbnail.takeIf { it.isNotBlank() }?.let { encoded ->
            runCatching {
                val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = label,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )
            Spacer(Modifier.width(8.dp))
        }
        Icon(
            Icons.Rounded.Image,
            contentDescription = null,
            tint = Ink.copy(alpha = 0.75f),
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Ink.copy(alpha = 0.8f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AttachmentStrip(attachment: Attachment?, attaching: Boolean, onClear: () -> Unit) {
    val bitmap = remember(attachment?.meta?.thumbnail) {
        attachment?.meta?.thumbnail?.takeIf { it.isNotBlank() }?.let { encoded ->
            runCatching {
                val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF0B0F18).copy(alpha = 0.92f))
            .border(1.dp, Line, RoundedCornerShape(16.dp))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                bitmap != null -> Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                attaching -> PulseDot(TextDim, size = 6.dp, animated = true)
            }
        }

        Spacer(Modifier.width(10.dp))

        Column(Modifier.weight(1f)) {
            Text(
                text = if (attaching) "Reading image…" else attachment?.meta?.name ?: "Image",
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            attachment?.let { picked ->
                val ocr = picked.meta.ocr
                Text(
                    text = buildString {
                        append(Uploads.describe(picked.meta.bytes.toLong()))
                        append(if (ocr.isBlank()) " · no text found" else " · ${ocr.length} chars of text")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .bounceClick { onClear() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = "Remove image",
                tint = TextMuted,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    accent: Accent,
    streaming: Boolean,
    ready: Boolean,
    tokens: Int,
    elapsedMs: Long,
    attachment: Attachment?,
    attaching: Boolean,
    onPick: () -> Unit,
    onCamera: () -> Unit,
    onClearAttachment: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val canSend = value.isNotBlank() || attachment != null

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (attachment != null || attaching) {
            AttachmentStrip(attachment = attachment, attaching = attaching, onClear = onClearAttachment)
            Spacer(Modifier.height(8.dp))
        }

        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF0B0F18).copy(alpha = 0.92f))
                .border(1.dp, accent.primary.copy(alpha = 0.22f), RoundedCornerShape(24.dp))
                .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .bounceClick(enabled = !streaming) { onPick() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Image,
                    contentDescription = "Attach an image",
                    tint = if (attachment != null) accent.primary else TextMuted,
                    modifier = Modifier.size(19.dp),
                )
            }

            Spacer(Modifier.width(4.dp))

            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .bounceClick(enabled = !streaming) { onCamera() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.CameraAlt,
                    contentDescription = "Take a photo",
                    tint = TextMuted,
                    modifier = Modifier.size(19.dp),
                )
            }

            Spacer(Modifier.width(6.dp))

            Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                if (value.isEmpty()) {
                    Text(
                        text = if (ready) "Message Aether…" else "Add a key in settings…",
                        style = MaterialTheme.typography.bodyLarge,
                        color = TextDim,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextPrimary),
                    cursorBrush = SolidColor(accent.primary),
                    maxLines = 6,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Default,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.width(8.dp))

            // The composer's one primary action. It is the same control in
            // every state; only the tone and the glyph change.
            AetherIconButton(
                onClick = { if (streaming) onStop() else onSend() },
                accent = accent,
                tone = when {
                    streaming -> ButtonTone.Secondary
                    canSend -> ButtonTone.Primary
                    else -> ButtonTone.Quiet
                },
                size = 46.dp,
                enabled = streaming || canSend,
            ) {
                AnimatedContent(
                    targetState = streaming,
                    transitionSpec = { Motion.softIn() togetherWith Motion.softOut() },
                    label = "send-stop",
                ) { isStreaming ->
                    if (isStreaming) {
                        Icon(
                            Icons.Rounded.Stop,
                            contentDescription = "Stop",
                            tint = TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Icon(
                            Icons.Rounded.ArrowUpward,
                            contentDescription = "Send",
                            tint = if (canSend) Ink else TextDim,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        }

        if (tokens > 0) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 7.dp, start = 6.dp, end = 6.dp),
            ) {
                Text(
                    "≈ $tokens tokens",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextDim,
                )
                Spacer(Modifier.weight(1f))
                if (elapsedMs > 0) {
                    Text(
                        "${elapsedMs / 1000.0}s",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextDim,
                    )
                }
            }
        }
    }
}

/* ----------------------------------------------------------- error banner */

@Composable
private fun ErrorBar(error: String, onDismiss: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Row(
            Modifier
                .statusBarsPadding()
                .padding(14.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF2A1016))
                .border(1.dp, Danger.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(Danger))
            Spacer(Modifier.width(10.dp))
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFFFD7D7),
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .bounceClick(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Dismiss", tint = Color(0xFFFFD7D7), modifier = Modifier.size(16.dp))
            }
        }
    }
}

/* -------------------------------------------------------- history drawer */

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryOverlay(
    conversations: List<Conversation>,
    activeId: String?,
    accent: Accent,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onNew: () -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = conversations.filter {
        query.isBlank() ||
            it.title.contains(query, ignoreCase = true) ||
            it.preview.contains(query, ignoreCase = true)
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .bounceClick(press = false, onClick = onClose),
    ) {
        Column(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.86f)
                .clip(RoundedCornerShape(0.dp, 28.dp, 28.dp, 0.dp))
                .background(Color(0xFF080B13))
                .border(1.dp, Line, RoundedCornerShape(0.dp, 28.dp, 28.dp, 0.dp))
                .bounceClick(press = false, onClick = {})
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Conversations", color = accent.primary)
                Spacer(Modifier.weight(1f))
                CircleIcon(icon = { tint ->
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = tint, modifier = Modifier.size(17.dp))
                }, onClick = onClose)
            }

            Spacer(Modifier.height(14.dp))

            NeonButton(
                text = "New conversation",
                accent = accent,
                modifier = Modifier.fillMaxWidth(),
                icon = {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = Ink, modifier = Modifier.size(17.dp))
                },
                onClick = onNew,
            )

            Spacer(Modifier.height(14.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(13.dp))
                    .background(Color.Black.copy(alpha = 0.4f))
                    .border(1.dp, Line, RoundedCornerShape(13.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Search,
                    contentDescription = null,
                    tint = TextDim,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            "Search conversations",
                            fontSize = 13.sp,
                            color = TextDim,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextPrimary),
                        cursorBrush = SolidColor(accent.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Search reaches into message bodies now, not just titles.
            val hits = remember(query, conversations) {
                MessageSearch.find(conversations, query)
            }

            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hits.isNotEmpty()) {
                    item {
                        SectionLabel("${hits.size} matches in messages", color = accent.primary)
                    }
                    items(hits) { hit ->
                        HitRow(hit = hit, accent = accent) { onSelect(hit.conversationId) }
                    }
                    item { Spacer(Modifier.height(8.dp)) }
                }
                items(filtered, key = { it.id }) { conversation ->
                    Row(
                        Modifier
                            .animateItemPlacement(animationSpec = Motion.settle())
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (conversation.id == activeId) accent.primary.copy(alpha = 0.1f)
                                else Color.White.copy(alpha = 0.03f),
                            )
                            .border(
                                1.dp,
                                if (conversation.id == activeId) accent.primary.copy(alpha = 0.35f) else Line,
                                RoundedCornerShape(16.dp),
                            )
                            .bounceClick { onSelect(conversation.id) }
                            .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                conversation.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                conversation.preview,
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextDim,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                relativeTime(conversation.updatedAt) + " · ${conversation.messages.size} messages",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextDim.copy(alpha = 0.7f),
                            )
                        }
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .bounceClick { onDelete(conversation.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete",
                                tint = TextDim,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/* --------------------------------------------------------------- helpers */

fun relativeTime(at: Long): String {
    if (at <= 0) return "—"
    val delta = System.currentTimeMillis() - at
    return when {
        delta < 60_000 -> "just now"
        delta < 3_600_000 -> "${delta / 60_000}m ago"
        delta < 86_400_000 -> "${delta / 3_600_000}h ago"
        delta < 604_800_000 -> "${delta / 86_400_000}d ago"
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(at))
    }
}

/* ------------------------------------------------------------ host tools */

/**
 * The model can only *ask*. It names a catalog action, and this card is the
 * approval step: nothing reaches the machine until Run is tapped.
 */
@Composable
private fun ToolApprovalCard(
    request: ToolRequest,
    running: Boolean,
    accent: Accent,
    onApprove: () -> Unit,
    onRemember: () -> Unit,
    onSkip: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(accent.primary.copy(alpha = 0.10f))
                .border(1.dp, accent.primary.copy(alpha = 0.32f), RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(accent.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = Ink, modifier = Modifier.size(15.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Run on ${request.host.name}?",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                )
                Text(
                    request.action.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextMuted,
                )
                Text(
                    request.action.id,
                    fontFamily = CodeFont,
                    fontSize = 10.sp,
                    color = TextDim,
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AetherButton(
                text = if (running) "Running…" else "Run",
                onClick = onApprove,
                modifier = Modifier.weight(1f),
                accent = accent,
                tone = ButtonTone.Primary,
                size = ButtonSize.Compact,
                loading = running,
                enabled = !running,
                fillWidth = true,
            )
            AetherButton(
                text = "Not now",
                onClick = onSkip,
                modifier = Modifier.weight(1f),
                accent = accent,
                tone = ButtonTone.Ghost,
                size = ButtonSize.Compact,
                fillWidth = true,
            )
        }
        Spacer(Modifier.height(6.dp))
        AetherButton(
            text = "Always allow this action for 8 hours",
            onClick = onRemember,
            modifier = Modifier.fillMaxWidth(),
            accent = accent,
            tone = ButtonTone.Quiet,
            size = ButtonSize.Compact,
            enabled = !running,
            fillWidth = true,
        )
        Spacer(Modifier.height(6.dp))
    }
}

/* --------------------------------------------------------------- search row */

@Composable
private fun HitRow(hit: MessageHit, accent: Accent, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.035f))
            .border(1.dp, Line, RoundedCornerShape(14.dp))
            .bounceClick(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                hit.conversationTitle,
                style = MaterialTheme.typography.labelSmall,
                color = accent.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(relativeTime(hit.at), fontSize = 9.sp, color = TextDim)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            hit.snippet,
            style = MaterialTheme.typography.bodyMedium,
            color = TextMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A cache file plus this app's FileProvider: the camera writes nowhere shared. */
private fun newShotUri(context: android.content.Context): Uri? = runCatching {
    val dir = File(context.cacheDir, "shots").apply { mkdirs() }
    val file = File(dir, "shot-${System.currentTimeMillis()}.jpg")
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}.getOrNull()

/* --------------------------------------------------------------- edit */

/**
 * Change what you asked without losing the old attempt. Sending here forks the
 * conversation at the edited message, so both readings stay readable.
 */
@Composable
private fun EditSheet(
    message: Message,
    accent: Accent,
    onCancel: () -> Unit,
    onSend: (String) -> Unit,
) {
    var draft by remember(message.id) { mutableStateOf(message.text) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .bounceClick(press = false, onClick = onCancel),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp, 28.dp, 0.dp, 0.dp))
                .background(Color(0xFF080B13))
                .border(1.dp, Line, RoundedCornerShape(28.dp, 28.dp, 0.dp, 0.dp))
                .bounceClick(press = false, onClick = {})
                .imePadding()
                .navigationBarsPadding()
                .padding(20.dp),
        ) {
            SectionLabel("Edit and send again", color = accent.primary)
            Spacer(Modifier.height(8.dp))
            Text(
                "The original stays as its own chat; this reply continues from the edit.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextDim,
            )
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black.copy(alpha = 0.4f))
                    .border(1.dp, Line, RoundedCornerShape(16.dp))
                    .padding(14.dp),
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextPrimary),
                    cursorBrush = SolidColor(accent.primary),
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AetherButton(
                    text = "Cancel",
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                    accent = accent,
                    tone = ButtonTone.Ghost,
                    fillWidth = true,
                )
                AetherButton(
                    text = "Send branch",
                    onClick = { onSend(draft) },
                    modifier = Modifier.weight(1f),
                    accent = accent,
                    tone = ButtonTone.Primary,
                    enabled = draft.isNotBlank(),
                    fillWidth = true,
                )
            }
        }
    }
}
