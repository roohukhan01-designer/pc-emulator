package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.pcvm.VmPowerState
import com.example.pcvm.dos.BuiltinPrograms
import com.example.ui.VmUiState
import com.example.ui.theme.AmberDiag
import com.example.ui.theme.CrimsonFault
import com.example.ui.theme.CyberCyan
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PhosphorEmerald
import com.example.ui.theme.SlateCard
import com.example.ui.theme.SlateCardElevated

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MachineScreen(
    uiState: VmUiState,
    onColdReset: () -> Unit,
    onOpenMonitor: () -> Unit,
    onLaunchProgram: (String) -> Unit,
    onInspectProgram: (String) -> Unit,
    onInstallFromUri: (android.net.Uri) -> Unit,
    onSetCpuSpeed: (Int) -> Unit,
    onToggleScanlines: (Boolean) -> Unit,
    onToggleSpeaker: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val installerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onInstallFromUri(uri)
    }

    val builtinNames = BuiltinPrograms.specs.map { "${it.baseName}.COM" }.toSet()
    val userExecutables = uiState.installedExecutables.filter {
        it.relativePath.uppercase() !in builtinNames
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Workstation Card
        item {
            Card(
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, HairlineBorder),
                colors = CardDefaults.cardColors(containerColor = SlateCard),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(176.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.img_workstation_hero),
                            contentDescription = "PocketPC Environment",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(ObsidianBg.copy(alpha = 0.25f), ObsidianBg.copy(alpha = 0.94f))
                                    )
                                )
                        )

                        val (dotColor, stateLabel) = when (uiState.powerState) {
                            VmPowerState.POWERED_OFF -> CrimsonFault to "STANDBY"
                            VmPowerState.DOS_SHELL -> PhosphorEmerald to "SYSTEM READY"
                            VmPowerState.RUNNING_BINARY -> CyberCyan to "RUNNING ${uiState.activeProgram}"
                            VmPowerState.PAUSED -> AmberDiag to "PAUSED"
                            VmPowerState.HALTED_FAULT -> CrimsonFault to "STOPPED"
                        }
                        Surface(
                            color = ObsidianBg.copy(alpha = 0.85f),
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, dotColor.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = stateLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = dotColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "PocketPC",
                                style = MaterialTheme.typography.headlineLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                fontWeight = FontWeight.Bold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                SpecBadge("x86-16 & x86-32", PhosphorEmerald)
                                SpecBadge("DOS + Win32 PE", CyberCyan)
                                SpecBadge("VGA 256C", AmberDiag)
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { installerLauncher.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("install_pc_app_button"),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PhosphorEmerald,
                                contentColor = ObsidianBg
                            )
                        ) {
                            Icon(Icons.Rounded.FolderZip, contentDescription = "Install PC App or ZIP Package")
                            Spacer(Modifier.width(8.dp))
                            Text("Install & Run .EXE / .COM / .ZIP", fontWeight = FontWeight.Bold)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenMonitor,
                                border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.55f)),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("open_monitor_button")
                            ) {
                                Icon(Icons.Rounded.Terminal, contentDescription = "Open PC Monitor", tint = CyberCyan, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Open Monitor", color = CyberCyan, fontWeight = FontWeight.SemiBold)
                            }

                            OutlinedButton(
                                onClick = onColdReset,
                                border = BorderStroke(1.dp, HairlineBorder),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("cold_reset_button")
                            ) {
                                Icon(Icons.Rounded.RestartAlt, contentDescription = "Reset PC", modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Reset")
                            }
                        }
                    }
                }
            }
        }

        // User-Installed Executables
        if (userExecutables.isNotEmpty()) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.Apps, contentDescription = null, tint = CyberCyan)
                    Text("Installed PC Programs", style = MaterialTheme.typography.headlineMedium)
                }
            }
            items(userExecutables, key = { it.relativePath }) { entry ->
                val ext = entry.name.substringAfterLast('.', "EXE").uppercase()
                Card(
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.35f)),
                    colors = CardDefaults.cardColors(containerColor = SlateCard),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            color = CyberCyan.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, CyberCyan.copy(alpha = 0.35f)),
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(ext.take(3), style = MaterialTheme.typography.labelSmall, color = CyberCyan, fontWeight = FontWeight.Bold)
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "C:\\${entry.relativePath.replace('/', '\\')} • ${formatReadableSize(entry.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(
                            onClick = { onInspectProgram("C:/${entry.relativePath}") },
                            modifier = Modifier.testTag("inspect_user_${entry.name.lowercase()}")
                        ) {
                            Icon(Icons.Rounded.Info, contentDescription = "Inspect ${entry.name}", tint = CyberCyan)
                        }

                        Button(
                            onClick = { onLaunchProgram("C:/${entry.relativePath}") },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("launch_user_${entry.name.lowercase()}"),
                            colors = ButtonDefaults.buttonColors(containerColor = CyberCyan, contentColor = ObsidianBg),
                            contentPadding = PaddingValues(horizontal = 14.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Run ${entry.name}")
                            Spacer(Modifier.width(4.dp))
                            Text("Run", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Built-in Games & Apps Header
        item {
            Text(
                text = "Included Apps & Games",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        items(BuiltinPrograms.specs, key = { it.baseName }) { spec ->
            val comName = "${spec.baseName}.COM"
            val accent = when (spec.category) {
                "Game" -> PhosphorEmerald
                "Demo" -> CyberCyan
                else -> AmberDiag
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
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        color = accent.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = spec.baseName.take(3),
                                style = MaterialTheme.typography.labelMedium,
                                color = accent,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(spec.title, style = MaterialTheme.typography.titleMedium)
                            Surface(color = SlateCardElevated, shape = RoundedCornerShape(6.dp)) {
                                Text(
                                    text = spec.category,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accent,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = spec.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(spec.controlsHint, style = MaterialTheme.typography.labelSmall, color = CyberCyan)
                    }

                    Button(
                        onClick = { onLaunchProgram(comName) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("launch_${spec.baseName.lowercase()}"),
                        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = ObsidianBg),
                        contentPadding = PaddingValues(horizontal = 14.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Run ${spec.title}")
                        Spacer(Modifier.width(4.dp))
                        Text("Run", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // System Settings Card
        item {
            Card(
                shape = MaterialTheme.shapes.medium,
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
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Memory, contentDescription = null, tint = PhosphorEmerald, modifier = Modifier.size(20.dp))
                        Text("Hardware & Display", style = MaterialTheme.typography.titleMedium)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val speeds = listOf(
                            100_000 to "XT 4.7MHz",
                            250_000 to "AT 12MHz",
                            600_000 to "Turbo"
                        )
                        speeds.forEach { (ips, title) ->
                            FilterChip(
                                selected = uiState.settings.cpuSpeedIps == ips,
                                onClick = { onSetCpuSpeed(ips) },
                                label = { Text(title, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = PhosphorEmerald.copy(alpha = 0.2f),
                                    selectedLabelColor = PhosphorEmerald
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("speed_chip_$ips")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(
                                if (uiState.settings.speakerEnabled) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                                contentDescription = null,
                                tint = PhosphorEmerald
                            )
                            Text("PC Speaker Sound", style = MaterialTheme.typography.bodyLarge)
                        }
                        Switch(
                            checked = uiState.settings.speakerEnabled,
                            onCheckedChange = onToggleSpeaker,
                            modifier = Modifier.testTag("speaker_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Rounded.Tv, contentDescription = null, tint = CyberCyan)
                            Text("CRT Scanlines", style = MaterialTheme.typography.bodyLarge)
                        }
                        Switch(
                            checked = uiState.settings.crtScanlines,
                            onCheckedChange = onToggleScanlines,
                            modifier = Modifier.testTag("scanlines_switch")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SpecBadge(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
