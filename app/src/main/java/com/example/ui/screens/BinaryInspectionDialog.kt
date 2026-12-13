package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.pcvm.dos.BinaryInspection
import com.example.ui.theme.AmberDiag
import com.example.ui.theme.CyberCyan
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PhosphorEmerald
import com.example.ui.theme.SlateCard
import com.example.ui.theme.SlateCardElevated
import java.util.Locale

@Composable
fun BinaryInspectionDialog(
    inspection: BinaryInspection,
    onDismiss: () -> Unit,
    onRunIfCompatible: (() -> Unit)? = null
) {
    val accent = if (inspection.runnableInVm) PhosphorEmerald else AmberDiag
    val shortName = inspection.fileName
        .substringAfterLast('/')
        .substringAfterLast('\\')
    val cleanDosPath = if (inspection.fileName.contains('/') || inspection.fileName.contains('\\')) {
        inspection.fileName.replace('/', '\\')
    } else {
        "C:\\$shortName"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateCard,
        icon = {
            Icon(
                imageVector = if (inspection.runnableInVm) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = accent
            )
        },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = shortName,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = cleanDosPath,
                    style = MaterialTheme.typography.labelSmall,
                    color = CyberCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = SlateCardElevated,
                    border = BorderStroke(1.dp, HairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MetaLine("Format", inspection.kindLabel, accent)
                        MetaLine("Architecture", inspection.architecture, CyberCyan)
                        MetaLine("Subsystem", inspection.subsystem, MaterialTheme.colorScheme.onBackground)
                        MetaLine("File Size", formatReadableSize(inspection.sizeBytes), MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                if (inspection.importedDlls.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Info, contentDescription = null, tint = CyberCyan)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Detected DLL Imports (${inspection.importedDlls.size}):",
                            style = MaterialTheme.typography.labelMedium,
                            color = CyberCyan
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ObsidianBg.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, HairlineBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = inspection.importedDlls.joinToString(", "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                Text(
                    text = inspection.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        },
        confirmButton = {
            if (inspection.runnableInVm && onRunIfCompatible != null) {
                Button(
                    onClick = onRunIfCompatible,
                    colors = ButtonDefaults.buttonColors(containerColor = PhosphorEmerald, contentColor = ObsidianBg),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("inspection_run_button")
                ) {
                    Text("Run in VM", fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(containerColor = CyberCyan, contentColor = ObsidianBg),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("inspection_close_button")
                ) {
                    Text("Got It", fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            if (inspection.runnableInVm && onRunIfCompatible != null) {
                TextButton(onClick = onDismiss) {
                    Text("Close")
                }
            }
        }
    )
}

@Composable
private fun MetaLine(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(
            value,
            style = MaterialTheme.typography.labelSmall,
            color = valueColor,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

fun formatReadableSize(bytes: Long): String {
    return when {
        bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
