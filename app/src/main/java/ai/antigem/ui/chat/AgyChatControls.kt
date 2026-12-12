package ai.antigem.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.i18n.L
import ai.antigem.theme.AppColors
import ai.antigem.theme.ClaudeTerracotta
import ai.antigem.theme.QuotaGreen
import androidx.compose.ui.platform.LocalContext
import ai.antigem.ui.claude.ClaudePickerSheet
import ai.antigem.ui.claude.ControlChip
import ai.antigem.ui.claude.PickerOption
import ai.antigem.ui.claude.UsageBar
import ai.antigem.ui.claude.usageColor
import ai.antigem.ui.components.AgyAccent
import exa.language_server_pb.ContextWindowUsage

/** Antigravity's command permission presets, as Settings → Commands & Permissions sets them. */
private enum class AgyPreset { DEFAULT, FULL_MACHINE, TURBO, CUSTOM }

private fun presetOf(s: AgyHubClient.GlobalUserSettings): AgyPreset {
    val exec = s.autoExecutionPolicy
    val files = s.nonWorkspaceFileAccessPolicy
    return when {
        exec.contains("OFF", ignoreCase = true) && files.contains("ASK", ignoreCase = true) -> AgyPreset.DEFAULT
        exec.contains("OFF", ignoreCase = true) && files.contains("ALLOW", ignoreCase = true) -> AgyPreset.FULL_MACHINE
        exec.contains("EAGER", ignoreCase = true) && files.contains("ALLOW", ignoreCase = true) -> AgyPreset.TURBO
        else -> AgyPreset.CUSTOM
    }
}

private fun presetLabel(p: AgyPreset): String = when (p) {
    AgyPreset.DEFAULT -> L.common.default
    AgyPreset.FULL_MACHINE -> L.chat.agyChatControls.fullMachine
    AgyPreset.TURBO -> L.chat.agyChatControls.turbo
    AgyPreset.CUSTOM -> L.settings.dialog.custom
}

private fun presetDescription(p: AgyPreset): String = when (p) {
    AgyPreset.DEFAULT -> L.settings.dialog.terminalCommandsRequireConfirmationFiles
    AgyPreset.FULL_MACHINE -> L.settings.dialog.terminalCommandsRequireConfirmationFull
    AgyPreset.TURBO -> L.settings.dialog.fullAutoRunTerminalCommandsExecute
    AgyPreset.CUSTOM -> L.settings.dialog.configureTerminalCommandExecutionAnd
}

private fun presetIcon(p: AgyPreset): ImageVector = when (p) {
    AgyPreset.DEFAULT -> Icons.Outlined.Shield
    AgyPreset.FULL_MACHINE -> Icons.Outlined.FolderOpen
    AgyPreset.TURBO -> Icons.Outlined.Bolt
    AgyPreset.CUSTOM -> Icons.Outlined.Tune
}

// the colours of the presets' badges in Settings
private fun presetColor(p: AgyPreset): Color = when (p) {
    AgyPreset.DEFAULT -> AppColors.accentTeal
    AgyPreset.FULL_MACHINE -> AppColors.warning
    AgyPreset.TURBO -> QuotaGreen
    AgyPreset.CUSTOM -> AppColors.accentAlt
}

/** (auto-execution policy, file access policy) of a preset, the values Settings writes. */
private fun presetValues(p: AgyPreset): Pair<String, String>? = when (p) {
    AgyPreset.DEFAULT -> "CASCADE_COMMANDS_AUTO_EXECUTION_OFF" to "AGENT_SETTING_POLICY_ASK"
    AgyPreset.FULL_MACHINE -> "CASCADE_COMMANDS_AUTO_EXECUTION_OFF" to "AGENT_SETTING_POLICY_ALLOW"
    AgyPreset.TURBO -> "CASCADE_COMMANDS_AUTO_EXECUTION_EAGER" to "AGENT_SETTING_POLICY_ALLOW"
    AgyPreset.CUSTOM -> null
}

// thinking levels low to high; one the app doesn't know goes last
private fun levelRank(m: AiModel): Int = when (m.levelKey.lowercase()) {
    "minimal" -> 0
    "low" -> 1
    "medium", "med" -> 2
    "high" -> 3
    "xhigh" -> 4
    "max" -> 5
    else -> 6
}

private fun tokens(n: Int): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0)
    n >= 1000 -> "${n / 1000}k"
    else -> n.toString()
}

/**
 * Antigravity chat controls above the input, like Claude Code's strip: the command permission preset, the model's
 * thinking level and the context window. Each chip shows what the hub reported, and one it has not reported yet is
 * left out: the preset once the hub's settings are read, the level only for a model the hub groups by level (Gemini 4
 * Hydrogen: Low … Extra High), the context once the chat has a reading.
 *
 * [isCloud]: a cloud chat runs in Google's cloud, where the hub's command presets don't apply (no preset chip).
 * [hubOnline]: the hub answers; the presets are read once it does.
 * [onCompact]: sends `/compact` (null when the hub has no such command or the chat is busy).
 */
@Composable
fun AgyControlsStrip(
    viewModel: ChatViewModel,
    isCloud: Boolean,
    hubOnline: Boolean,
    onOpenPermissionSettings: () -> Unit,
    onCompact: (() -> Unit)?,
    onOpenBranchTree: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val appContext = LocalContext.current.applicationContext
    val authPrefs = remember(appContext) { AuthPreferences(appContext) }
    val compactionMode by authPrefs.agyCompactionMode.collectAsState(initial = AuthPreferences.COMPACTION_DEFAULT)
    val branchOverview by viewModel.agyBranchTreeOverview.collectAsState()
    val security by viewModel.globalSecuritySettings.collectAsState()
    val projects by viewModel.projectsList.collectAsState()
    val models by viewModel.enabledModels.collectAsState()
    val selectedId by viewModel.selectedModelId.collectAsState()
    val context by viewModel.agyBackend.contextUsage.collectAsState()
    // the presets are the hub's settings: read here once the hub answers (the Settings page reads them again when it
    // opens). A hub that just started can miss the first read, so it is tried a few times.
    LaunchedEffect(hubOnline) {
        if (!hubOnline) return@LaunchedEffect
        repeat(3) {
            if (viewModel.globalSecuritySettings.value != null) return@LaunchedEffect
            viewModel.loadSecurityAndProjectSettings()
            kotlinx.coroutines.delay(10_000)
        }
    }
    var presetSheet by remember { mutableStateOf(false) }
    var levelSheet by remember { mutableStateOf(false) }
    var contextDialog by remember { mutableStateOf(false) }
    var browserDialog by remember { mutableStateOf(false) }

    val model = models.firstOrNull { it.id == selectedId }
    val levels = remember(models, model?.groupKey) {
        model?.groupKey?.takeIf { it.isNotBlank() }?.let { g -> models.filter { it.groupKey == g }.sortedBy(::levelRank) }.orEmpty()
    }
    val preset = if (isCloud) null else security?.let(::presetOf)
    val usage = context?.usage?.takeIf { it.max_context_tokens > 0 }
    // When a custom compaction mode is active, prefer what the hub itself actually reports so we don't hide
    // whether the daemon accepted or ignored the override behind the static model metadata limit.
    val modelLimit = model?.contextLimit ?: 0
    val hubLimit = usage?.max_context_tokens ?: 0
    val maxTokens = if (compactionMode != AuthPreferences.COMPACTION_DEFAULT && hubLimit > 0) {
        hubLimit
    } else {
        modelLimit.takeIf { it > 0 } ?: hubLimit
    }
    // an agy older than AntiGem needs: asks to update it (Settings → Account & CLI), before the strip may leave early
    ai.antigem.ui.agents.AgyUpdateDialog(hubOnline) { viewModel.requestSettingsSection("AGY_CLI") }
    // Browser chip: agy's own web page for local chats (a cloud chat runs in Google's cloud)
    val browserChip = !isCloud
    val hasBranches = (branchOverview?.rows?.size ?: 0) > 1
    if (preset == null && (model == null || levels.size < 2) && usage == null && !browserChip && !hasBranches && !PromptNav.available) return

    Row(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        preset?.let { p ->
            ControlChip(
                text = presetLabel(p),
                icon = presetIcon(p),
                color = presetColor(p),
                highlighted = p != AgyPreset.DEFAULT,
                onClick = { presetSheet = true }
            )
        }
        if (model != null && levels.size > 1) {
            ControlChip(
                text = L.chat.agyChatControls.thinkingLevel(model.tier?.ifBlank { null } ?: model.levelKey),
                icon = Icons.Outlined.Psychology,
                color = AgyAccent,
                highlighted = true,
                onClick = { levelSheet = true }
            )
        }
        usage?.let { u ->
            val fraction = u.estimated_tokens_used.toDouble() / maxTokens
            ControlChip(
                text = L.chat.agyChatControls.contextPercent((fraction * 100).toInt()),
                icon = Icons.Outlined.DataUsage,
                color = usageColor(fraction),
                onClick = { contextDialog = true }
            )
        }
        if (hasBranches) {
            ControlChip(
                text = L.chat.agyChatControls.countBranches(branchOverview?.rows?.size ?: 0),
                icon = Icons.AutoMirrored.Filled.CallSplit,
                color = ClaudeTerracotta,
                highlighted = true,
                onClick = { onOpenBranchTree?.invoke() ?: viewModel.openBranchTree() }
            )
        }
        if (browserChip) {
            ControlChip(
                text = L.chat.agyChatControls.browser,
                icon = Icons.Outlined.Language,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                onClick = { browserDialog = true }
            )
        }
        PromptsChip()
    }

    if (presetSheet) {
        val current = preset ?: AgyPreset.DEFAULT
        ClaudePickerSheet(L.settings.dialog.commandsPermissions, L.chat.agyChatControls.commandsAndFilesOutsideTheProject, { presetSheet = false }, agent = AgentKind.AGY) {
            listOf(AgyPreset.DEFAULT, AgyPreset.FULL_MACHINE, AgyPreset.TURBO, AgyPreset.CUSTOM).forEach { p ->
                PickerOption(
                    title = presetLabel(p),
                    description = presetDescription(p),
                    color = presetColor(p),
                    selected = p == current,
                    icon = presetIcon(p),
                    onClick = {
                        presetSheet = false
                        val values = presetValues(p)
                        if (values != null) viewModel.updateGlobalSecurityPreset(values.first, values.second) else onOpenPermissionSettings()
                    }
                )
            }
            // the presets are the hub's own settings: every Antigravity chat follows them, a project with its own wins
            val note = if (projects.any { !it.isInheritingGlobal }) L.chat.agyChatControls.forEveryAntigravityChatProjectsWith else L.chat.agyChatControls.forEveryAntigravityChat
            Row(Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text(note, fontSize = 11.5.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
        }
    }

    if (levelSheet && model != null) {
        ClaudePickerSheet(L.common.thinking, L.chat.agyChatControls.howLongBasenameThinks(model.baseName.ifBlank { model.displayName }), { levelSheet = false }, agent = AgentKind.AGY) {
            levels.forEachIndexed { index, m ->
                PickerOption(
                    title = m.tier?.ifBlank { null } ?: m.levelKey,
                    description = m.description.ifBlank { m.displayName },
                    color = AgyAccent,
                    selected = m.id == selectedId,
                    leading = { LevelBars(index + 1, levels.size, AgyAccent) },
                    onClick = {
                        levelSheet = false
                        viewModel.selectModel(m.id)
                    }
                )
            }
        }
    }

    if (contextDialog) AgyContextDialog(usage, maxTokens, onCompact) { contextDialog = false }

    if (browserDialog) {
        // a chat the hub knows (one with messages) opens at /c/<id>; a new one at the web page's home
        val cascadeId = viewModel.currentConversation.value?.id?.takeIf { viewModel.messages.value.isNotEmpty() }
        AgyBrowserDialog(cascadeId) { browserDialog = false }
    }
}

/** Signal-style meter: [filled] of [total] bars (decoration: the option's title names the level). */
@Composable
private fun LevelBars(filled: Int, total: Int, color: Color) {
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (i in 1..total) {
            Box(
                Modifier.width(3.dp).height((5 + i * 13 / total).dp).clip(RoundedCornerShape(1.dp))
                    .background(if (i <= filled) color else color.copy(alpha = 0.22f))
            )
        }
    }
}

/**
 * The Antigravity chat's context window (`/context`, the context chip): tokens used of the model's window and what
 * fills it, as the hub last reported. [modelLimit]: the chosen model's window when known (0: the hub's), so a model
 * switch shows its window before its first reply. [onCompact]: a button that sends `/compact`, after a confirmation
 * (an accidental tap would summarize the chat).
 */
@Composable
fun AgyContextDialog(usage: ContextWindowUsage?, modelLimit: Int, onCompact: (() -> Unit)?, onDismiss: () -> Unit) {
    val appContext = LocalContext.current.applicationContext
    val authPrefs = remember(appContext) { AuthPreferences(appContext) }
    val compactionMode by authPrefs.agyCompactionMode.collectAsState(initial = AuthPreferences.COMPACTION_DEFAULT)
    var confirmCompact by remember { mutableStateOf(false) }
    if (confirmCompact && onCompact != null) {
        AlertDialog(
            onDismissRequest = { confirmCompact = false },
            title = { Text(L.chat.agyChatControls.compactThisChat, fontWeight = FontWeight.Bold) },
            text = { Text(L.chat.agyChatControls.antigravitySummarizesTheConversationSo, fontSize = 13.sp) },
            confirmButton = { TextButton(onClick = { onDismiss(); onCompact() }) { Text(L.chat.agyChatControls.compact) } },
            dismissButton = { TextButton(onClick = { confirmCompact = false }) { Text(L.common.cancel) } }
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.claude.chatControls.contextWindow, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (usage == null || usage.max_context_tokens <= 0) {
                    Text(L.claude.chatControls.contextUsageShowsOnceThisChat, fontSize = 13.sp)
                } else {
                    val hubLimit = usage.max_context_tokens
                    val max = if (compactionMode != AuthPreferences.COMPACTION_DEFAULT && hubLimit > 0) {
                        hubLimit
                    } else {
                        modelLimit.takeIf { it > 0 } ?: hubLimit
                    }
                    val fraction = usage.estimated_tokens_used.toDouble() / max
                    Text(
                        L.claude.chatControls.compacttokensOfCompacttokens2TokensUsed(tokens(usage.estimated_tokens_used), tokens(max), (fraction * 100).toInt()),
                        fontSize = 13.sp
                    )
                    UsageBar(L.claude.chatControls.used, fraction, null)
                    if (compactionMode != AuthPreferences.COMPACTION_DEFAULT) {
                        val modeLabel = when (compactionMode) {
                            AuthPreferences.COMPACTION_1M -> L.chat.agyChatControls.n1mContext
                            AuthPreferences.COMPACTION_MANUAL -> L.chat.agyChatControls.manualOnly
                            else -> L.chat.agyChatControls.serverDefault
                        }
                        Text(
                            L.chat.agyChatControls.compactionSettingModeDaemonLimitLimit(modeLabel, tokens(hubLimit)),
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        )
                    }
                    if (usage.estimated_after_compaction) {
                        Text(
                            L.chat.agyChatControls.estimatedAfterTheLastCompactionExact,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    usage.token_groups.filter { it.num_tokens > 0 }.sortedByDescending { it.num_tokens }.forEach { g ->
                        TokenRow(g.name, g.num_tokens, nested = false)
                        g.children.filter { it.num_tokens > 0 }.sortedByDescending { it.num_tokens }.forEach { c ->
                            TokenRow(c.name, c.num_tokens, nested = true)
                        }
                    }
                    if (onCompact != null) {
                        Text(
                            L.claude.chatControls.sendCompactToSummarizeTheConversation,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (onCompact != null && usage != null) {
                TextButton(onClick = { confirmCompact = true }) { Text(L.chat.agyChatControls.compactNow) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.close) } }
    )
}

/** One part of the context and its tokens; TalkBack reads the row as one item. */
@Composable
private fun TokenRow(name: String, count: Int, nested: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(start = if (nested) 12.dp else 0.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(name, fontSize = if (nested) 12.sp else 12.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (nested) 0.75f else 1f))
        Text(tokens(count), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
    }
}
