package ai.antigem.ui.agents

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.i18n.L
import ai.antigem.theme.GeminiBlue
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * Settings → Antigravity → Account & CLI: selects the CheckpointConfig / auto-compaction policy
 * sent in CascadeConfig on Antigravity prompts (server default, 1M context, or manual /compact only).
 */
@Composable
fun AgyCompactionCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember(context) { AuthPreferences(context.applicationContext) }
    val mode by prefs.agyCompactionMode.collectAsState(initial = AuthPreferences.COMPACTION_DEFAULT)
    val scope = rememberCoroutineScope()
    val subtleColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)

    val options = listOf(
        Triple(
            AuthPreferences.COMPACTION_DEFAULT,
            L.agents.agyCompactionCard.defaultServer,
            L.agents.agyCompactionCard.followTheModelsBuiltInLimit
        ),
        Triple(
            AuthPreferences.COMPACTION_1M,
            L.agents.agyCompactionCard.n1mContext,
            L.agents.agyCompactionCard.requestAutoCompactionNear1000
        ),
        Triple(
            AuthPreferences.COMPACTION_MANUAL,
            L.agents.agyCompactionCard.manualOnlyCompact,
            L.agents.agyCompactionCard.disableAutomaticCheckpointsUseCompact
        )
    )

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.searchableSetting(
                    SettingsSection.AGY_CLI,
                    L.agents.agyCompactionCard.autoCompaction,
                    hint = L.agents.agyCompactionCard.controlsWhenAntigravityCompactsLongChats,
                    keywords = "compact 512k 1m context window checkpoint manual 自动压缩 压缩 上下文"
                )
            ) {
                Icon(Icons.Outlined.Compress, null, tint = GeminiBlue, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    L.agents.agyCompactionCard.autoCompaction,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                L.agents.agyCompactionCard.controlsWhenAntigravityCompactsLongChats,
                fontSize = 12.5.sp,
                color = subtleColor
            )
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((value, title, desc) in options) {
                    val selected = mode == value
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) GeminiBlue.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                        border = BorderStroke(
                            1.dp,
                            if (selected) GeminiBlue.copy(alpha = 0.45f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.RadioButton) {
                                scope.launch { prefs.setAgyCompactionMode(value) }
                            }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = GeminiBlue)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = title,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = desc,
                                    fontSize = 11.5.sp,
                                    color = subtleColor
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
