package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.pcvm.ActiveExecutionMode
import com.example.pcvm.CpuRegistersSnapshot
import com.example.pcvm.PcVirtualMachine
import com.example.pcvm.VmPowerState
import com.example.pcvm.data.VmSettings
import com.example.pcvm.data.VmSettingsStore
import com.example.pcvm.dos.BinaryInspection
import com.example.pcvm.dos.BuiltinPrograms
import com.example.pcvm.dos.VirtualFileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

enum class WorkstationTab {
    APPS,
    MONITOR,
    DRIVE
}

data class VmUiState(
    val isBootLoading: Boolean = true,
    val selectedTab: WorkstationTab = WorkstationTab.APPS,
    val powerState: VmPowerState = VmPowerState.POWERED_OFF,
    val activeMode: ActiveExecutionMode = ActiveExecutionMode.REAL_MODE_16,
    val activeProgram: String = "COMMAND.COM",
    val statusMessage: String = "System Standby",
    val registers: CpuRegistersSnapshot = CpuRegistersSnapshot(),
    val frameBitmap: ImageBitmap? = null,
    val frameTick: Long = 0L,
    val currentBrowserDir: String = "",
    val browserEntries: List<VirtualFileEntry> = emptyList(),
    val installedExecutables: List<VirtualFileEntry> = emptyList(),
    val settings: VmSettings = VmSettings(),
    val inspectedBinary: BinaryInspection? = null,
    val bannerMessage: String? = null
)

class VmViewModel(application: Application) : AndroidViewModel(application) {

    val vm = PcVirtualMachine(File(application.filesDir, "vdisk_c"))
    private val settingsStore = VmSettingsStore(application)

    private val _uiState = MutableStateFlow(VmUiState())
    val uiState: StateFlow<VmUiState> = _uiState.asStateFlow()

    private val textBitmap = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
    private val gfxBitmap = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)

    init {
        vm.onStateChanged = { syncVmMetadata() }
        refreshDiskState()
        vm.powerOn()

        viewModelScope.launch {
            delay(1750L)
            _uiState.update { it.copy(isBootLoading = false) }
        }

        viewModelScope.launch {
            settingsStore.settingsFlow.collect { s ->
                vm.targetIps = s.cpuSpeedIps
                vm.setSpeakerEnabled(s.speakerEnabled)
                _uiState.update { it.copy(settings = s) }
            }
        }

        viewModelScope.launch(Dispatchers.Default) {
            var tick = 0L
            while (isActive) {
                val state = vm.powerState
                if (state != VmPowerState.POWERED_OFF) {
                    tick++
                    val mode = vm.vga.videoMode
                    val blinkOn = ((tick / 15L) % 2L) == 0L
                    val bmp = if (mode == 0x13) {
                        val px = vm.vga.renderGraphicsFrame()
                        gfxBitmap.setPixels(px, 0, 320, 0, 0, 320, 200)
                        gfxBitmap
                    } else {
                        val px = vm.vga.renderTextFrame(blinkOn)
                        textBitmap.setPixels(px, 0, 640, 0, 0, 640, 400)
                        textBitmap
                    }
                    _uiState.update {
                        it.copy(
                            powerState = state,
                            activeMode = vm.activeMode,
                            activeProgram = vm.activeProgramName,
                            statusMessage = vm.statusMessage,
                            registers = vm.snapshotRegisters(),
                            frameBitmap = bmp.asImageBitmap(),
                            frameTick = tick
                        )
                    }
                }
                delay(33L)
            }
        }
    }

    private fun syncVmMetadata() {
        val dir = _uiState.value.currentBrowserDir
        _uiState.update {
            it.copy(
                powerState = vm.powerState,
                activeMode = vm.activeMode,
                activeProgram = vm.activeProgramName,
                statusMessage = vm.statusMessage,
                browserEntries = vm.listDiskFiles(dir),
                installedExecutables = vm.listAllExecutables(),
                inspectedBinary = vm.lastRejectedInspection ?: it.inspectedBinary
            )
        }
    }

    fun selectTab(tab: WorkstationTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun bootOrResetVm() {
        vm.coldReset()
        syncVmMetadata()
    }

    fun togglePower() {
        if (vm.powerState == VmPowerState.POWERED_OFF) vm.powerOn() else vm.powerOff()
        syncVmMetadata()
    }

    fun pauseOrResume() {
        vm.pauseOrResume()
        syncVmMetadata()
    }

    fun stopRunningProgram() {
        vm.forceStopToShell()
        syncVmMetadata()
    }

    fun launchProgram(dosPath: String) {
        val res = vm.launchFile(dosPath)
        if (res.ok) {
            _uiState.update {
                it.copy(
                    selectedTab = WorkstationTab.MONITOR,
                    powerState = vm.powerState,
                    activeMode = vm.activeMode,
                    activeProgram = vm.activeProgramName,
                    statusMessage = vm.statusMessage,
                    inspectedBinary = null
                )
            }
        } else if (res.inspection != null) {
            _uiState.update { it.copy(inspectedBinary = res.inspection) }
        } else {
            showBanner(res.message)
        }
    }

    fun inspectBinaryFile(dosPath: String) {
        val info = vm.inspectFile(dosPath)
        if (info != null) {
            _uiState.update { it.copy(inspectedBinary = info) }
        }
    }

    fun dismissInspection() {
        vm.clearRejectedInspection()
        _uiState.update { it.copy(inspectedBinary = null) }
    }

    fun sendDosCommand(command: String) {
        if (vm.powerState == VmPowerState.POWERED_OFF) vm.powerOn()
        if (vm.powerState == VmPowerState.DOS_SHELL) {
            for (c in command) vm.sendChar(c)
            vm.sendChar('\n')
            refreshDiskState()
        } else {
            showBanner("Exit the running program (ESC) before typing DOS commands.")
        }
    }

    fun sendKey(ascii: Int, scanCode: Int) = vm.sendKey(ascii, scanCode)
    fun sendChar(ch: Char) = vm.sendChar(ch)

    fun updateTouchMouse(normX: Float, normY: Float, pressed: Boolean) {
        val mx = (normX.coerceIn(0f, 1f) * 639f).toInt()
        val my = (normY.coerceIn(0f, 1f) * 199f).toInt()
        vm.updateMouse(mx, my, if (pressed) 1 else 0)
    }

    fun setCpuSpeed(ips: Int) {
        viewModelScope.launch { settingsStore.updateCpuSpeed(ips) }
    }

    fun setScanlines(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateScanlines(enabled) }
    }

    fun setSpeaker(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateSpeaker(enabled) }
    }

    fun setGamepadDeck(show: Boolean) {
        viewModelScope.launch { settingsStore.updateGamepadDeck(show) }
    }

    fun refreshDiskState() {
        val dir = _uiState.value.currentBrowserDir
        _uiState.update {
            it.copy(
                browserEntries = vm.listDiskFiles(dir),
                installedExecutables = vm.listAllExecutables()
            )
        }
    }

    fun openFolder(entry: VirtualFileEntry) {
        if (!entry.isDirectory) return
        _uiState.update {
            it.copy(
                currentBrowserDir = entry.relativePath,
                browserEntries = vm.listDiskFiles(entry.relativePath)
            )
        }
    }

    fun navigateUpFolder() {
        val cur = _uiState.value.currentBrowserDir
        if (cur.isEmpty()) return
        val parent = if ('/' in cur) cur.substringBeforeLast('/') else ""
        _uiState.update {
            it.copy(
                currentBrowserDir = parent,
                browserEntries = vm.listDiskFiles(parent)
            )
        }
    }

    fun createFolder(folderName: String) {
        val clean = vm.disk.sanitizeSegment(folderName)
        if (clean.isEmpty()) return
        val cur = _uiState.value.currentBrowserDir
        val path = if (cur.isEmpty()) "C:/$clean" else "C:/$cur/$clean"
        if (vm.disk.makeDir(path)) {
            refreshDiskState()
            showBanner("Created folder $clean")
        }
    }

    fun deleteEntry(entry: VirtualFileEntry) {
        if (vm.disk.deleteFile("C:/${entry.relativePath}")) {
            refreshDiskState()
            showBanner("Removed ${entry.name}")
        }
    }

    fun restoreBuiltinApps() {
        BuiltinPrograms.seedDiskIfNeeded(vm.disk)
        refreshDiskState()
        showBanner("Restored built-in DOS apps & games to C:\\")
    }

    /**
     * Installs a .ZIP archive into C:\APPS\<NAME>\ or imports a single .EXE / .COM / .BAT file
     * into the current folder (and inspects .EXE headers immediately).
     */
    fun installFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resolver = getApplication<Application>().contentResolver
                var displayName = "PROGRAM.EXE"
                resolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) {
                        displayName = cursor.getString(idx) ?: displayName
                    }
                }

                if (displayName.endsWith(".zip", ignoreCase = true)) {
                    val zipRes = resolver.openInputStream(uri)?.use { stream ->
                        vm.installZipPackage(displayName, stream)
                    }
                    refreshDiskState()
                    if (zipRes != null && zipRes.ok) {
                        val firstExe = zipRes.executablesFound.firstOrNull()
                        val msg = if (firstExe != null) {
                            "${zipRes.message}. Found ${zipRes.executablesFound.size} executable(s)."
                        } else {
                            zipRes.message
                        }
                        showBanner(msg)
                        _uiState.update {
                            it.copy(
                                currentBrowserDir = zipRes.folderName,
                                browserEntries = vm.listDiskFiles(zipRes.folderName)
                            )
                        }
                    } else {
                        showBanner(zipRes?.message ?: "Could not open ZIP package.")
                    }
                } else {
                    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes != null && bytes.isNotEmpty()) {
                        val cur = _uiState.value.currentBrowserDir
                        val cleanName = vm.disk.sanitizeSegment(displayName)
                        val destPath = if (cur.isEmpty()) "C:/$cleanName" else "C:/$cur/$cleanName"
                        val saved = vm.disk.writeBytes(destPath, bytes)
                        refreshDiskState()

                        val rel = vm.disk.relativePathOf(saved)
                        val info = vm.inspectFile("C:/$rel")
                        if (info != null) {
                            _uiState.update { it.copy(inspectedBinary = info) }
                        } else {
                            showBanner("Installed ${saved.name} (${bytes.size} bytes) to C:\\")
                        }
                    } else {
                        showBanner("Selected file was empty or unreadable.")
                    }
                }
            } catch (e: Exception) {
                showBanner("Install failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    fun showBanner(msg: String) {
        _uiState.update { it.copy(bannerMessage = msg) }
    }

    fun clearBanner() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        vm.powerOff()
    }
}
