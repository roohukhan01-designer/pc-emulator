package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.pcvm.CpuRegistersSnapshot
import com.example.pcvm.PcVirtualMachine
import com.example.pcvm.VmPowerState
import com.example.pcvm.data.VmSettings
import com.example.pcvm.data.VmSettingsStore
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
    MACHINE,
    CONSOLE,
    DRIVE,
    STUDIO
}

data class VmUiState(
    val selectedTab: WorkstationTab = WorkstationTab.MACHINE,
    val powerState: VmPowerState = VmPowerState.POWERED_OFF,
    val activeProgram: String = "COMMAND.COM",
    val statusMessage: String = "System Standby",
    val registers: CpuRegistersSnapshot = CpuRegistersSnapshot(),
    val memoryDump: String = "",
    val frameBitmap: ImageBitmap? = null,
    val frameWidth: Int = 640,
    val frameHeight: Int = 400,
    val frameTick: Long = 0L,
    val diskFiles: List<VirtualFileEntry> = emptyList(),
    val settings: VmSettings = VmSettings(),
    val showDebugger: Boolean = false,
    val studioFileName: String = "CUSTOM.ASM",
    val studioSource: String = DEFAULT_STUDIO_ASM,
    val studioOutputLog: String = "Ready to assemble 16-bit x86 code to .COM.",
    val studioLastCompiledCom: String? = null,
    val bannerMessage: String? = null
) {
    companion object {
        val DEFAULT_STUDIO_ASM = """
            ; PocketPC x86 Studio - Editable .COM Program
            ORG 100h
            MOV AX, 0003h
            INT 10h
            MOV DX, hello_msg
            MOV AH, 09h
            INT 21h
            MOV AH, 00h
            INT 16h
            INT 20h
            hello_msg DB 'Compiled right inside PocketPC x86 Studio!', 13, 10
                      DB 'Press any key to exit...', 13, 10, '${'$'}'
        """.trimIndent()
    }
}

class VmViewModel(application: Application) : AndroidViewModel(application) {

    val vm = PcVirtualMachine(File(application.filesDir, "vdisk_c"))
    private val settingsStore = VmSettingsStore(application)

    private val _uiState = MutableStateFlow(VmUiState())
    val uiState: StateFlow<VmUiState> = _uiState.asStateFlow()

    private val textBitmap = Bitmap.createBitmap(640, 400, Bitmap.Config.ARGB_8888)
    private val gfxBitmap = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)

    init {
        vm.onStateChanged = { syncVmMetadata() }
        refreshDiskFiles()
        vm.powerOn()

        viewModelScope.launch {
            settingsStore.settingsFlow.collect { s ->
                vm.targetIps = s.cpuSpeedIps
                vm.setSpeakerEnabled(s.speakerEnabled)
                _uiState.update { it.copy(settings = s) }
            }
        }

        // 30 FPS VGA frame & telemetry loop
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
                    val regs = vm.snapshotRegisters()
                    val dump = if (_uiState.value.showDebugger) {
                        formatHexDump(regs.cs, (regs.ip - 16).coerceAtLeast(0))
                    } else {
                        _uiState.value.memoryDump
                    }
                    _uiState.update {
                        it.copy(
                            powerState = state,
                            activeProgram = vm.activeProgramName,
                            statusMessage = vm.statusMessage,
                            registers = regs,
                            memoryDump = dump,
                            frameBitmap = bmp.asImageBitmap(),
                            frameWidth = if (mode == 0x13) 320 else 640,
                            frameHeight = if (mode == 0x13) 200 else 400,
                            frameTick = tick
                        )
                    }
                }
                delay(33L)
            }
        }
    }

    private fun syncVmMetadata() {
        _uiState.update {
            it.copy(
                powerState = vm.powerState,
                activeProgram = vm.activeProgramName,
                statusMessage = vm.statusMessage,
                diskFiles = vm.listDiskFiles()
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
        if (vm.powerState == VmPowerState.POWERED_OFF) {
            vm.powerOn()
        } else {
            vm.powerOff()
        }
        syncVmMetadata()
    }

    fun pauseOrResume() {
        vm.pauseOrResume()
        syncVmMetadata()
    }

    fun singleStep() {
        vm.singleStep()
        _uiState.update {
            val regs = vm.snapshotRegisters()
            it.copy(
                powerState = vm.powerState,
                statusMessage = vm.statusMessage,
                registers = regs,
                memoryDump = formatHexDump(regs.cs, (regs.ip - 16).coerceAtLeast(0))
            )
        }
    }

    fun toggleDebugger() {
        _uiState.update { cur ->
            val next = !cur.showDebugger
            val regs = vm.snapshotRegisters()
            cur.copy(
                showDebugger = next,
                memoryDump = if (next) formatHexDump(regs.cs, (regs.ip - 16).coerceAtLeast(0)) else cur.memoryDump
            )
        }
    }

    fun launchProgram(fileName: String) {
        val ok = vm.launchFile(fileName)
        if (ok) {
            _uiState.update {
                it.copy(
                    selectedTab = WorkstationTab.CONSOLE,
                    powerState = vm.powerState,
                    activeProgram = vm.activeProgramName,
                    statusMessage = vm.statusMessage
                )
            }
        } else {
            showBanner("Could not launch $fileName")
        }
    }

    fun sendDosCommand(command: String) {
        if (vm.powerState == VmPowerState.POWERED_OFF) vm.powerOn()
        if (vm.powerState == VmPowerState.DOS_SHELL) {
            for (c in command) vm.sendChar(c)
            vm.sendChar('\n')
        } else {
            showBanner("Switch to DOS shell (exit current app) before running shell commands.")
        }
    }

    fun sendKey(ascii: Int, scanCode: Int) {
        vm.sendKey(ascii, scanCode)
    }

    fun sendChar(ch: Char) {
        vm.sendChar(ch)
    }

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

    fun refreshDiskFiles() {
        _uiState.update { it.copy(diskFiles = vm.listDiskFiles()) }
    }

    fun deleteDiskFile(name: String) {
        if (vm.disk.deleteFile(name)) {
            refreshDiskFiles()
            showBanner("Deleted $name from C:\\")
        }
    }

    fun restoreBuiltinApps() {
        BuiltinPrograms.seedDiskIfNeeded(vm.disk)
        refreshDiskFiles()
        showBanner("Restored built-in PC apps & games to C:\\")
    }

    fun importFileFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resolver = getApplication<Application>().contentResolver
                var displayName = "IMPORTED.COM"
                resolver.query(uri, null, null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) {
                        displayName = cursor.getString(idx) ?: displayName
                    }
                }
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    val saved = vm.disk.writeBytes(displayName, bytes)
                    refreshDiskFiles()
                    showBanner("Imported ${saved.name} (${bytes.size} bytes) to C:\\")
                } else {
                    showBanner("Selected file was empty or unreadable.")
                }
            } catch (e: Exception) {
                showBanner("Import failed: ${e.message ?: "Unknown error"}")
            }
        }
    }

    fun openInStudio(fileName: String) {
        val text = vm.disk.readText(fileName) ?: return
        _uiState.update {
            it.copy(
                selectedTab = WorkstationTab.STUDIO,
                studioFileName = fileName,
                studioSource = text,
                studioOutputLog = "Loaded $fileName (${text.length} chars) from C:\\"
            )
        }
    }

    fun updateStudioFileName(name: String) {
        _uiState.update { it.copy(studioFileName = name) }
    }

    fun updateStudioSource(source: String) {
        _uiState.update { it.copy(studioSource = source) }
    }

    fun assembleStudioProgram(andRun: Boolean) {
        val state = _uiState.value
        val fileName = state.studioFileName.ifBlank { "CUSTOM.ASM" }
        val res = vm.assembleSource(fileName, state.studioSource)
        refreshDiskFiles()
        if (res.ok) {
            val comName = vm.disk.sanitizeDosName(fileName).removeSuffix(".ASM") + ".COM"
            val labelSummary = if (res.labels.isEmpty()) "" else
                "\nSymbols: " + res.labels.entries.take(8).joinToString(", ") { "${it.key}=%04Xh".format(it.value) }
            _uiState.update {
                it.copy(
                    studioLastCompiledCom = comName,
                    studioOutputLog = "SUCCESS: Assembled $comName (${res.bytes.size} bytes, ORG %04Xh)$labelSummary".format(res.origin)
                )
            }
            if (andRun) {
                launchProgram(comName)
            }
        } else {
            _uiState.update {
                it.copy(
                    studioLastCompiledCom = null,
                    studioOutputLog = "ASSEMBLE ERROR:\n" + res.errors.joinToString("\n")
                )
            }
        }
    }

    fun showBanner(msg: String) {
        _uiState.update { it.copy(bannerMessage = msg) }
    }

    fun clearBanner() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    private fun formatHexDump(seg: Int, startOff: Int): String {
        val off = startOff and 0xFFF0
        val bytes = vm.readMemorySlice(seg, off, 64)
        val sb = StringBuilder()
        for (row in 0 until 4) {
            val rowOff = (off + row * 16) and 0xFFFF
            sb.append(String.format("%04X:%04X  ", seg, rowOff))
            for (c in 0 until 16) {
                val b = bytes[row * 16 + c].toInt() and 0xFF
                sb.append(String.format("%02X ", b))
            }
            sb.append(" ")
            for (c in 0 until 16) {
                val b = bytes[row * 16 + c].toInt() and 0xFF
                sb.append(if (b in 0x20..0x7E) b.toChar() else '.')
            }
            if (row < 3) sb.append('\n')
        }
        return sb.toString()
    }

    override fun onCleared() {
        super.onCleared()
        vm.powerOff()
    }
}
