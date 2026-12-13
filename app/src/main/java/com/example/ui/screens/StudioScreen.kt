package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PhosphorEmerald
import com.example.ui.theme.SlateCard

@Composable
fun StudioScreen(
    uiState: VmUiState,
    onSelectAsmFile: (String) -> Unit,
    onChangeFileName: (String) -> Unit,
    onChangeSource: (String) -> Unit,
    onAssembleOnly: () -> Unit,
    onAssembleAndRun: () -> Unit,
    modifier: Modifier = Modifier
) {
    val asmFiles = uiState.diskFiles.filter { it.name.endsWith(".ASM", ignoreCase = true) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Quick source selector chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            asmFiles.forEach { f ->
                val selected = f.name.equals(uiState.studioFileName, ignoreCase = true)
                FilterChip(
                    selected = selected,
                    onClick = { onSelectAsmFile(f.name) },
                    label = { Text(f.name, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("studio_chip_${f.name.lowercase()}")
                )
            }
        }

        // File Name & Compile Buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = uiState.studioFileName,
                onValueChange = onChangeFileName,
                label = { Text("ASM File") },
                singleLine = true,
                textStyle = MaterialTheme.typography.labelMedium,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AmberDiag,
                    unfocusedBorderColor = HairlineBorder,
                    focusedContainerColor = SlateCard,
                    unfocusedContainerColor = SlateCard
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("studio_filename_input")
            )

            OutlinedButton(
                onClick = onAssembleOnly,
                border = BorderStroke(1.dp, CyberCyan),
                modifier = Modifier
                    .heightIn(min = 52.dp)
                    .testTag("studio_assemble_button")
            ) {
                Icon(Icons.Rounded.Build, contentDescription = "Assemble to .COM", tint = CyberCyan)
                Spacer(Modifier.width(4.dp))
                Text("Build", color = CyberCyan)
            }

            Button(
                onClick = onAssembleAndRun,
                colors = ButtonDefaults.buttonColors(containerColor = PhosphorEmerald, contentColor = ObsidianBg),
                modifier = Modifier
                    .heightIn(min = 52.dp)
                    .testTag("studio_run_button")
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Assemble and Run on x86 CPU")
                Spacer(Modifier.width(4.dp))
                Text("Run", fontWeight = FontWeight.Bold)
            }
        }

        // Code Editor
        OutlinedTextField(
            value = uiState.studioSource,
            onValueChange = onChangeSource,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = JetBrainsMonoFamily,
                color = MaterialTheme.colorScheme.onBackground
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = PhosphorEmerald,
                unfocusedBorderColor = HairlineBorder,
                focusedContainerColor = SlateCard,
                unfocusedContainerColor = SlateCard
            ),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("studio_code_editor")
        )

        // Assembler Output Console
        val isError = uiState.studioOutputLog.startsWith("ASSEMBLE ERROR")
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = SlateCard,
            border = BorderStroke(1.dp, if (isError) CrimsonFault.copy(alpha = 0.6f) else HairlineBorder),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp, max = 130.dp)
        ) {
            Text(
                text = uiState.studioOutputLog,
                style = MaterialTheme.typography.labelSmall,
                color = if (isError) CrimsonFault else PhosphorEmerald,
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp)
                    .testTag("studio_output_log")
            )
        }
    }
}
