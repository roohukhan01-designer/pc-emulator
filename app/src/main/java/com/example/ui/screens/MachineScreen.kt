package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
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

@Composable
fun MachineScreen(
    uiState: VmUiState,
    onTogglePower: () -> Unit,
    onColdReset: () -> Unit,
    onOpenConsole: () -> Unit,
    onLaunchProgram: (String) -> Unit,
    onSetCpuSpeed: (Int) -> Unit,
    onToggleScanlines: (Boolean) -> Unit,
    onToggleSpeaker: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val externalExecutables = uiState.diskFiles.filter { file ->
        file.isExecutable && BuiltinPrograms.specs.none { "${it.baseName}.COM".equals(file.name, ignoreCase = true) }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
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
                            contentDescription = "PocketPC x86 Virtual Workstation",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.Transparent,
                                            ObsidianBg.copy(alpha = 0.85f)
                                        )
                                    )
                                )
                        )
                        // Status pill top-left
                        val (dotColor, stateLabel) = when (uiState.powerState) {
                            VmPowerState.POWERED_OFF -> CrimsonFault to "STANDBY"
                            VmPowerState.DOS_SHELL -> PhosphorEmerald to "DOS READY"
                            VmPowerState.RUNNING_BINARY -> CyberCyan to "EXECUTING ${uiState.activeProgram}"
                            VmPowerState.PAUSED -> AmberDiag to "PAUSED"
                            VmPowerState.HALTED_FAULT -> CrimsonFault to "CPU FAULT"
                        }
                        Surface(
                            color = ObsidianBg.copy(alpha = 0.82f),
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, dotColor.copy(alpha = 0.5f)),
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
                                    color = dotColor
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(16.dp)
                        ) {
                            Text(
                                text = "PocketPC x86",
                                style = MaterialTheme.typography.headlineLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "Real-Mode 8086/186 VM • 1MB RAM • VGA 256-Color",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CyberCyan
                            )
                        }
                    }

                    // Power & Console Actions
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onOpenConsole,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("open_console_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PhosphorEmerald,
                                contentColor = ObsidianBg
                            )
                        ) {
                            Icon(Icons.Rounded.Terminal, contentDescription = "Open DOS Console", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Console", fontWeight = FontWeight.SemiBold)
                        }

                        OutlinedButton(
                            onClick = onColdReset,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("cold_reset_button"),
                            border = BorderStroke(1.dp, HairlineBorder)
                        ) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = "Cold Reset VM", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Reset")
                        }

                        OutlinedButton(
                            onClick = onTogglePower,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("toggle_power_button"),
                            border = BorderStroke(
                                1.dp,
                                if (uiState.powerState == VmPowerState.POWERED_OFF) PhosphorEmerald else CrimsonFault.copy(alpha = 0.6f)
                            )
                        ) {
                            Icon(
                                Icons.Rounded.PowerSettingsNew,
                                contentDescription = "Toggle VM Power",
                                tint = if (uiState.powerState == VmPowerState.POWERED_OFF) PhosphorEmerald else CrimsonFault,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        // Hardware Specs Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HardwareChip(
                    icon = Icons.Rounded.DeveloperBoard,
                    label = "CPU",
                    value = "8086/186",
                    accent = PhosphorEmerald,
                    modifier = Modifier.weight(1f)
                )
                HardwareChip(
                    icon = Icons.Rounded.Memory,
                    label = "RAM",
                    value = "640K/1M",
                    accent = CyberCyan,
                    modifier = Modifier.weight(1f)
                )
                HardwareChip(
                    icon = Icons.Rounded.Tv,
                    label = "VIDEO",
                    value = if (uiState.registers.videoMode == 0x13) "320x200" else "80x25",
                    accent = AmberDiag,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Built-in PC Apps & Games Header
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.SportsEsports, contentDescription = null, tint = PhosphorEmerald)
                Text(
                    text = "PC Applications & Games (C:\\)",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        // Launchable x86 Programs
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
                            Text(
                                text = spec.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Surface(
                                color = SlateCardElevated,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = comName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accent,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = spec.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = spec.controlsHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = CyberCyan
                        )
                    }

                    Button(
                        onClick = { onLaunchProgram(comName) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("launch_${spec.baseName.lowercase()}"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = ObsidianBg
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Run ${spec.title}")
                        Spacer(Modifier.width(4.dp))
                        Text("Run", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // User-compiled or Imported .COM / .EXE binaries
        if (externalExecutables.isNotEmpty()) {
            item {
                Text(
                    text = "User & Imported Executables",
                    style = MaterialTheme.typography.titleMedium,
                    color = CyberCyan
                )
            }
            items(externalExecutables, key = { it.name }) { entry ->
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
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${entry.sizeBytes} bytes on C:\\",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Button(
                            onClick = { onLaunchProgram(entry.name) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("launch_user_${entry.name.lowercase()}"),
                            colors = ButtonDefaults.buttonColors(containerColor = CyberCyan, contentColor = ObsidianBg)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Run ${entry.name}")
                            Spacer(Modifier.width(4.dp))
                            Text("Run")
                        }
                    }
                }
            }
        }

        // VM Hardware Settings Card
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
                    Text("Hardware Configuration", style = MaterialTheme.typography.titleMedium)

                    Text(
                        "CPU Clock Target",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val speeds = listOf(
                            100_000 to "XT 4.77MHz",
                            250_000 to "AT 12MHz",
                            600_000 to "386 Turbo"
                        )
                        speeds.forEach { (ips, title) ->
                            val selected = uiState.settings.cpuSpeedIps == ips
                            FilterChip(
                                selected = selected,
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
                            Column {
                                Text("PC Speaker Audio", style = MaterialTheme.typography.bodyLarge)
                                Text("PIT Channel 2 square-wave synth", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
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
                            Column {
                                Text("CRT Scanlines", style = MaterialTheme.typography.bodyLarge)
                                Text("Subtle phosphor scanline overlay", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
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
private fun HardwareChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = SlateCard,
        border = BorderStroke(1.dp, HairlineBorder),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(icon, contentDescription = label, tint = accent, modifier = Modifier.size(16.dp))
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.Bold)
        }
    }
}
