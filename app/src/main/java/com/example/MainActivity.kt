package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.VmViewModel
import com.example.ui.WorkstationTab
import com.example.ui.screens.ConsoleScreen
import com.example.ui.screens.DriveScreen
import com.example.ui.screens.MachineScreen
import com.example.ui.screens.StudioScreen
import com.example.ui.theme.GunmetalSurface
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PhosphorEmerald
import com.example.ui.theme.PhosphorEmeraldDark
import com.example.ui.theme.PocketPcTheme
import com.example.ui.theme.TextSecondary

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PocketPcTheme {
                PocketPcApp()
            }
        }
    }
}

@Composable
fun PocketPcApp(
    viewModel: VmViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.bannerMessage) {
        val msg = uiState.bannerMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    if (uiState.selectedTab != WorkstationTab.MACHINE) {
        BackHandler {
            viewModel.selectTab(WorkstationTab.MACHINE)
        }
    }

    val navItems = listOf(
        Triple(WorkstationTab.MACHINE, stringResource(R.string.nav_workstation), Icons.Rounded.DeveloperBoard to Icons.Outlined.DeveloperBoard),
        Triple(WorkstationTab.CONSOLE, stringResource(R.string.nav_console), Icons.Rounded.Terminal to Icons.Outlined.Terminal),
        Triple(WorkstationTab.DRIVE, stringResource(R.string.nav_drive), Icons.Rounded.Storage to Icons.Outlined.Storage),
        Triple(WorkstationTab.STUDIO, stringResource(R.string.nav_studio), Icons.Rounded.Code to Icons.Outlined.Code)
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 600.dp

        Scaffold(
            containerColor = ObsidianBg,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!isWide) {
                    NavigationBar(
                        containerColor = GunmetalSurface,
                        modifier = Modifier.navigationBarsPadding()
                    ) {
                        navItems.forEach { (tab, label, icons) ->
                            val selected = uiState.selectedTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    Icon(
                                        if (selected) icons.first else icons.second,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = PhosphorEmerald,
                                    selectedTextColor = PhosphorEmerald,
                                    indicatorColor = PhosphorEmeraldDark,
                                    unselectedIconColor = TextSecondary,
                                    unselectedTextColor = TextSecondary
                                ),
                                modifier = Modifier.testTag("nav_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isWide) {
                    NavigationRail(
                        containerColor = GunmetalSurface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        navItems.forEach { (tab, label, icons) ->
                            val selected = uiState.selectedTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(tab) },
                                icon = {
                                    Icon(
                                        if (selected) icons.first else icons.second,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = PhosphorEmerald,
                                    selectedTextColor = PhosphorEmerald,
                                    indicatorColor = PhosphorEmeraldDark,
                                    unselectedIconColor = TextSecondary,
                                    unselectedTextColor = TextSecondary
                                ),
                                modifier = Modifier.testTag("rail_${tab.name.lowercase()}")
                            )
                        }
                    }
                }

                when (uiState.selectedTab) {
                    WorkstationTab.MACHINE -> MachineScreen(
                        uiState = uiState,
                        onTogglePower = viewModel::togglePower,
                        onColdReset = viewModel::bootOrResetVm,
                        onOpenConsole = { viewModel.selectTab(WorkstationTab.CONSOLE) },
                        onLaunchProgram = viewModel::launchProgram,
                        onSetCpuSpeed = viewModel::setCpuSpeed,
                        onToggleScanlines = viewModel::setScanlines,
                        onToggleSpeaker = viewModel::setSpeaker,
                        modifier = Modifier.weight(1f)
                    )
                    WorkstationTab.CONSOLE -> ConsoleScreen(
                        uiState = uiState,
                        onSendKey = viewModel::sendKey,
                        onSendChar = viewModel::sendChar,
                        onSendCommand = viewModel::sendDosCommand,
                        onTouchMouse = viewModel::updateTouchMouse,
                        onPauseResume = viewModel::pauseOrResume,
                        onSingleStep = viewModel::singleStep,
                        onColdReset = viewModel::bootOrResetVm,
                        onToggleDebugger = viewModel::toggleDebugger,
                        onToggleInputDeck = viewModel::setGamepadDeck,
                        modifier = Modifier.weight(1f)
                    )
                    WorkstationTab.DRIVE -> DriveScreen(
                        uiState = uiState,
                        onLaunchFile = viewModel::launchProgram,
                        onOpenInStudio = viewModel::openInStudio,
                        onDeleteFile = viewModel::deleteDiskFile,
                        onRestoreDefaults = viewModel::restoreBuiltinApps,
                        onImportUri = viewModel::importFileFromUri,
                        modifier = Modifier.weight(1f)
                    )
                    WorkstationTab.STUDIO -> StudioScreen(
                        uiState = uiState,
                        onSelectAsmFile = viewModel::openInStudio,
                        onChangeFileName = viewModel::updateStudioFileName,
                        onChangeSource = viewModel::updateStudioSource,
                        onAssembleOnly = { viewModel.assembleStudioProgram(andRun = false) },
                        onAssembleAndRun = { viewModel.assembleStudioProgram(andRun = true) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}
