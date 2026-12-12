package ai.antigem.ui.components

import ai.antigem.data.clipboard.SafeClipboard
import ai.antigem.ui.components.feedselect.isInFeedSelection
import ai.antigem.ui.components.feedselect.rememberFeedText
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import android.net.Uri
import android.content.Intent
import java.io.File
import ai.antigem.data.remote.HubMediaResolver
import kotlinx.coroutines.launch
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.theme.ClaudeTerracotta
import ai.antigem.theme.GeminiBlue
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.HeadsetMic
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.util.Locale
import ai.antigem.i18n.L

@Composable
fun MessageBubble(
    message: ChatMessage,
    modelId: String = "gemini",
    isDevModeEnabled: Boolean = false,
    onEdit: (ChatMessage) -> Unit = {},
    onRetry: (ChatMessage) -> Unit = {},
    onApproveTool: ((ai.antigem.domain.model.ToolCall, String) -> Unit)? = null,
    onRejectTool: ((ai.antigem.domain.model.ToolCall, String) -> Unit)? = null,
    onTerminateTool: ((ai.antigem.domain.model.ToolCall, String) -> Unit)? = null,
    onSubmitChoices: ((ai.antigem.domain.model.ToolCall, String, List<ai.antigem.data.remote.dto.AskQuestionResponseItemDto>, String) -> Unit)? = null,
    onSkipChoices: ((ai.antigem.domain.model.ToolCall, String, List<ai.antigem.data.remote.dto.AskQuestionResponseItemDto>) -> Unit)? = null,
    onUpdateSummary: ((String) -> Unit)? = null,
    onDeleteSummary: (() -> Unit)? = null,
    onViewRawPayload: ((String) -> Unit)? = null,
    onShowArtifacts: (() -> Unit)? = null,
    artifactsCount: Int = 0,
    summarizingModelName: String = "AI",
    pendingQueuedUserMessage: String? = null,
    /** The token, cache and time stats under the reply (Settings → Appearance). */
    showStats: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    if (message.role == MessageRole.SUMMARY) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            if (message.isStreaming) {
                LiveSummarizingCard(
                    modelName = summarizingModelName,
                    pendingQueuedMessage = pendingQueuedUserMessage
                )
            } else {
                ActiveContextSummaryCard(
                    summaryText = message.content,
                    onEditSummary = onUpdateSummary?.let { cb -> { text: String -> cb(text) } },
                    onDeleteSummary = onDeleteSummary
                )
            }
        }
        return
    }

    val isUser = message.role == MessageRole.USER
    var showUserActions by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = if (isUser) 20.dp else 4.dp,
                bottom = if (isUser) 6.dp else 10.dp
            ),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        val hasActiveRunningTool = message.toolCalls.any { it.status == "RUNNING" || it.status == "PENDING_APPROVAL" || it.status == "AWAITING_CHOICE" }

        // Thinking block (for assistant responses)
        if (!isUser && !message.thoughtText.isNullOrEmpty()) {
            ThinkingAccordion(
                thoughtText = message.thoughtText,
                durationMs = message.thoughtDurationMs,
                isStreaming = message.isStreaming && !hasActiveRunningTool
            )
            Spacer(modifier = Modifier.height(4.dp))
        }

        // Context Compaction / Summary Banner (if this turn contains a summary)
        if (!message.contextSummary.isNullOrBlank() && message.contextSummary != "null") {
            ContextSummaryCheckpointBanner(summaryText = message.contextSummary)
        }

        // Message Content Bubble
        if (isUser) {
            Column(horizontalAlignment = Alignment.End) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 320.dp)
                        .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        // TalkBack: the actions under the bubble are also in its actions menu (no need to open the row).
                        // A heading: TalkBack's heading navigation jumps prompt to prompt in a long chat (the reply follows each)
                        .semantics {
                            heading()
                            customActions = buildList {
                                add(CustomAccessibilityAction(L.common.copy) {
                                    if (SafeClipboard.copy(context, "Copied Prompt", message.content)) Toast.makeText(context, L.components.messageBubble.copiedPrompt, Toast.LENGTH_SHORT).show()
                                    true
                                })
                                add(CustomAccessibilityAction(L.components.messageBubble.editPrompt) { onEdit(message); true })
                                add(CustomAccessibilityAction(L.components.messageBubble.retryPrompt) { onRetry(message); true })
                                val payload = message.rawContent ?: message.rawPayload
                                if (!payload.isNullOrBlank()) {
                                    add(CustomAccessibilityAction(L.components.messageBubble.viewRawRequestPayload) { onViewRawPayload?.invoke(payload); true })
                                }
                            }
                        }
                        .clickable(onClickLabel = if (showUserActions) L.components.a11y.hideMessageActions else L.components.a11y.showMessageActions) { showUserActions = !showUserActions }
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    val userFeed = rememberFeedText(0L)
                    val userText: @Composable () -> Unit = {
                        Text(
                            text = message.content,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                            onTextLayout = { userFeed?.onTextLayout?.invoke(it) },
                            modifier = userFeed?.modifier ?: Modifier
                        )
                    }
                    if (isInFeedSelection()) userText() else SelectionContainer { userText() }
                }

                // Action icons shown on tap/press below sent user message
                AnimatedVisibility(
                    visible = showUserActions,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Row(
                        modifier = Modifier.padding(top = 4.dp, end = 2.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Copy Prompt
                        IconButton(
                            onClick = {
                                if (SafeClipboard.copy(context, "Copied Prompt", message.content)) Toast.makeText(context, L.components.messageBubble.copiedPrompt, Toast.LENGTH_SHORT).show()
                                showUserActions = false
                            },
                            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = L.common.copy,
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        // Edit Prompt
                        IconButton(
                            onClick = {
                                onEdit(message)
                                showUserActions = false
                            },
                            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = L.components.messageBubble.editPrompt,
                                tint = ClaudeTerracotta,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        // Retry Prompt
                        IconButton(
                            onClick = {
                                onRetry(message)
                                showUserActions = false
                            },
                            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = L.components.messageBubble.retryPrompt,
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        val payloadToShow = message.rawContent ?: message.rawPayload
                        if (!payloadToShow.isNullOrBlank()) {
                            Spacer(modifier = Modifier.width(4.dp))
                            IconButton(
                                onClick = {
                                    onViewRawPayload?.invoke(payloadToShow)
                                    showUserActions = false
                                },
                                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DataObject,
                                    contentDescription = L.components.messageBubble.viewRawRequestPayload,
                                    tint = ai.antigem.theme.AppColors.accentTeal,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // Assistant response
            Column(modifier = Modifier.fillMaxWidth()) {
                if (message.content.isNotEmpty() || message.toolCalls.isNotEmpty()) {
                    val body: @Composable () -> Unit = {
                        MarkdownContent(
                            content = message.content,
                            toolCalls = message.toolCalls,
                            onApproveTool = if (onApproveTool != null) { toolCall -> onApproveTool(toolCall, message.id) } else null,
                            onRejectTool = if (onRejectTool != null) { toolCall -> onRejectTool(toolCall, message.id) } else null,
                            onTerminateTool = if (onTerminateTool != null) { toolCall -> onTerminateTool(toolCall, message.id) } else null,
                            onSubmitChoices = if (onSubmitChoices != null) { toolCall, responses, summary -> onSubmitChoices(toolCall, message.id, responses, summary) } else null,
                            onSkipChoices = if (onSkipChoices != null) { toolCall, responses -> onSkipChoices(toolCall, message.id, responses) } else null
                        )
                    }
                    if (isInFeedSelection()) body() else SelectionContainer { body() }

                } else if (message.isStreaming && !hasActiveRunningTool && message.content.isEmpty() && message.thoughtText.isNullOrEmpty() && message.toolCalls.isEmpty()) {
                    ModelTypingIndicator(modelId = modelId)
                }

                // Token Telemetry and Action Icons (Copy, Retry, Raw Payload, Artifacts)
                if (!message.isStreaming && message.content.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                    ) {
                        // Token & Cache Telemetry Badge (Displayed just above action icons)
                        if (showStats && message.tokenUsage != null) {
                            val payloadToShow = message.rawContent ?: message.rawPayload
                            TokenUsageTelemetryPill(
                                usage = message.tokenUsage,
                                onViewPayload = if (!payloadToShow.isNullOrBlank()) {
                                    { onViewRawPayload?.invoke(payloadToShow) }
                                } else null
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Start,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    if (SafeClipboard.copy(context, "Copied Response", MemoryBlocks.strip(message.content))) Toast.makeText(context, L.components.messageBubble.copiedResponse, Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ContentCopy,
                                    contentDescription = L.components.messageBubble.copyMessage,
                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                                    modifier = Modifier.size(15.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(4.dp))

                            MessageReadAloudControls(
                                messageId = message.id,
                                content = message.content
                            )

                            Spacer(modifier = Modifier.width(4.dp))

                            IconButton(
                                onClick = { onRetry(message) },
                                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = L.components.messageBubble.regenerateResponse,
                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }

                            val payloadToShow = message.rawContent ?: message.rawPayload
                            if (!payloadToShow.isNullOrBlank()) {
                                Spacer(modifier = Modifier.width(4.dp))
                                IconButton(
                                    onClick = { onViewRawPayload?.invoke(payloadToShow) },
                                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DataObject,
                                        contentDescription = L.components.messageBubble.viewRawRequestPayload,
                                        tint = ai.antigem.theme.AppColors.accentTeal,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            if (onShowArtifacts != null && artifactsCount > 0) {
                                Spacer(modifier = Modifier.width(4.dp))
                                IconButton(
                                    onClick = onShowArtifacts,
                                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Layers,
                                        contentDescription = L.components.a11y.viewArtifacts(artifactsCount),
                                        tint = ClaudeTerracotta,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun UserMessageBubble(
    message: ChatMessage,
    isLastUserMessage: Boolean = false,
    isDevModeEnabled: Boolean = false,
    onEdit: (ChatMessage) -> Unit = {},
    onRetry: (ChatMessage) -> Unit = {},
    onViewRawPayload: ((String) -> Unit)? = null,
    /** false in a read-only chat: no "undo and edit". */
    canEdit: Boolean = true,
    /** The project checkpoint saved right before this message (Settings → Project checkpoints), if any. */
    checkpoint: ai.antigem.data.checkpoint.CheckpointSummary? = null,
    /** Opens "go back to before this message" (files and/or chat). */
    onRestoreCheckpoint: ((ChatMessage) -> Unit)? = null,
    /** In-conversation branch switcher info when this user turn has sibling branches. */
    branchSlot: ai.antigem.data.agent.agy.BranchSlotInfo? = null,
    onSwitchBranch: ((String) -> Unit)? = null,
    onOpenBranchTree: (() -> Unit)? = null,
    /** True when editing creates a non-destructive sibling branch instead of deleting following turns. */
    editAsBranch: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showUserActions by remember { mutableStateOf(false) }
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    // the prompt as it was sent, hidden parts included (for debugging)
    var showFullPrompt by remember { mutableStateOf(false) }
    // how many hidden blocks AntiGem added to this prompt (memory, app context, an expanded command)
    // (a plain search, no regex: a prompt with its context can be long, and this runs each time the bubble comes
    // back on screen)
    val contextBlocks = remember(message.sentContent) { message.sentContent?.let { countContextBlocks(it) } ?: 0 }
    if (showFullPrompt) {
        FullPromptDialog(prompt = fullPromptOf(message), attachmentCount = message.attachments.size, onDismiss = { showFullPrompt = false })
    }

    if (previewImageUrl != null) {
        FullScreenImageDialog(
            imageUrl = previewImageUrl!!,
            title = L.components.messageBubble.imagePreview,
            onDismiss = { previewImageUrl = null }
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.End
    ) {
        if (!message.contextSummary.isNullOrBlank() && message.contextSummary != "null") {
            ContextSummaryCheckpointBanner(summaryText = message.contextSummary)
        }

        // After "Show less" on a message taller than the screen, the list would otherwise be left
        // scrolled past it, so collapsing looks like it did nothing
        val bubbleBringIntoView = remember { BringIntoViewRequester() }
        var collapseRequests by remember { mutableIntStateOf(0) }
        LaunchedEffect(collapseRequests) {
            if (collapseRequests > 0) {
                withFrameNanos { }
                bubbleBringIntoView.bringIntoView()
            }
        }

        Box(
            modifier = Modifier
                .widthIn(max = 330.dp)
                .bringIntoViewRequester(bubbleBringIntoView)
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                // TalkBack: the actions under the bubble are also in its actions menu (no need to open the row).
                // A heading: TalkBack's heading navigation jumps prompt to prompt in a long chat (the reply follows each)
                .semantics {
                    heading()
                    customActions = buildList {
                        add(CustomAccessibilityAction(L.common.copy) {
                            if (SafeClipboard.copy(context, "Copied Prompt", message.content)) Toast.makeText(context, L.components.messageBubble.copiedPrompt, Toast.LENGTH_SHORT).show()
                            true
                        })
                        add(CustomAccessibilityAction(L.components.messageBubble.viewFullPrompt) { showFullPrompt = true; true })
                        if (canEdit) add(CustomAccessibilityAction(if (editAsBranch) L.components.messageBubble.editAsNewBranch else L.components.messageBubble.undoAndEditPrompt) { onEdit(message); true })
                        if (checkpoint != null && onRestoreCheckpoint != null) {
                            add(CustomAccessibilityAction(L.components.messageBubble.restoreToBeforeThisMessage) { onRestoreCheckpoint(message); true })
                        }
                        val payload = message.rawContent ?: message.rawPayload
                        if (isDevModeEnabled && !payload.isNullOrBlank()) {
                            add(CustomAccessibilityAction(L.components.messageBubble.viewRawRequestPayload) { onViewRawPayload?.invoke(payload); true })
                        }
                    }
                }
                .clickable(onClickLabel = if (showUserActions) L.components.a11y.hideMessageActions else L.components.a11y.showMessageActions) { showUserActions = !showUserActions }
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // 1. Audio attachments player
                val audioAtts = remember(message.attachments) { message.attachments.filter { it.isAudio } }
                for (att in audioAtts) {
                    ChatAudioPlayer(attachment = att)
                }

                // 2. Image attachments preview
                val imageAtts = remember(message.attachments) {
                    message.attachments.filter {
                        // an image sent only by path (too big to shrink, TIFF, …) is a file card that opens it
                        !(it.reference && it.base64.isNullOrBlank()) && (
                            it.isImage || it.name.endsWith(".jpg", true) || it.name.endsWith(".png", true) ||
                                it.name.endsWith(".jpeg", true) || it.name.endsWith(".webp", true) ||
                                it.name.endsWith(".gif", true) || it.mimeType?.startsWith("image/") == true
                        )
                    }
                }
                if (imageAtts.isNotEmpty()) {
                    UserMessageImagesGrid(
                        attachments = imageAtts,
                        onImageClick = { previewImageUrl = it }
                    )
                }

                // 3. Document / other attachments
                val docAtts = remember(message.attachments, imageAtts) {
                    message.attachments.filter { !it.isAudio && !imageAtts.contains(it) }
                }
                if (docAtts.isNotEmpty()) {
                    for (doc in docAtts) {
                        UserMessageDocumentItem(attachment = doc)
                    }
                }

                // a request said in an Antigravity voice call (the bubble shows what was said, not the call's prompt)
                if (message.viaVoice) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.HeadsetMic,
                            contentDescription = null,
                            tint = GeminiBlue,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(L.common.voice, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = GeminiBlue)
                    }
                }

                // 4. Text content (if not just placeholder "Voice note")
                val displayContent = remember(message.content) { formatUserDisplayContent(message.content) }
                val lineCount = remember(displayContent) { displayContent.lines().size }
                // Keyed on the message so an edited/resent prompt always starts collapsed
                var isTextExpanded by remember(message.id, displayContent) { mutableStateOf(false) }
                // Measured, not guessed: wrapped lines count too, and short text never gets the toggle. Read in the same
                // layout pass that measures the text (see the Layout below): the bubble has its final height in its first
                // frame (a toggle added a frame later made the chat jump when it opened or a long prompt came into view)
                val textOverflows = remember(message.id, displayContent) { booleanArrayOf(false) }

                // Slash commands that expanded (plugins, custom commands) stand out from the typed text
                val styledContent = remember(displayContent) {
                    val ranges = ai.antigem.data.remote.PromptExpansion.commandRanges(displayContent)
                    androidx.compose.ui.text.buildAnnotatedString {
                        append(displayContent)
                        ranges.forEach {
                            addStyle(
                                androidx.compose.ui.text.SpanStyle(
                                    color = ClaudeTerracotta,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                it.first, it.last + 1
                            )
                        }
                    }
                }
                if (displayContent.isNotBlank() && !(audioAtts.isNotEmpty() && (displayContent == "Voice note" || displayContent == "Voice message"))) {
                    // the text, and under it the Show more / Show less toggle, placed only when the text is cut (known
                    // while the text is measured, so both come in the same frame)
                    androidx.compose.ui.layout.Layout(content = {
                        val userFeed = rememberFeedText(0L)
                        val userText: @Composable () -> Unit = {
                            Text(
                                text = styledContent,
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = if (isTextExpanded) Int.MAX_VALUE else 6,
                                overflow = TextOverflow.Ellipsis,
                                onTextLayout = {
                                    userFeed?.onTextLayout?.invoke(it)
                                    if (!isTextExpanded) textOverflows[0] = it.hasVisualOverflow
                                },
                                modifier = userFeed?.modifier ?: Modifier
                            )
                        }
                        Box { if (isInFeedSelection()) userText() else SelectionContainer { userText() } }
                        Column {
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    // TalkBack: "Expanded" / "Collapsed"
                                    .semantics { stateDescription = if (isTextExpanded) L.components.a11y.expanded else L.components.a11y.collapsed }
                                    .clickable(role = Role.Button) {
                                        if (isTextExpanded) collapseRequests++
                                        isTextExpanded = !isTextExpanded
                                    }
                                    .padding(vertical = 2.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val toggleText = if (isTextExpanded) L.components.messageBubble.showLess else L.components.messageBubble.showMoreLinecountLines(lineCount)
                                Text(
                                    text = toggleText,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ClaudeTerracotta,
                                    // read without the ▲ / ▼ ("black down-pointing triangle")
                                    modifier = Modifier.clearAndSetSemantics { contentDescription = toggleText.replace("▲", "").replace("▼", "").trim() }
                                )
                            }
                        }
                    }) { measurables, constraints ->
                        // the text first: measuring it reports whether it is cut (onTextLayout, above)
                        // (each child as in the Column this was: no minimum size of its own)
                        val loose = constraints.copy(minWidth = 0, minHeight = 0)
                        val text = measurables[0].measure(loose)
                        val toggle = if (isTextExpanded || textOverflows[0]) measurables[1].measure(loose) else null
                        val width = maxOf(text.width, toggle?.width ?: 0).coerceIn(constraints.minWidth, constraints.maxWidth)
                        val height = (text.height + (toggle?.height ?: 0)).coerceIn(constraints.minHeight, constraints.maxHeight)
                        layout(width, height) {
                            text.placeRelative(0, 0)
                            toggle?.placeRelative(0, text.height)
                        }
                    }
                }
                // what the voice said while handing the request to the agent
                if (message.viaVoice && !message.voiceLine.isNullOrBlank()) {
                    Text(
                        text = "“${message.voiceLine}…”",
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                }
            }
        }

        // In-conversation branch switcher (< 1 / 2 >) and/or project restore point pill
        if ((branchSlot != null && branchSlot.totalCount > 1 && onSwitchBranch != null) || (checkpoint != null && onRestoreCheckpoint != null)) {
            Row(
                modifier = Modifier.padding(top = 5.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (branchSlot != null && branchSlot.totalCount > 1 && onSwitchBranch != null) {
                    BranchSwitcherRow(
                        branchSlot = branchSlot,
                        onSwitchBranch = onSwitchBranch,
                        onOpenBranchTree = onOpenBranchTree
                    )
                }
                if (checkpoint != null && onRestoreCheckpoint != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(role = Role.Button) { onRestoreCheckpoint(message) }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = L.components.messageBubble.restorePoint,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                        )
                    }
                }
            }
        }

        // Action icons shown on tap/press below sent user message
        AnimatedVisibility(
            visible = showUserActions,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Row(
                modifier = Modifier.padding(top = 4.dp, end = 2.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Copy Prompt
                IconButton(
                    onClick = {
                        if (SafeClipboard.copy(context, "Copied Prompt", message.content)) Toast.makeText(context, L.components.messageBubble.copiedPrompt, Toast.LENGTH_SHORT).show()
                        showUserActions = false
                    },
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = L.common.copy,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                        modifier = Modifier.size(15.dp)
                    )
                }

                // The full prompt as sent, hidden parts included
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(
                    onClick = {
                        showFullPrompt = true
                        showUserActions = false
                    },
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Visibility,
                        contentDescription = L.components.messageBubble.viewFullPrompt,
                        // coloured when AntiGem added context to this prompt
                        tint = if (contextBlocks > 0) ClaudeTerracotta else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                        modifier = Modifier.size(16.dp)
                    )
                }
                // "+2": the hidden blocks sent along (the eye shows them)
                if (contextBlocks > 0) {
                    Text(
                        text = L.components.messageBubble.contextSent(contextBlocks),
                        fontSize = 10.5.sp,
                        color = ClaudeTerracotta,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(role = Role.Button, onClickLabel = L.components.messageBubble.viewFullPrompt) {
                                showFullPrompt = true
                                showUserActions = false
                            }
                            .padding(horizontal = 3.dp, vertical = 2.dp)
                    )
                }

                // Edit Prompt
                if (canEdit) Spacer(modifier = Modifier.width(4.dp))
                if (canEdit) IconButton(
                    onClick = {
                        onEdit(message)
                        showUserActions = false
                    },
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = if (editAsBranch) L.components.messageBubble.editAsNewBranch else L.components.messageBubble.undoAndEditPrompt,
                        tint = ClaudeTerracotta,
                        modifier = Modifier.size(15.dp)
                    )
                }

                // Go back to the project checkpoint saved before this message
                if (checkpoint != null && onRestoreCheckpoint != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    IconButton(
                        onClick = {
                            onRestoreCheckpoint(message)
                            showUserActions = false
                        },
                        modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = L.components.messageBubble.restoreToBeforeThisMessage,
                            tint = ai.antigem.theme.AppColors.info,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                val payloadToShow = message.rawContent ?: message.rawPayload
                if (isDevModeEnabled && !payloadToShow.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(4.dp))
                    IconButton(
                        onClick = {
                            onViewRawPayload?.invoke(payloadToShow)
                            showUserActions = false
                        },
                        modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DataObject,
                            contentDescription = L.components.messageBubble.viewRawRequestPayload,
                            tint = ai.antigem.theme.AppColors.accentTeal,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun BranchSwitcherRow(
    branchSlot: ai.antigem.data.agent.agy.BranchSlotInfo,
    onSwitchBranch: (String) -> Unit,
    onOpenBranchTree: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val prevId = branchSlot.prevTargetCascadeId
    val nextId = branchSlot.nextTargetCascadeId
    val currentLabel = branchSlot.currentIndex + 1
    val totalLabel = branchSlot.totalCount
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(onSurface.copy(alpha = 0.06f))
            .padding(horizontal = 2.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = { if (prevId != null) onSwitchBranch(prevId) },
            enabled = prevId != null,
            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(24.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ChevronLeft,
                contentDescription = L.components.messageBubble.previousBranch,
                tint = onSurface.copy(alpha = if (prevId != null) 0.75f else 0.22f),
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = "$currentLabel / $totalLabel",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (onOpenBranchTree != null) ClaudeTerracotta else onSurface.copy(alpha = 0.7f),
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .then(
                    if (onOpenBranchTree != null) {
                        Modifier.clickable(
                            role = Role.Button,
                            onClickLabel = L.components.messageBubble.openBranchTree,
                            onClick = onOpenBranchTree
                        )
                    } else Modifier
                )
                .padding(horizontal = 5.dp, vertical = 2.dp)
                .semantics {
                    contentDescription = L.components.messageBubble.branchCurrentOfTotal(currentLabel, totalLabel)
                }
        )
        IconButton(
            onClick = { if (nextId != null) onSwitchBranch(nextId) },
            enabled = nextId != null,
            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(24.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = L.components.messageBubble.nextBranch,
                tint = onSurface.copy(alpha = if (nextId != null) 0.75f else 0.22f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
fun AssistantMessageFooter(
    message: ChatMessage,
    isDevModeEnabled: Boolean = false,
    onRetry: (ChatMessage) -> Unit = {},
    onViewRawPayload: ((String) -> Unit)? = null,
    onShowArtifacts: (() -> Unit)? = null,
    artifactsCount: Int = 0,
    /** false in a read-only chat: no "regenerate". */
    canRetry: Boolean = true,
    /** The token, cache and time stats above the actions (Settings → Appearance). */
    showStats: Boolean = true,
    /** True when regenerating creates a non-destructive sibling branch. */
    regenerateAsBranch: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
    ) {
        // Token & Cache Telemetry Badge (Displayed just above action icons)
        if (showStats && message.tokenUsage != null) {
            val payloadToShow = message.rawContent ?: message.rawPayload
            TokenUsageTelemetryPill(
                usage = message.tokenUsage,
                onViewPayload = if (!payloadToShow.isNullOrBlank()) {
                    { onViewRawPayload?.invoke(payloadToShow) }
                } else null
            )
            Spacer(modifier = Modifier.height(4.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    if (SafeClipboard.copy(context, "Copied Response", MemoryBlocks.strip(message.content))) Toast.makeText(context, L.components.messageBubble.copiedResponse, Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = L.components.messageBubble.copyMessage,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                    modifier = Modifier.size(15.dp)
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            MessageReadAloudControls(
                messageId = message.id,
                content = message.content
            )

            if (canRetry) Spacer(modifier = Modifier.width(4.dp))

            // a mistaken tap must not replace the reply: ask first
            var confirmRetry by remember { mutableStateOf(false) }
            if (canRetry) IconButton(
                onClick = { confirmRetry = true },
                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = L.components.messageBubble.regenerateResponse,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                    modifier = Modifier.size(16.dp)
                )
            }
            if (confirmRetry) {
                AlertDialog(
                    onDismissRequest = { confirmRetry = false },
                    title = { Text(L.components.messageBubble.regenerateResponse2, fontWeight = FontWeight.Bold) },
                    text = {
                        Text(
                            if (regenerateAsBranch) L.components.messageBubble.regenerateInANewBranchThe
                            else L.components.messageBubble.theSameMessageIsSentAgain,
                            fontSize = 14.sp
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmRetry = false
                            onRetry(message)
                        }) { Text(L.components.messageBubble.regenerate, color = ClaudeTerracotta, fontWeight = FontWeight.Bold) }
                    },
                    dismissButton = { TextButton(onClick = { confirmRetry = false }) { Text(L.common.cancel) } }
                )
            }

            val payloadToShow = message.rawContent ?: message.rawPayload
            if (!payloadToShow.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(
                    onClick = { onViewRawPayload?.invoke(payloadToShow) },
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DataObject,
                        contentDescription = L.components.messageBubble.viewRawRequestPayload,
                        tint = ai.antigem.theme.AppColors.accentTeal,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (onShowArtifacts != null && artifactsCount > 0) {
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(
                    onClick = onShowArtifacts,
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Layers,
                        contentDescription = L.components.a11y.viewArtifacts(artifactsCount),
                        tint = ClaudeTerracotta,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

private val WAITING_PHRASES get() = listOf(
    L.components.messageBubble.consultingAgy,
    L.components.messageBubble.cookingResponse,
    L.components.messageBubble.craftingAnswer,
    L.components.messageBubble.gatheringContext,
    L.components.messageBubble.workingOnIt,
    L.components.messageBubble.synthesizing,
    L.components.messageBubble.connectingDots,
    L.components.messageBubble.analyzingRequest,
    L.components.messageBubble.formulatingResponse
)

@Composable
fun ModelTypingIndicator(
    modelId: String,
    modifier: Modifier = Modifier
) {
    var phraseIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        phraseIndex = (0 until WAITING_PHRASES.size).random()
        while (true) {
            delay(3500L)
            phraseIndex = (phraseIndex + 1) % WAITING_PHRASES.size
        }
    }

    val phrase = WAITING_PHRASES.getOrElse(phraseIndex) { WAITING_PHRASES[0] }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = ClaudeTerracotta.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, ClaudeTerracotta.copy(alpha = 0.22f))
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            WaitingDotsText(phrase = phrase)
        }
    }
}

@Composable
private fun WaitingDotsText(phrase: String) {
    val dots by produceState(initialValue = ".") {
        var count = 1
        while (true) {
            delay(500L)
            count = (count % 3) + 1
            value = ".".repeat(count)
        }
    }

    Text(
        text = "$phrase$dots",
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = ClaudeTerracotta,
        letterSpacing = 0.2.sp,
        // the dots change every half second: TalkBack gets the phrase only
        modifier = Modifier.clearAndSetSemantics { contentDescription = phrase }
    )
}

fun formatDuration(durationMs: Long): String {
    if (durationMs <= 0) return ""
    val totalSeconds = (durationMs + 500) / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return when {
        minutes > 0 && seconds > 0 -> L.components.messageBubble.minutesMSecondsS(minutes, seconds)
        minutes > 0 -> "${minutes}m"
        durationMs < 1000 -> "${durationMs}ms"
        totalSeconds < 10 -> String.format(Locale.US, "%.1fs", durationMs / 1000f)
        else -> "${seconds}s"
    }
}

private fun formatCompactTokens(count: Int): String {
    return when {
        count >= 1_000_000 -> String.format(Locale.US, "%.1fM", count / 1_000_000f).replace(".0M", "M")
        count >= 1_000 -> String.format(Locale.US, "%.1fk", count / 1_000f).replace(".0k", "k")
        else -> count.toString()
    }
}

@Composable
fun TokenUsageTelemetryPill(
    usage: ai.antigem.domain.model.TokenUsage,
    onViewPayload: (() -> Unit)? = null
) {
    val cachePct = if (usage.promptTokens > 0 && usage.cachedTokens > 0) {
        ((usage.cachedTokens.toDouble() / (usage.promptTokens + usage.cachedTokens)) * 100).toInt().coerceIn(0, 100)
    } else 0

    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val inputColor = ai.antigem.theme.AppColors.info
    val outputColor = ai.antigem.theme.AppColors.success
    val cacheColor = ai.antigem.theme.AppColors.warning
    // tap: the reply's full usage and model (the raw payload, when there is one, opens from there)
    var showDetails by remember { mutableStateOf(false) }
    val showCost by ai.antigem.data.preferences.ReplyCostSetting.show.collectAsState()

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.45f else 0.7f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDark) 0.12f else 0.18f)),
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = L.common.details, role = Role.Button) { showDetails = true }
    ) {
        // one line, always: the model name gives way (…) before anything wraps
        Row(
            modifier = Modifier
                .padding(horizontal = 7.dp, vertical = 3.dp)
                // TalkBack: exact counts in words, not "inbox tray 12k, outbox tray 3k, high voltage…"
                .clearAndSetSemantics {
                    contentDescription = buildList {
                        add(L.components.a11y.tokenUsage(usage.promptTokens, usage.outputTokens))
                        if (usage.cachedTokens > 0) add("${L.components.tokenUsageDetails.cacheRead} ${usage.cachedTokens} ($cachePct%)")
                        if (usage.durationMs > 0) add("${L.components.tokenUsageDetails.time} ${formatDuration(usage.durationMs)}")
                        usage.model?.takeIf { it.isNotBlank() }?.let { add("${L.components.tokenUsageDetails.model} ${shortModelName(it)}") }
                        if (usage.isEstimated) add(L.components.tokenUsageDetails.tokenCountsAreEstimates)
                    }.joinToString(", ")
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "📥 ${formatCompactTokens(usage.promptTokens)}",
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = inputColor,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = "📤 ${formatCompactTokens(usage.outputTokens)}",
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = outputColor,
                maxLines = 1,
                softWrap = false
            )
            if (usage.cachedTokens > 0) {
                Text(
                    text = "⚡ ${formatCompactTokens(usage.cachedTokens)} ($cachePct%)",
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = cacheColor,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (usage.durationMs > 0) {
                Text(
                    text = "⏱️ ${formatDuration(usage.durationMs)}",
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }
            // what the reply cost, when the agent reports it (OpenCode, Claude) and Settings → Appearance turns it on
            // (off by default: the details sheet shows it either way)
            if (showCost) usage.costUsd?.takeIf { it > 0 }?.let { cost ->
                Text(
                    text = formatCost(cost),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = ai.antigem.theme.AppColors.accentTeal,
                    maxLines = 1,
                    softWrap = false
                )
            }
            usage.model?.takeIf { it.isNotBlank() }?.let { model ->
                Text(
                    text = shortModelName(model),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            if (usage.isEstimated) {
                Text(
                    text = "(est.)",
                    fontSize = 9.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
    if (showDetails) {
        TokenUsageDetailsSheet(usage, onViewPayload) { showDetails = false }
    }
}

@Composable
fun ContextSummaryCheckpointBanner(
    summaryText: String,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            // TalkBack: "Expanded" / "Collapsed"
            .semantics { stateDescription = if (expanded) L.components.a11y.expanded else L.components.a11y.collapsed }
            .clickable(
                role = Role.Button,
                onClickLabel = if (expanded) L.common.hide else L.common.show
            ) { expanded = !expanded },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, ClaudeTerracotta.copy(alpha = 0.35f))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = L.components.messageBubble.contextCompactedHistorySummarized,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ClaudeTerracotta,
                    // read without the 🧠 ("brain")
                    modifier = Modifier.weight(1f).clearAndSetSemantics {
                        contentDescription = L.components.messageBubble.contextCompactedHistorySummarized.replace("🧠", "").trim()
                    }
                )
                Text(
                    text = if (expanded) "Hide ▲" else L.components.messageBubble.showDetails,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    // read without the ▲ / ▼
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = if (expanded) L.common.hide else L.components.messageBubble.showDetails.replace("▼", "").trim()
                    }
                )
            }

            if (expanded) {
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                Spacer(modifier = Modifier.height(8.dp))
                SelectionContainer {
                    Text(
                        text = summaryText,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }
}

private fun formatUserDisplayContent(content: String): String {
    return content.trim()
}

/** Where a picture attachment is read from: its local copy, its bridge address, or its path. */
internal fun attachmentRawUri(attachment: ai.antigem.domain.model.ChatAttachment): String {
    val path = attachment.path
    return when {
        !attachment.localUri.isNullOrBlank() -> attachment.localUri
        !attachment.url.isNullOrBlank() -> ai.antigem.data.preferences.AuthPreferences.rebaseBridgeUrl(attachment.url)
        path.startsWith("data:image/") || path.startsWith("http://") || path.startsWith("https://") || path.startsWith("content://") -> path
        path.startsWith("file://") -> path
        path.isNotBlank() -> "file://$path"
        !attachment.base64.isNullOrBlank() -> "data:${attachment.mimeType ?: "image/jpeg"};base64,${attachment.base64}"
        else -> ""
    }
}

/**
 * One picture. [contentScale] Crop fills a tile; Fit shows the whole picture (with [imageModifier] sizing it).
 * [sizePx] loads it no larger than that (thumbnails). [onFailed] says when it cannot be shown (gone, not readable),
 * never while it is still being fetched. [onImageClick] null: not tappable itself (a parent takes the tap).
 */
@Composable
internal fun UserMessageImageItem(
    attachment: ai.antigem.domain.model.ChatAttachment,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    imageModifier: Modifier = Modifier.fillMaxSize(),
    sizePx: Int? = null,
    onFailed: (() -> Unit)? = null,
    onImageClick: ((String) -> Unit)?
) {
    val context = LocalContext.current
    val rawUri = remember(attachment) { attachmentRawUri(attachment).let { if (it.startsWith("data:") && !attachment.base64.isNullOrBlank()) "" else it } }
    val memKey = remember(rawUri) { HubMediaResolver.normalizeKey(rawUri) }
    var resolvedUri by remember(rawUri) {
        mutableStateOf(if (rawUri.isNotBlank()) HubMediaResolver.getResolvedUriSync(context, rawUri) else "")
    }
    // only when the caller wants to hear of a failure (a user's own pictures keep nothing extra)
    val load = if (onFailed != null) remember(rawUri) { ImageLoadState() } else null

    LaunchedEffect(rawUri) {
        if (rawUri.isNotBlank() && !HubMediaResolver.isLocalOrCached(context, rawUri)) {
            val res = HubMediaResolver.resolveMediaUri(context, rawUri)
            if (res.isNotBlank()) {
                resolvedUri = res
            }
        }
        load?.fetching?.value = false
    }

    // a bridge file needs the authenticated fetch above; Coil alone would be refused
    val finalUri = resolvedUri.ifBlank { if (HubMediaResolver.isBridgeFileUrl(rawUri)) "" else rawUri }
    val coilData: Any? = remember(finalUri, attachment.base64, memKey) {
        val cachedFile = HubMediaResolver.cachedFile(memKey)
        when {
            cachedFile != null -> cachedFile
            finalUri.startsWith("data:image/") -> {
                try {
                    val b64 = finalUri.substringAfter("base64,")
                    android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                } catch (e: Exception) {
                    finalUri
                }
            }
            !attachment.base64.isNullOrBlank() -> {
                try {
                    android.util.Base64.decode(attachment.base64, android.util.Base64.DEFAULT)
                } catch (e: Exception) {
                    finalUri
                }
            }
            finalUri.isNotBlank() -> finalUri
            else -> null
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .then(if (onImageClick == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = L.components.a11y.viewImage) {
                when {
                    finalUri.isNotBlank() -> onImageClick(finalUri)
                    // image kept only as data (e.g. a reopened Claude chat)
                    !attachment.base64.isNullOrBlank() -> onImageClick("data:${attachment.mimeType ?: "image/jpeg"};base64,${attachment.base64}")
                }
            })
    ) {
        if (coilData != null) {
            AsyncImage(
                model = coil.request.ImageRequest.Builder(context)
                    .data(coilData)
                    .memoryCacheKey(memKey.ifBlank { null }?.let { k -> sizePx?.let { "$k@$it" } ?: k })
                    .apply { sizePx?.let { size(it) } }
                    .crossfade(false)
                    .listener(
                        onSuccess = { _, _ -> android.util.Log.d("ANTI_MEDIA", "AsyncImage: Loaded successfully for ${attachment.name}") },
                        onError = { _, res ->
                            android.util.Log.e("ANTI_MEDIA", "AsyncImage: Failed for ${attachment.name}: ${res.throwable.message}")
                            load?.failedOn?.value = coilData
                        }
                    )
                    .build(),
                contentDescription = attachment.name,
                contentScale = contentScale,
                modifier = imageModifier
            )
        }
    }
    if (load != null && onFailed != null) ImageFailureWatch(load, coilData, onFailed)
}

/** A picture's fetch for [ImageFailureWatch]: still running (nothing has failed yet), and the data Coil could not draw. */
private class ImageLoadState {
    val fetching = mutableStateOf(true)
    val failedOn = mutableStateOf<Any?>(null)
}

/**
 * Tells [onFailed] that a picture cannot be shown, once that is sure: its fetch is over (so nothing is cancelled when
 * the caller swaps the picture out) and there is nothing to draw, or Coil could not draw [data]. An error on a path
 * still being fetched does not count: the fetch may replace it. Its own scope: the picture is not composed again when
 * the fetch ends.
 */
@Composable
private fun ImageFailureWatch(load: ImageLoadState, data: Any?, onFailed: () -> Unit) {
    if (!load.fetching.value && (data == null || load.failedOn.value == data)) {
        LaunchedEffect(Unit) { onFailed() }
    }
}

/** Pictures as a grid (one large, two side by side, more in rows of two). */
@Composable
private fun UserMessageImagesGrid(
    attachments: List<ai.antigem.domain.model.ChatAttachment>,
    onImageClick: (String) -> Unit
) {
    if (attachments.isEmpty()) return

    if (attachments.size == 1) {
        UserMessageImageItem(
            attachment = attachments.first(),
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp),
            onImageClick = onImageClick
        )
    } else if (attachments.size == 2) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (att in attachments) {
                UserMessageImageItem(
                    attachment = att,
                    modifier = Modifier
                        .weight(1f)
                        .height(130.dp),
                    onImageClick = onImageClick
                )
            }
        }
    } else {
        // 3 or more images: chunked in rows of 2
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val chunks = attachments.chunked(2)
            for (row in chunks) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    for (att in row) {
                        UserMessageImageItem(
                            attachment = att,
                            modifier = Modifier
                                .weight(1f)
                                .height(110.dp),
                            onImageClick = onImageClick
                        )
                    }
                    if (row.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun UserMessageDocumentItem(
    attachment: ai.antigem.domain.model.ChatAttachment
) {
    val context = LocalContext.current
    val fileLinkHandler = LocalFileLinkHandler.current
    val scope = rememberCoroutineScope()

    val isText = remember(attachment) {
        val mime = attachment.mimeType?.lowercase() ?: ""
        val ext = (attachment.name.ifBlank { attachment.path }).substringAfterLast('.', "").lowercase()
        mime.startsWith("text/") || mime.contains("json") || mime.contains("javascript") ||
                mime.contains("xml") || mime.contains("yaml") || mime.contains("toml") ||
                mime.contains("markdown") || ext in listOf(
            "txt", "md", "markdown", "kt", "kts", "java", "py", "js", "ts", "jsx", "tsx",
            "html", "css", "json", "xml", "yaml", "yml", "toml", "sh", "bash", "c", "cpp",
            "h", "hpp", "rs", "go", "sql", "gradle", "properties", "conf", "ini", "log", "env"
        )
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.background.copy(alpha = 0.55f),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClickLabel = L.components.messageBubble.openName(attachment.name)) {
                if (attachment.reference && attachment.path.isNotBlank()) {
                    // a file on the agent's machine (sent by path): opened like any file link (encoded, the handler decodes)
                    fileLinkHandler.onOpenFile(java.net.URLEncoder.encode(attachment.path, "UTF-8"))
                    return@clickable
                }
                val bridgeUrl = attachment.url?.takeIf { HubMediaResolver.isBridgeFileUrl(it) }
                if (bridgeUrl != null && attachment.localUri.isNullOrBlank()) {
                    // saved on the bridge (Claude chat): fetch it, then open like a local file
                    scope.launch {
                        val file = HubMediaResolver.downloadBridgeFile(context, bridgeUrl, attachment.name)
                        if (file == null) {
                            Toast.makeText(context, L.components.messageBubble.nameIsNoLongerAvailable(attachment.name), Toast.LENGTH_SHORT).show()
                        } else if (isText) {
                            fileLinkHandler.onOpenFile(file.absolutePath)
                        } else {
                            try {
                                val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, attachment.mimeType ?: "*/*")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, L.components.messageBubble.openName(attachment.name)))
                            } catch (e: Exception) {
                                Toast.makeText(context, L.components.messageBubble.cannotOpenMessage(e.message), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    return@clickable
                }
                if (isText) {
                    val targetPath = when {
                        attachment.path.isNotBlank() -> attachment.path
                        !attachment.localUri.isNullOrBlank() -> attachment.localUri
                        else -> attachment.name
                    }
                    fileLinkHandler.onOpenFile(targetPath)
                } else {
                    try {
                        val uri = when {
                            !attachment.localUri.isNullOrBlank() -> Uri.parse(attachment.localUri)
                            attachment.path.isNotBlank() && File(attachment.path).exists() -> {
                                val file = File(attachment.path)
                                androidx.core.content.FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                            }
                            else -> null
                        }
                        if (uri != null) {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, attachment.mimeType ?: "*/*")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(intent, L.components.messageBubble.openName(attachment.name)))
                        } else {
                            Toast.makeText(context, attachment.name, Toast.LENGTH_SHORT).show()
                        }
                    } catch (e: Exception) {
                        Toast.makeText(context, L.components.messageBubble.cannotOpenMessage(e.message), Toast.LENGTH_SHORT).show()
                    }
                }
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.InsertDriveFile,
                contentDescription = null,
                tint = ClaudeTerracotta,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = attachment.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (attachment.size > 0L) {
                    val sizeKb = attachment.size / 1024.0
                    val sizeStr = if (sizeKb >= 1024) String.format("%.1f MB", sizeKb / 1024.0) else String.format("%.0f KB", sizeKb)
                    Text(
                        text = sizeStr,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
            }
        }
    }
}


/**
 * A cost as money: "$0.22", "$0.0055"; a tiny one keeps its first two digits however small it is ("$0.000032",
 * "$0.00000041") instead of "$0.0000".
 */
/** How many `<antigem-expansion` blocks (context AntiGem added) a sent prompt has. */
internal fun countContextBlocks(sent: String): Int {
    val tag = "<antigem-expansion"
    var n = 0
    var at = sent.indexOf(tag)
    while (at >= 0) {
        val next = sent.getOrNull(at + tag.length)
        // the whole tag name, not a longer one ("<antigem-expansions")
        if (next == null || !(next.isLetterOrDigit() || next == '_')) n++
        at = sent.indexOf(tag, at + tag.length)
    }
    return n
}

internal fun formatCost(cost: Double): String {
    val decimals = when {
        !(cost > 0) || cost >= 0.01 -> 2
        cost >= 0.0001 -> 4
        else -> (kotlin.math.ceil(-kotlin.math.log10(cost)).toInt() + 1).coerceIn(6, 12)
    }
    return "$" + String.format(java.util.Locale.US, "%.${decimals}f", cost)
}

/**
 * A cost with all its digits, for the details sheet: "$0.010135" where the footer says "$0.01". Six decimals (more for
 * a tiny one), the zeros at the end taken off down to two.
 */
internal fun formatCostFull(cost: Double): String {
    if (!(cost > 0)) return "$0.00"
    val decimals = (kotlin.math.ceil(-kotlin.math.log10(cost)).toInt() + 1).coerceIn(6, 12)
    val text = String.format(java.util.Locale.US, "%.${decimals}f", cost).trimEnd('0')
    val shown = text.length - text.indexOf('.') - 1
    return "$" + text + "0".repeat((2 - shown).coerceAtLeast(0))
}
