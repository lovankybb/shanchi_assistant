package com.shanchi.assistant.ui.permissions

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import com.shanchi.assistant.core.permissions.PermissionStatus
import com.shanchi.assistant.ui.theme.ShanchiColors

@Composable
fun PermissionsChecklistCard(
    status: PermissionStatus,
    onRequestAudio: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenWriteSettings: () -> Unit,
    onOpenAppDetails: () -> Unit,
    modifier: Modifier = Modifier,
    alwaysExpanded: Boolean = false
) {
    val allCoreGranted = status.recordAudio && status.overlay && status.accessibility && status.notifications
    var expanded by remember(allCoreGranted, alwaysExpanded) {
        mutableStateOf(alwaysExpanded || !allCoreGranted)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = ShanchiColors.Surface,
        border = BorderStroke(1.dp, ShanchiColors.BorderSoft)
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .let { base ->
                        if (alwaysExpanded) base else base.clickable { expanded = !expanded }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (allCoreGranted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (allCoreGranted) ShanchiColors.SkyBlue else ShanchiColors.WarningText,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (allCoreGranted) "Quyền hệ thống • Đã sẵn sàng" else "Quyền hệ thống cần cấp",
                        style = MaterialTheme.typography.titleMedium,
                        color = ShanchiColors.TextPrimary
                    )
                }
                if (!alwaysExpanded) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = ShanchiColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    PermissionRow("Micro (Giọng nói)", status.recordAudio, onRequestAudio)
                    PermissionRow("Bong bóng nổi (Overlay)", status.overlay, onOpenOverlay)
                    PermissionRow("Trợ năng (Back / Home / Mở app khi chạy nền)", status.accessibility, onOpenAccessibility)
                    PermissionRow("Thông báo nền", status.notifications, onRequestNotifications)
                    PermissionRow("Chỉnh độ sáng (tùy chọn)", status.writeSettings, onOpenWriteSettings)

                    if (status.isXiaomiDevice && (!status.accessibility || !status.overlay)) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "HyperOS / MIUI: vào Thông tin ứng dụng → Cho phép cài đặt bị hạn chế & bật cửa sổ pop-up khi chạy nền.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ShanchiColors.WarningText
                        )
                        TextButton(onClick = onOpenAppDetails) {
                            Text("Mở Thông tin ứng dụng")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    granted: Boolean,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (granted) ShanchiColors.SkyBlue else ShanchiColors.TextSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (granted) ShanchiColors.TextSecondary else ShanchiColors.TextPrimary
            )
        }
        if (!granted) {
            TextButton(onClick = onAction) {
                Text("Cấp", color = ShanchiColors.SkyBlueDeep)
            }
        }
    }
}
