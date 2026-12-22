package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRose
import com.example.vm.ReadinessItem
import com.example.vm.ReadinessStatus

@Composable
fun WindowsReadinessChecklistCard(
    items: List<ReadinessItem>,
    onQuickAction: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val passCount = items.count { it.status == ReadinessStatus.PASS }
    val warnCount = items.count { it.status == ReadinessStatus.WARN }
    val blockedCount = items.count { it.status == ReadinessStatus.BLOCKED }
    val total = items.size.coerceAtLeast(1)
    val guestOutputReady = items.any { it.id == "guest_output" && it.status == ReadinessStatus.PASS }

    val headerAccent = when {
        blockedCount > 0 -> StatusRose
        warnCount > 0 -> StatusAmber
        else -> StatusEmerald
    }

    MicaCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("readiness_checklist_card"),
        highlighted = blockedCount == 0 && guestOutputReady
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = headerAccent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Windows 11 Readiness Checklist",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                )
            }
            StatusPill(
                label = if (blockedCount > 0) "$passCount/$total READY • $blockedCount BLOCKED" else "$passCount/$total READY",
                accent = headerAccent
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (guestOutputReady) {
                "Verified real guest output detected from QEMU."
            } else {
                "No boot is reported as successful until real UEFI/Windows serial output or VNC frames are received."
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))

        items.forEachIndexed { index, item ->
            val (icon, color) = when (item.status) {
                ReadinessStatus.PASS -> Icons.Rounded.CheckCircle to StatusEmerald
                ReadinessStatus.WARN -> Icons.Rounded.WarningAmber to StatusAmber
                ReadinessStatus.BLOCKED -> Icons.Rounded.ErrorOutline to StatusRose
            }

            val actionLabel = when {
                item.id == "ram" && item.status != ReadinessStatus.PASS -> "Set 1024 MB"
                item.id == "iso" && item.status == ReadinessStatus.BLOCKED ->
                    if (item.detail.contains("SAF only", ignoreCase = true)) "Stage ISO" else "Attach ISO"
                (item.id == "uefi" || item.id == "efivars") && item.status != ReadinessStatus.PASS -> "Verify UEFI"
                else -> null
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp)
                    .testTag("readiness_item_${item.id}")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = item.status.label,
                        tint = color,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = item.status.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = color
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (item.actionHint != null && item.status != ReadinessStatus.PASS && actionLabel == null) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "Fix: ${item.actionHint}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }
                }
                if (actionLabel != null) {
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 24.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.25f)),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = item.actionHint ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                        OutlinedButton(
                            onClick = { onQuickAction(item.id) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("readiness_action_${item.id}")
                        ) {
                            Text(actionLabel, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            if (index < items.lastIndex) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )
            }
        }
    }
}
