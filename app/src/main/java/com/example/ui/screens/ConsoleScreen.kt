package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.pcvm.VmPowerState
import com.example.pcvm.hw.KeyboardController
import com.example.ui.VmUiState
import com.example.ui.theme.AmberDiag
import com.example.ui.theme.CyberCyan
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PhosphorEmerald
import com.example.ui.theme.SlateCard
import com.example.ui.theme.SlateCardElevated

@Composable
fun ConsoleScreen(
    uiState: VmUiState,
    onSendKey: (Int, Int) -> Unit,
    onSendChar: (Char) -> Unit,
    onSendCommand: (String) -> Unit,
    onTouchMouse: (Float, Float, Boolean) -> Unit,
    onPauseResume: () -> Unit,
    onSingleStep: () -> Unit,
    onColdReset: () -> Unit,
    onToggleDebugger: () -> Unit,
    onToggleInputDeck: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var commandText by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    val handled = when (ev.key) {
                        Key.DirectionUp -> { onSendKey(0, KeyboardController.SCAN_UP); true }
                        Key.DirectionDown -> { onSendKey(0, KeyboardController.SCAN_DOWN); true }
                        Key.DirectionLeft -> { onSendKey(0, KeyboardController.SCAN_LEFT); true }
                        Key.DirectionRight -> { onSendKey(0, KeyboardController.SCAN_RIGHT); true }
                        Key.Escape -> { onSendKey(27, KeyboardController.SCAN_ESC); true }
                        Key.Enter -> { onSendKey(13, KeyboardController.SCAN_ENTER); true }
                        Key.Backspace -> { onSendKey(8, KeyboardController.SCAN_BACKSPACE); true }
                        Key.Spacebar -> { onSendKey(32, KeyboardController.SCAN_SPACE); true }
                        else -> {
                            val u = ev.nativeKeyEvent.unicodeChar
                            if (u in 0x20..0x7E) {
                                onSendChar(u.toChar())
                                true
                            } else false
                        }
                    }
                    handled
                } else false
            }
            .verticalScroll(scrollState)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Telemetry & Hardware Controls Strip
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = SlateCard,
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = uiState.activeProgram,
                            style = MaterialTheme.typography.labelMedium,
                            color = PhosphorEmerald,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (uiState.registers.videoMode == 0x13) "320x200x256" else "80x25 TEXT",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyberCyan
                        )
                    }
                    Text(
                        text = if (uiState.registers.ips > 0) "${uiState.registers.ips / 1000}k IPS • ${uiState.statusMessage}" else uiState.statusMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (uiState.powerState == VmPowerState.RUNNING_BINARY || uiState.powerState == VmPowerState.PAUSED) {
                        IconButton(
                            onClick = onPauseResume,
                            modifier = Modifier.testTag("vm_pause_resume_button")
                        ) {
                            Icon(
                                if (uiState.powerState == VmPowerState.PAUSED) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                contentDescription = "Pause or Resume CPU",
                                tint = AmberDiag
                            )
                        }
                    }
                    if (uiState.powerState == VmPowerState.PAUSED || uiState.powerState == VmPowerState.HALTED_FAULT) {
                        IconButton(
                            onClick = onSingleStep,
                            modifier = Modifier.testTag("vm_step_button")
                        ) {
                            Icon(Icons.Rounded.SkipNext, contentDescription = "Single Step Instruction", tint = CyberCyan)
                        }
                    }
                    IconButton(
                        onClick = onToggleDebugger,
                        modifier = Modifier.testTag("toggle_debugger_button")
                    ) {
                        Icon(
                            Icons.Rounded.BugReport,
                            contentDescription = "Toggle CPU Debugger",
                            tint = if (uiState.showDebugger) PhosphorEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { onToggleInputDeck(!uiState.settings.showGamepadDeck) },
                        modifier = Modifier.testTag("toggle_input_deck_button")
                    ) {
                        Icon(
                            if (uiState.settings.showGamepadDeck) Icons.Rounded.Keyboard else Icons.Rounded.Gamepad,
                            contentDescription = "Switch Gamepad or Keyboard Deck",
                            tint = CyberCyan
                        )
                    }
                    IconButton(
                        onClick = onColdReset,
                        modifier = Modifier.testTag("console_reset_button")
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = "Reset Machine", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        // Authentic VGA CRT/LCD Monitor Bezel
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF06080C),
            border = BorderStroke(2.dp, SlateCardElevated),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
                    .aspectRatio(1.6f) // Authentic 4:2.5 (16:10) VGA 640x400 / 320x200 aspect
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black)
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = { offset ->
                                val nx = offset.x / size.width.coerceAtLeast(1)
                                val ny = offset.y / size.height.coerceAtLeast(1)
                                onTouchMouse(nx, ny, true)
                                tryAwaitRelease()
                                onTouchMouse(nx, ny, false)
                            }
                        )
                    }
            ) {
                val bmp = uiState.frameBitmap
                val tick = uiState.frameTick
                val scanlines = uiState.settings.crtScanlines
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("vga_monitor_canvas")
                ) {
                    // Read tick so Canvas updates every rendered frame
                    if (tick >= 0 && bmp != null) {
                        drawImage(
                            image = bmp,
                            dstOffset = IntOffset.Zero,
                            dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                            filterQuality = FilterQuality.None
                        )
                    }
                    if (scanlines) {
                        val step = 4f
                        var y = 0f
                        while (y < size.height) {
                            drawLine(
                                color = Color.Black.copy(alpha = 0.18f),
                                start = Offset(0f, y),
                                end = Offset(size.width, y),
                                strokeWidth = 1f
                            )
                            y += step
                        }
                    }
                }
            }
        }

        // Collapsible Live x86 Register & Memory Hex Inspector
        AnimatedVisibility(visible = uiState.showDebugger) {
            val r = uiState.registers
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = SlateCard,
                border = BorderStroke(1.dp, PhosphorEmerald.copy(alpha = 0.4f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("debugger_panel")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "8086/186 CPU Registers & Flags (Cycles: ${r.totalCycles})",
                        style = MaterialTheme.typography.labelMedium,
                        color = PhosphorEmerald
                    )
                    Text(
                        text = "AX:%04X  BX:%04X  CX:%04X  DX:%04X\nSI:%04X  DI:%04X  BP:%04X  SP:%04X\nCS:%04X  DS:%04X  ES:%04X  SS:%04X  IP:%04X  FL:%04X"
                            .format(r.ax, r.bx, r.cx, r.dx, r.si, r.di, r.bp, r.sp, r.cs, r.ds, r.es, r.ss, r.ip, r.flags),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text("Memory @ CS:IP", style = MaterialTheme.typography.labelSmall, color = CyberCyan)
                    Text(
                        text = uiState.memoryDump,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // DOS Command Bar (active in DOS Shell)
        if (uiState.powerState == VmPowerState.DOS_SHELL) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = commandText,
                    onValueChange = { commandText = it },
                    placeholder = { Text("Enter DOS command (e.g. DIR, SNAKE, PONG, HELP)") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.labelMedium,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (commandText.isNotBlank()) {
                                onSendCommand(commandText)
                                commandText = ""
                            }
                        }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = PhosphorEmerald,
                        unfocusedBorderColor = HairlineBorder,
                        focusedContainerColor = SlateCard,
                        unfocusedContainerColor = SlateCard
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("dos_command_input")
                )
                Button(
                    onClick = {
                        if (commandText.isNotBlank()) {
                            onSendCommand(commandText)
                            commandText = ""
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .testTag("dos_command_send"),
                    colors = ButtonDefaults.buttonColors(containerColor = PhosphorEmerald, contentColor = ObsidianBg)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Run DOS Command")
                }
            }
        }

        // Tactile Virtual Input Deck (Gamepad D-Pad OR Compact PC Keyboard)
        if (uiState.settings.showGamepadDeck) {
            GamepadControlDeck(onSendKey = onSendKey)
        } else {
            CompactPcKeyboardDeck(onSendKey = onSendKey, onSendChar = onSendChar)
        }
    }
}

@Composable
private fun GamepadControlDeck(
    onSendKey: (Int, Int) -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = SlateCard,
        border = BorderStroke(1.dp, HairlineBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // D-Pad Cluster
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PadKeyButton(
                    label = null,
                    icon = Icons.Rounded.KeyboardArrowUp,
                    contentDesc = "Up Arrow",
                    tag = "dpad_up",
                    onClick = { onSendKey(0, KeyboardController.SCAN_UP) }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PadKeyButton(
                        label = null,
                        icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDesc = "Left Arrow",
                        tag = "dpad_left",
                        onClick = { onSendKey(0, KeyboardController.SCAN_LEFT) }
                    )
                    PadKeyButton(
                        label = null,
                        icon = Icons.Rounded.KeyboardArrowDown,
                        contentDesc = "Down Arrow",
                        tag = "dpad_down",
                        onClick = { onSendKey(0, KeyboardController.SCAN_DOWN) }
                    )
                    PadKeyButton(
                        label = null,
                        icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDesc = "Right Arrow",
                        tag = "dpad_right",
                        onClick = { onSendKey(0, KeyboardController.SCAN_RIGHT) }
                    )
                }
            }

            // Action & System Keys
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionPillKey("ESC", AmberDiag, "key_esc") { onSendKey(27, KeyboardController.SCAN_ESC) }
                    ActionPillKey("SPACE", CyberCyan, "key_space") { onSendKey(32, KeyboardController.SCAN_SPACE) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionPillKey("Y / A", PhosphorEmerald, "key_y") { onSendKey('Y'.code, KeyboardController.letterScan('Y')) }
                    ActionPillKey("ENTER", PhosphorEmerald, "key_enter") { onSendKey(13, KeyboardController.SCAN_ENTER) }
                }
            }
        }
    }
}

@Composable
private fun CompactPcKeyboardDeck(
    onSendKey: (Int, Int) -> Unit,
    onSendChar: (Char) -> Unit
) {
    val rows = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
        listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"),
        listOf("A", "S", "D", "F", "G", "H", "J", "K", "L"),
        listOf("Z", "X", "C", "V", "B", "N", "M", ".", "/")
    )
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = SlateCard,
        border = BorderStroke(1.dp, HairlineBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    row.forEach { keyLabel ->
                        Surface(
                            onClick = { onSendChar(keyLabel[0]) },
                            shape = RoundedCornerShape(6.dp),
                            color = SlateCardElevated,
                            border = BorderStroke(1.dp, HairlineBorder),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("kbd_$keyLabel")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(keyLabel, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ActionPillKey("ESC", AmberDiag, "kbd_esc", Modifier.weight(1f)) { onSendKey(27, KeyboardController.SCAN_ESC) }
                ActionPillKey("SPACE", CyberCyan, "kbd_space", Modifier.weight(2f)) { onSendKey(32, KeyboardController.SCAN_SPACE) }
                ActionPillKey("BKSP", AmberDiag, "kbd_bksp", Modifier.weight(1f)) { onSendKey(8, KeyboardController.SCAN_BACKSPACE) }
                ActionPillKey("ENTER", PhosphorEmerald, "kbd_enter", Modifier.weight(1.3f)) { onSendKey(13, KeyboardController.SCAN_ENTER) }
            }
        }
    }
}

@Composable
private fun PadKeyButton(
    label: String?,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    contentDesc: String,
    tag: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = SlateCardElevated,
        border = BorderStroke(1.dp, HairlineBorder),
        modifier = Modifier
            .size(50.dp)
            .testTag(tag)
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (icon != null) {
                Icon(icon, contentDescription = contentDesc, tint = PhosphorEmerald)
            } else if (label != null) {
                Text(label, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ActionPillKey(
    label: String,
    accent: Color,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = accent.copy(alpha = 0.18f),
            contentColor = accent
        ),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        contentPadding = PaddingValues(horizontal = 12.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag(tag)
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}
