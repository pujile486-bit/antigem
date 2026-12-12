package ai.antigem.ui.chat

import ai.antigem.data.agent.agy.BranchTreeOverview
import ai.antigem.data.agent.agy.BranchTreeRow
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.theme.AppColors
import ai.antigem.theme.ClaudeTerracotta
import ai.antigem.ui.claude.ClaudePickerSheet
import ai.antigem.ui.components.AgyAccent
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Full visual branch tree bottom sheet for an Antigravity conversation: lists every branch in
 * pre-order tree layout with turn badge, prompt preview, active highlight, one-tap jump, and
 * single-branch delete.
 */
@Composable
fun AgyBranchTreeSheet(
    overview: BranchTreeOverview,
    onSelectBranch: (String) -> Unit,
    onDeleteBranch: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }

    confirmDeleteId?.let { delId ->
        AlertDialog(
            onDismissRequest = { confirmDeleteId = null },
            title = { Text(L.chat.agyBranchTree.deleteThisBranch, fontWeight = FontWeight.Bold) },
            text = { Text(L.chat.agyBranchTree.onlyThisBranchWillBeDeleted, fontSize = 14.sp) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteId = null
                        onDeleteBranch(delId)
                    }
                ) {
                    Text(L.common.delete, color = AppColors.danger, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteId = null }) {
                    Text(L.common.cancel)
                }
            }
        )
    }

    ClaudePickerSheet(
        title = L.chat.agyBranchTree.branchTree,
        detail = L.chat.agyBranchTree.tapAnyBranchToJumpTo,
        onDismiss = onDismiss,
        agent = AgentKind.AGY
    ) {
        overview.rows.forEach { row ->
            BranchTreeRowCard(
                row = row,
                onClick = {
                    onSelectBranch(row.cascadeId)
                    onDismiss()
                },
                onDelete = if (row.canDelete) ({ confirmDeleteId = row.cascadeId }) else null
            )
        }
    }
}

@Composable
private fun BranchTreeRowCard(
    row: BranchTreeRow,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val indentDp = (row.depth.coerceAtMost(4) * 14).dp
    val timeLabel = remember(row.createdAt) { formatBranchTime(row.createdAt) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(start = indentDp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (row.depth > 0) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(
                        if (row.isOnActivePath) ClaudeTerracotta.copy(alpha = 0.65f)
                        else onSurface.copy(alpha = 0.16f)
                    )
            )
            Spacer(Modifier.width(8.dp))
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = when {
                row.isActive -> ClaudeTerracotta.copy(alpha = 0.13f)
                row.isOnActivePath -> AgyAccent.copy(alpha = 0.06f)
                else -> onSurface.copy(alpha = 0.045f)
            },
            border = BorderStroke(
                width = if (row.isActive) 1.2.dp else 1.dp,
                color = when {
                    row.isActive -> ClaudeTerracotta.copy(alpha = 0.55f)
                    row.isOnActivePath -> AgyAccent.copy(alpha = 0.25f)
                    else -> onSurface.copy(alpha = 0.08f)
                }
            ),
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onClick)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val turnText = if (row.forkTurnIndex < 0) {
                            L.chat.agyBranchTree.original
                        } else {
                            L.chat.agyBranchTree.turnTurn(row.forkTurnIndex + 1)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (row.forkTurnIndex < 0) AgyAccent.copy(alpha = 0.16f)
                                    else onSurface.copy(alpha = 0.09f)
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = turnText,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (row.forkTurnIndex < 0) AgyAccent else onSurface.copy(alpha = 0.78f)
                            )
                        }

                        if (row.isActive) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(ClaudeTerracotta)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = L.chat.agyBranchTree.current,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }

                        if (timeLabel.isNotBlank()) {
                            Text(
                                text = timeLabel,
                                fontSize = 10.5.sp,
                                color = onSurface.copy(alpha = 0.45f)
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = row.previewText.ifBlank { L.chat.agyBranchTree.noMessagePreview },
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = if (row.isActive) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (row.previewText.isBlank()) onSurface.copy(alpha = 0.45f) else onSurface.copy(alpha = 0.9f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (onDelete != null) {
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = L.chat.agyBranchTree.deleteBranch,
                            tint = onSurface.copy(alpha = 0.45f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun formatBranchTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val now = Calendar.getInstance()
    val cal = Calendar.getInstance().apply { timeInMillis = epochMs }
    val sameDay = now.get(Calendar.YEAR) == cal.get(Calendar.YEAR) &&
        now.get(Calendar.DAY_OF_YEAR) == cal.get(Calendar.DAY_OF_YEAR)
    val fmt = SimpleDateFormat(if (sameDay) "HH:mm" else "MM-dd HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}
