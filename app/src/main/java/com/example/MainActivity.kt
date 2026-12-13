package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.Apps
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
import com.example.ui.screens.BinaryInspectionDialog
import com.example.ui.screens.BootLoadingScreen
import com.example.ui.screens.ConsoleScreen
import com.example.ui.screens.DriveScreen
import com.example.ui.screens.MachineScreen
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

    val inspection = uiState.inspectedBinary
    if (inspection != null) {
        BinaryInspectionDialog(
            inspection = inspection,
            onDismiss = viewModel::dismissInspection,
            onRunIfCompatible = if (inspection.runnableInVm) {
                {
                    viewModel.dismissInspection()
                    viewModel.launchProgram(inspection.fileName)
                }
            } else null
        )
    }

    if (uiState.selectedTab != WorkstationTab.APPS) {
        BackHandler {
            viewModel.selectTab(WorkstationTab.APPS)
        }
    }

    Crossfade(
        targetState = uiState.isBootLoading,
        animationSpec = tween(durationMillis = 360),
        label = "boot_crossfade"
    ) { booting ->
        if (booting) {
            BootLoadingScreen()
        } else {
            val navItems = listOf(
                Triple(WorkstationTab.APPS, stringResource(R.string.nav_apps), Icons.Rounded.Apps to Icons.Outlined.Apps),
                Triple(WorkstationTab.MONITOR, stringResource(R.string.nav_monitor), Icons.Rounded.Terminal to Icons.Outlined.Terminal),
                Triple(WorkstationTab.DRIVE, stringResource(R.string.nav_drive), Icons.Rounded.Storage to Icons.Outlined.Storage)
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
                    WorkstationTab.APPS -> MachineScreen(
                        uiState = uiState,
                        onColdReset = viewModel::bootOrResetVm,
                        onOpenMonitor = { viewModel.selectTab(WorkstationTab.MONITOR) },
                        onLaunchProgram = viewModel::launchProgram,
                        onInspectProgram = viewModel::inspectBinaryFile,
                        onInstallFromUri = viewModel::installFromUri,
                        onSetCpuSpeed = viewModel::setCpuSpeed,
                        onToggleScanlines = viewModel::setScanlines,
                        onToggleSpeaker = viewModel::setSpeaker,
                        modifier = Modifier.weight(1f)
                    )
                    WorkstationTab.MONITOR -> ConsoleScreen(
                        uiState = uiState,
                        onSendKey = viewModel::sendKey,
                        onSendChar = viewModel::sendChar,
                        onSendCommand = viewModel::sendDosCommand,
                        onTouchMouse = viewModel::updateTouchMouse,
                        onPauseResume = viewModel::pauseOrResume,
                        onStopProgram = viewModel::stopRunningProgram,
                        onColdReset = viewModel::bootOrResetVm,
                        onToggleInputDeck = viewModel::setGamepadDeck,
                        modifier = Modifier.weight(1f)
                    )
                    WorkstationTab.DRIVE -> DriveScreen(
                        uiState = uiState,
                        onOpenFolder = viewModel::openFolder,
                        onNavigateUp = viewModel::navigateUpFolder,
                        onLaunchFile = viewModel::launchProgram,
                        onInspectFile = viewModel::inspectBinaryFile,
                        onCreateFolder = viewModel::createFolder,
                        onDeleteEntry = viewModel::deleteEntry,
                        onRestoreDefaults = viewModel::restoreBuiltinApps,
                        onInstallFromUri = viewModel::installFromUri,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
            }
        }
    }
}
