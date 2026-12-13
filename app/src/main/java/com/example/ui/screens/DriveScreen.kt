package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.VmUiState
import com.example.ui.theme.AmberDiag
import com.example.ui.theme.CrimsonFault
import com.example.ui.theme.CyberCyan
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PhosphorEmerald
import com.example.ui.theme.SlateCard

@Composable
fun DriveScreen(
    uiState: VmUiState,
    onLaunchFile: (String) -> Unit,
    onOpenInStudio: (String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onRestoreDefaults: () -> Unit,
    onImportUri: (android.net.Uri) -> Unit,
    modifier: Modifier = Modifier
) {
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportUri(uri)
    }

    val totalBytes = uiState.diskFiles.sumOf { it.sizeBytes }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, HairlineBorder),
                colors = CardDefaults.cardColors(containerColor = SlateCard),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.Storage, contentDescription = null, tint = CyberCyan, modifier = Modifier.size(28.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Virtual Drive C:\\", style = MaterialTheme.typography.headlineMedium)
                            Text(
                                "${uiState.diskFiles.size} file(s) • ${totalBytes} bytes allocated",
                                style = MaterialTheme.typography.labelMedium,
                                color = PhosphorEmerald
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { importLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("import_binary_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = CyberCyan, contentColor = ObsidianBg)
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = "Import .COM, .EXE, or .ASM")
                            Spacer(Modifier.width(6.dp))
                            Text("Import .COM/.EXE/.ASM", fontWeight = FontWeight.SemiBold)
                        }

                        OutlinedButton(
                            onClick = onRestoreDefaults,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("restore_defaults_button"),
                            border = BorderStroke(1.dp, HairlineBorder)
                        ) {
                            Icon(Icons.Rounded.Restore, contentDescription = "Restore built-in files")
                        }
                    }
                }
            }
        }

        if (uiState.diskFiles.isEmpty()) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = SlateCard,
                    border = BorderStroke(1.dp, HairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(28.dp)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
                        Text("Drive C:\\ is empty", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Tap Restore to re-install built-in PC apps or Import your own .COM/.EXE binaries.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        items(uiState.diskFiles, key = { it.name }) { file ->
            val badgeColor = when {
                file.isExecutable -> PhosphorEmerald
                file.isSource -> AmberDiag
                else -> CyberCyan
            }
            Card(
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, HairlineBorder),
                colors = CardDefaults.cardColors(containerColor = SlateCard),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        color = badgeColor.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (file.isSource) Icons.Rounded.Code else Icons.Rounded.Description,
                                contentDescription = null,
                                tint = badgeColor,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(file.name, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "${file.sizeBytes} bytes",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (file.isExecutable) {
                        IconButton(
                            onClick = { onLaunchFile(file.name) },
                            modifier = Modifier.testTag("drive_run_${file.name.lowercase()}")
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Execute ${file.name}", tint = PhosphorEmerald)
                        }
                    }
                    if (file.isSource) {
                        IconButton(
                            onClick = { onOpenInStudio(file.name) },
                            modifier = Modifier.testTag("drive_edit_${file.name.lowercase()}")
                        ) {
                            Icon(Icons.Rounded.Code, contentDescription = "Edit ${file.name} in Studio", tint = AmberDiag)
                        }
                    }
                    IconButton(
                        onClick = { onDeleteFile(file.name) },
                        modifier = Modifier.testTag("drive_del_${file.name.lowercase()}")
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete ${file.name}", tint = CrimsonFault.copy(alpha = 0.8f))
                    }
                }
            }
        }
    }
}
