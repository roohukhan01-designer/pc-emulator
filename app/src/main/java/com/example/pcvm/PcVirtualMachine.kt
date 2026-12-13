package com.example.pcvm

import com.example.pcvm.asm.X86Assembler
import com.example.pcvm.cpu.StepOutcome
import com.example.pcvm.cpu.X86Cpu
import com.example.pcvm.cpu32.VirtualMemory32
import com.example.pcvm.cpu32.X86Cpu32
import com.example.pcvm.dos.BinaryInspection
import com.example.pcvm.dos.BinaryLoader
import com.example.pcvm.dos.BuiltinPrograms
import com.example.pcvm.dos.DosBiosKernel
import com.example.pcvm.dos.ExecutableKind
import com.example.pcvm.dos.LoadResult
import com.example.pcvm.dos.VirtualDisk
import com.example.pcvm.dos.VirtualFileEntry
import com.example.pcvm.dos.ZipInstallResult
import com.example.pcvm.hw.IoPorts
import com.example.pcvm.hw.KeyboardController
import com.example.pcvm.hw.MemoryBus
import com.example.pcvm.hw.PcSpeaker
import com.example.pcvm.hw.VgaAdapter
import com.example.pcvm.pe32.Pe32Loader
import com.example.pcvm.pe32.Win32Runtime
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

enum class VmPowerState {
    POWERED_OFF,
    DOS_SHELL,
    RUNNING_BINARY,
    PAUSED,
    HALTED_FAULT
}

enum class ActiveExecutionMode {
    REAL_MODE_16,
    WIN32_PE32
}

data class CpuRegistersSnapshot(
    val ax: Int = 0, val bx: Int = 0, val cx: Int = 0, val dx: Int = 0,
    val si: Int = 0, val di: Int = 0, val bp: Int = 0, val sp: Int = 0,
    val cs: Int = 0, val ds: Int = 0, val es: Int = 0, val ss: Int = 0,
    val ip: Int = 0, val flags: Int = 0,
    val videoMode: Int = 0x03,
    val totalCycles: Long = 0L,
    val ips: Long = 0L
)

/**
 * Full PC Virtual Machine integrating CPU, 1MB RAM, VGA Adapter, PIT/Ports,
 * PS/2 Keyboard, PC Speaker, Hierarchical Virtual C:\ Disk, DOS/BIOS Kernel,
 * .ZIP Package Installer, and PE/MZ Binary Inspector.
 */
class PcVirtualMachine(diskDir: File) {
    val mem = MemoryBus()
    val vga = VgaAdapter(mem)
    val keyboard = KeyboardController()
    val speaker = PcSpeaker()
    val ports = IoPorts(mem, vga, keyboard, speaker)
    val cpu = X86Cpu(mem, ports)
    val disk = VirtualDisk(diskDir)
    val kernel = DosBiosKernel(mem, vga, keyboard, disk)
    val mem32 = VirtualMemory32()
    val cpu32 = X86Cpu32(mem32)
    val win32 = Win32Runtime(mem32, vga, keyboard, disk)
    val assembler = X86Assembler()

    @Volatile
    var powerState: VmPowerState = VmPowerState.POWERED_OFF
        private set

    @Volatile
    var activeMode: ActiveExecutionMode = ActiveExecutionMode.REAL_MODE_16
        private set

    @Volatile
    var activeProgramName: String = "COMMAND.COM"
        private set

    @Volatile
    var targetIps: Int = 250_000

    @Volatile
    var statusMessage: String = "VM Powered Off"
        private set

    @Volatile
    var currentIps: Long = 0L
        private set

    @Volatile
    var lastRejectedInspection: BinaryInspection? = null
        private set

    private var cpuThread: Thread? = null
    @Volatile
    private var stopWorker = false

    private val shellLine = StringBuilder()

    var onStateChanged: (() -> Unit)? = null

    init {
        cpu.interceptor = kernel
        cpu32.thunkHandler = win32
        mem.reset()
        vga.reset()
        ports.reset()
        cpu.reset()
        BuiltinPrograms.seedDiskIfNeeded(disk)
    }

    fun powerOn() {
        stopCpuThread()
        mem.reset()
        vga.reset()
        ports.reset()
        keyboard.clear()
        kernel.reset()
        cpu.reset()
        disk.resetCwd()
        speaker.start()

        shellLine.clear()
        lastRejectedInspection = null
        activeProgramName = "COMMAND.COM"
        powerState = VmPowerState.DOS_SHELL
        statusMessage = "DOS 5.0 Ready (640K Base RAM)"
        printBootBanner()
        printPrompt()
        onStateChanged?.invoke()
    }

    fun powerOff() {
        stopCpuThread()
        speaker.stop()
        kernel.closeAllFiles()
        win32.closeAllFiles()
        powerState = VmPowerState.POWERED_OFF
        statusMessage = "System Powered Off"
        onStateChanged?.invoke()
    }

    fun coldReset() = powerOn()

    fun forceStopToShell() {
        if (powerState == VmPowerState.RUNNING_BINARY || powerState == VmPowerState.PAUSED || powerState == VmPowerState.HALTED_FAULT) {
            stopCpuThread()
            kernel.closeAllFiles()
            win32.closeAllFiles()
            activeMode = ActiveExecutionMode.REAL_MODE_16
            returnToDosShell("Program terminated by user")
        }
    }

    fun pauseOrResume() {
        when (powerState) {
            VmPowerState.RUNNING_BINARY -> {
                powerState = VmPowerState.PAUSED
                statusMessage = if (activeMode == ActiveExecutionMode.WIN32_PE32) {
                    "Paused at 0x%08X".format(cpu32.eip)
                } else {
                    "Paused at %04X:%04X".format(cpu.segs[X86Cpu.CS], cpu.ip)
                }
                onStateChanged?.invoke()
            }
            VmPowerState.PAUSED -> {
                powerState = VmPowerState.RUNNING_BINARY
                statusMessage = "Running $activeProgramName"
                onStateChanged?.invoke()
            }
            else -> {}
        }
    }

    fun setSpeakerEnabled(enabled: Boolean) {
        speaker.enabled = enabled
    }

    fun sendKey(ascii: Int, scanCode: Int) {
        if (powerState == VmPowerState.DOS_SHELL) {
            handleShellKey(ascii, scanCode)
        } else if (powerState == VmPowerState.RUNNING_BINARY) {
            keyboard.enqueueKey(ascii, scanCode)
        }
    }

    fun sendChar(ch: Char) {
        if (powerState == VmPowerState.DOS_SHELL) {
            when (ch) {
                '\n', '\r' -> handleShellKey(0x0D, KeyboardController.SCAN_ENTER)
                '\b' -> handleShellKey(0x08, KeyboardController.SCAN_BACKSPACE)
                else -> handleShellKey(ch.code, KeyboardController.letterScan(ch.uppercaseChar()))
            }
        } else if (powerState == VmPowerState.RUNNING_BINARY) {
            keyboard.enqueueChar(ch)
        }
    }

    fun updateMouse(x640: Int, y200: Int, buttons: Int) {
        kernel.mouseX = x640.coerceIn(0, 639)
        kernel.mouseY = y200.coerceIn(0, 199)
        kernel.mouseButtons = buttons
    }

    fun inspectFile(dosPath: String): BinaryInspection? {
        val bytes = disk.readBytes(dosPath) ?: return null
        return BinaryLoader.inspectBinary(dosPath, bytes)
    }

    fun installZipPackage(archiveName: String, input: InputStream): ZipInstallResult {
        val res = disk.installZipArchive(archiveName, input)
        onStateChanged?.invoke()
        return res
    }

    fun clearRejectedInspection() {
        lastRejectedInspection = null
    }

    fun launchFile(dosPath: String, args: String = ""): LoadResult {
        if (powerState == VmPowerState.POWERED_OFF) {
            powerOn()
        }
        val cleanPath = dosPath.trim()
        val upper = cleanPath.uppercase()
        if (upper.endsWith(".BAT")) {
            val text = disk.readText(cleanPath)
                ?: return LoadResult(false, "BAT", 0, 0, "Batch file not found: $cleanPath")
            for (line in text.lines()) {
                val cmd = line.trim()
                if (cmd.isNotEmpty() && !cmd.startsWith("@ECHO OFF", ignoreCase = true)) {
                    executeShellCommand(cmd.removePrefix("@"))
                }
            }
            return LoadResult(true, "BAT", 0, 0, "Executed $cleanPath")
        }

        val bytes = disk.readBytes(cleanPath)
            ?: return LoadResult(false, "NONE", 0, 0, "File not found: $cleanPath")

        // Switch DOS working directory to the executable's parent folder if nested
        val resolved = disk.resolveFile(cleanPath)
        val parentRel = resolved.parentFile?.let { disk.relativePathOf(it) } ?: ""
        if (parentRel.isNotEmpty() && parentRel != ".") {
            disk.changeDir("C:/$parentRel")
        }

        val inspection = BinaryLoader.inspectBinary(resolved.name, bytes)
        if (!inspection.runnableInVm) {
            lastRejectedInspection = inspection
            statusMessage = inspection.kindLabel
            onStateChanged?.invoke()
            return LoadResult(false, inspection.kindLabel, 0, 0, inspection.summary, inspection)
        }

        stopCpuThread()
        mem.reset()
        vga.reset()
        ports.reset()
        keyboard.clear()
        kernel.reset()
        win32.closeAllFiles()

        val loadRes = if (inspection.kind == ExecutableKind.WINDOWS_PE32) {
            activeMode = ActiveExecutionMode.WIN32_PE32
            writeShellLine("Loading 32-bit PE32 subsystem for ${resolved.name}...", 0x0B)
            Pe32Loader.loadPe32(cpu32, mem32, win32, resolved.name, bytes, args, inspection)
        } else {
            activeMode = ActiveExecutionMode.REAL_MODE_16
            BinaryLoader.loadExecutable(cpu, mem, resolved.name, bytes, args)
        }

        if (!loadRes.ok) {
            activeMode = ActiveExecutionMode.REAL_MODE_16
            powerState = VmPowerState.DOS_SHELL
            writeShellLine(loadRes.message, 0x0C)
            printPrompt()
            onStateChanged?.invoke()
            return loadRes
        }

        lastRejectedInspection = null
        activeProgramName = resolved.name
        powerState = VmPowerState.RUNNING_BINARY
        statusMessage = loadRes.message
        startCpuThread()
        onStateChanged?.invoke()
        return loadRes
    }

    fun listDiskFiles(relDir: String = disk.currentRelDir): List<VirtualFileEntry> =
        disk.listFiles(relDir)

    fun listAllExecutables(): List<VirtualFileEntry> =
        disk.listAllExecutables()

    fun snapshotRegisters(): CpuRegistersSnapshot = CpuRegistersSnapshot(
        ax = cpu.regs[X86Cpu.AX],
        bx = cpu.regs[X86Cpu.BX],
        cx = cpu.regs[X86Cpu.CX],
        dx = cpu.regs[X86Cpu.DX],
        si = cpu.regs[X86Cpu.SI],
        di = cpu.regs[X86Cpu.DI],
        bp = cpu.regs[X86Cpu.BP],
        sp = cpu.regs[X86Cpu.SP],
        cs = cpu.segs[X86Cpu.CS],
        ds = cpu.segs[X86Cpu.DS],
        es = cpu.segs[X86Cpu.ES],
        ss = cpu.segs[X86Cpu.SS],
        ip = cpu.ip,
        flags = cpu.flags,
        videoMode = vga.videoMode,
        totalCycles = cpu.totalCycles,
        ips = currentIps
    )

    private fun startCpuThread() {
        stopWorker = false
        cpuThread = thread(start = true, isDaemon = true, name = "PocketPC-x86-CPU") {
            var lastIpsTime = System.nanoTime()
            var cyclesSinceSample = 0L

            while (!stopWorker) {
                if (powerState == VmPowerState.PAUSED) {
                    Thread.sleep(20)
                    continue
                }
                if (powerState != VmPowerState.RUNNING_BINARY) break

                val sliceTarget = (targetIps / 60).coerceIn(500, 30_000)
                val frameStart = System.nanoTime()
                var outcome = StepOutcome.OK
                var stepsDone = 0

                while (stepsDone < sliceTarget && !stopWorker && powerState == VmPowerState.RUNNING_BINARY) {
                    outcome = if (activeMode == ActiveExecutionMode.WIN32_PE32) cpu32.step() else cpu.step()
                    stepsDone++
                    cyclesSinceSample++
                    if (outcome != StepOutcome.OK) break
                }

                val now = System.nanoTime()
                if (now - lastIpsTime >= 500_000_000L) {
                    val elapsedSec = (now - lastIpsTime) / 1_000_000_000.0
                    currentIps = (cyclesSinceSample / elapsedSec).toLong()
                    cyclesSinceSample = 0L
                    lastIpsTime = now
                }

                when (outcome) {
                    StepOutcome.WAIT_FOR_KEY -> Thread.sleep(10)
                    StepOutcome.PROGRAM_EXIT, StepOutcome.HALTED -> {
                        val code = if (activeMode == ActiveExecutionMode.WIN32_PE32) win32.exitCode else kernel.exitCode
                        val prefix = if (activeMode == ActiveExecutionMode.WIN32_PE32) "Win32 program" else "Program"
                        activeMode = ActiveExecutionMode.REAL_MODE_16
                        returnToDosShell("$prefix finished (exit code $code)")
                        break
                    }
                    StepOutcome.FAULT -> {
                        val faultMsg = if (activeMode == ActiveExecutionMode.WIN32_PE32) {
                            cpu32.lastFault ?: "Win32 CPU Fault"
                        } else {
                            cpu.lastFault ?: "CPU Fault"
                        }
                        writeShellLine("")
                        writeShellLine("[Stopped] $faultMsg", 0x0C)
                        activeMode = ActiveExecutionMode.REAL_MODE_16
                        powerState = VmPowerState.HALTED_FAULT
                        statusMessage = faultMsg
                        onStateChanged?.invoke()
                        break
                    }
                    StepOutcome.OK -> {
                        val elapsedMs = (System.nanoTime() - frameStart) / 1_000_000L
                        val sleepMs = (16L - elapsedMs).coerceIn(0L, 16L)
                        if (sleepMs > 0) Thread.sleep(sleepMs)
                    }
                }
            }
            currentIps = 0L
        }
    }

    private fun stopCpuThread() {
        stopWorker = true
        val t = cpuThread
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.interrupt()
                t.join(300)
            } catch (_: Throwable) {
            }
        }
        cpuThread = null
        currentIps = 0L
    }

    private fun returnToDosShell(reason: String) {
        speaker.setGate(0)
        if (vga.videoMode != 0x03) {
            vga.setMode(0x03)
        }
        activeProgramName = "COMMAND.COM"
        powerState = VmPowerState.DOS_SHELL
        statusMessage = reason
        writeShellLine("")
        writeShellLine("[$reason]")
        printPrompt()
        onStateChanged?.invoke()
    }

    private fun handleShellKey(ascii: Int, scanCode: Int) {
        when {
            ascii == 0x0D -> {
                vga.teletypeOutput(0x0D, 0x07)
                vga.teletypeOutput(0x0A, 0x07)
                val cmd = shellLine.toString().trim()
                shellLine.clear()
                executeShellCommand(cmd)
                if (powerState == VmPowerState.DOS_SHELL) {
                    printPrompt()
                }
            }
            ascii == 0x08 -> {
                if (shellLine.isNotEmpty()) {
                    shellLine.deleteCharAt(shellLine.length - 1)
                    vga.teletypeOutput(0x08, 0x07)
                    vga.teletypeOutput(' '.code, 0x07)
                    vga.teletypeOutput(0x08, 0x07)
                }
            }
            ascii in 0x20..0x7E -> {
                shellLine.append(ascii.toChar())
                vga.teletypeOutput(ascii, 0x0A)
            }
            scanCode == KeyboardController.SCAN_ESC -> {
                while (shellLine.isNotEmpty()) {
                    shellLine.deleteCharAt(shellLine.length - 1)
                    vga.teletypeOutput(0x08, 0x07)
                    vga.teletypeOutput(' '.code, 0x07)
                    vga.teletypeOutput(0x08, 0x07)
                }
            }
        }
    }

    fun executeShellCommand(rawCmd: String) {
        val cmd = rawCmd.trim()
        if (cmd.isEmpty()) return
        val parts = cmd.split(Regex("\\s+"), limit = 2)
        val verb = parts[0].uppercase()
        val arg = if (parts.size > 1) parts[1].trim() else ""

        when {
            verb == "HELP" || verb == "?" -> {
                writeShellLine("PocketPC MS-DOS Commands:", 0x0B)
                writeShellLine("  DIR            List files & folders", 0x07)
                writeShellLine("  CD <dir>       Change directory (CD .., CD \\)", 0x07)
                writeShellLine("  MD / RD <dir>  Create or remove folder", 0x07)
                writeShellLine("  CLS / VER      Clear screen / DOS version", 0x07)
                writeShellLine("  TYPE <file>    View text file", 0x07)
                writeShellLine("  DEL <file>     Delete file", 0x07)
                writeShellLine("  <PROGRAM>      Launch .COM or 16-bit .EXE", 0x0E)
            }
            verb == "CLS" -> vga.setMode(0x03)
            verb == "VER" -> writeShellLine("PocketPC MS-DOS 5.0 (8086/80186 Real Mode)", 0x0A)
            verb == "MEM" -> {
                writeShellLine("Conventional Memory : 640 KB", 0x07)
                writeShellLine("Video Mode          : VGA 03h / Mode 13h (320x200x256)", 0x07)
            }
            verb == "CD" || verb == "CHDIR" -> {
                if (arg.isEmpty()) {
                    writeShellLine(disk.currentDosPrompt().removeSuffix(">"), 0x07)
                } else if (!disk.changeDir(arg)) {
                    writeShellLine("Invalid directory: $arg", 0x0C)
                }
            }
            verb.startsWith("CD..") -> disk.changeDir("..")
            verb == "MD" || verb == "MKDIR" -> {
                if (arg.isEmpty() || !disk.makeDir(arg)) writeShellLine("Unable to create directory", 0x0C)
            }
            verb == "RD" || verb == "RMDIR" -> {
                if (arg.isEmpty() || !disk.removeDir(arg)) writeShellLine("Unable to remove directory", 0x0C)
            }
            verb == "DATE" -> writeShellLine("Current date is ${SimpleDateFormat("EEE MM-dd-yyyy", Locale.US).format(Date())}", 0x07)
            verb == "TIME" -> writeShellLine("Current time is ${SimpleDateFormat("HH:mm:ss.SS", Locale.US).format(Date())}", 0x07)
            verb == "ECHO" -> writeShellLine(arg, 0x07)
            verb == "DIR" -> {
                val files = disk.listFiles()
                writeShellLine(" Directory of ${disk.currentDosPrompt().removeSuffix(">")}", 0x0B)
                var total = 0L
                for (f in files) {
                    if (f.isDirectory) {
                        writeShellLine(String.format(Locale.US, "  %-16s <DIR>", f.name), 0x0B)
                    } else {
                        total += f.sizeBytes
                        val attr = if (f.isExecutable) 0x0E else 0x07
                        writeShellLine(String.format(Locale.US, "  %-16s %,10d bytes", f.name, f.sizeBytes), attr)
                    }
                }
                writeShellLine(String.format(Locale.US, "  %d item(s), %,d bytes", files.size, total), 0x0A)
            }
            verb == "TYPE" -> {
                val txt = if (arg.isNotEmpty()) disk.readText(arg) else null
                if (txt == null) writeShellLine("File not found - $arg", 0x0C)
                else txt.lines().take(40).forEach { writeShellLine(it, 0x07) }
            }
            verb == "DEL" || verb == "ERASE" -> {
                if (arg.isNotEmpty() && disk.deleteFile(arg)) writeShellLine("Deleted $arg", 0x0A)
                else writeShellLine("File not found - $arg", 0x0C)
            }
            verb == "RUN" -> {
                if (arg.isNotEmpty()) launchExecutableByName(arg)
                else writeShellLine("Usage: RUN <PROGRAM>", 0x0C)
            }
            else -> launchExecutableByName(verb, arg)
        }
    }

    private fun launchExecutableByName(name: String, args: String = "") {
        val candidates = listOf(name, "$name.COM", "$name.EXE", "$name.BAT")
        val match = candidates.firstOrNull { disk.exists(it) }
        if (match != null) {
            val res = launchFile(match, args)
            if (!res.ok) {
                writeShellLine(res.message, 0x0C)
            }
        } else {
            writeShellLine("Bad command or file name: $name", 0x0C)
        }
    }

    private fun printBootBanner() {
        writeShellLine("PocketPC DOS 5.0 Environment Ready", 0x0B)
        writeShellLine("640 KB Base RAM | VGA 256-Color | Drive C:\\ Mounted", 0x07)
        writeShellLine("Type DIR to list files, or launch apps from the Apps tab.", 0x0E)
        writeShellLine("")
    }

    private fun printPrompt() {
        writeShellText(disk.currentDosPrompt(), 0x0A)
    }

    private fun writeShellLine(line: String, attr: Int = 0x07) {
        writeShellText(line, attr)
        vga.teletypeOutput(0x0D, attr)
        vga.teletypeOutput(0x0A, attr)
    }

    private fun writeShellText(text: String, attr: Int = 0x07) {
        for (ch in text) {
            if (ch == '\n') {
                vga.teletypeOutput(0x0D, attr)
                vga.teletypeOutput(0x0A, attr)
            } else if (ch != '\r') {
                vga.teletypeOutput(ch.code, attr)
            }
        }
    }
}
