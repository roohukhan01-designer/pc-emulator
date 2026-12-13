package com.example.pcvm

import com.example.pcvm.asm.AssembleResult
import com.example.pcvm.asm.X86Assembler
import com.example.pcvm.cpu.StepOutcome
import com.example.pcvm.cpu.X86Cpu
import com.example.pcvm.dos.BinaryLoader
import com.example.pcvm.dos.BuiltinPrograms
import com.example.pcvm.dos.DosBiosKernel
import com.example.pcvm.dos.VirtualDisk
import com.example.pcvm.dos.VirtualFileEntry
import com.example.pcvm.hw.IoPorts
import com.example.pcvm.hw.KeyboardController
import com.example.pcvm.hw.MemoryBus
import com.example.pcvm.hw.PcSpeaker
import com.example.pcvm.hw.VgaAdapter
import java.io.File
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
 * PS/2 Keyboard, PC Speaker, Virtual C:\ Disk, DOS/BIOS Kernel, and DOS Shell.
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
    val assembler = X86Assembler()

    @Volatile
    var powerState: VmPowerState = VmPowerState.POWERED_OFF
        private set

    @Volatile
    var activeProgramName: String = "COMMAND.COM"
        private set

    @Volatile
    var targetIps: Int = 250_000 // ~250k instructions/sec default

    @Volatile
    var statusMessage: String = "VM Powered Off"
        private set

    @Volatile
    var currentIps: Long = 0L
        private set

    private var cpuThread: Thread? = null
    @Volatile
    private var stopWorker = false

    private val shellLine = StringBuilder()

    var onStateChanged: (() -> Unit)? = null

    init {
        cpu.interceptor = kernel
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
        speaker.start()

        shellLine.clear()
        activeProgramName = "COMMAND.COM"
        powerState = VmPowerState.DOS_SHELL
        statusMessage = "Booted PocketPC DOS 5.0 Shell (640K Base RAM)"
        printBootBanner()
        printPrompt()
        onStateChanged?.invoke()
    }

    fun powerOff() {
        stopCpuThread()
        speaker.stop()
        kernel.closeAllFiles()
        powerState = VmPowerState.POWERED_OFF
        statusMessage = "System Powered Off"
        onStateChanged?.invoke()
    }

    fun coldReset() {
        powerOn()
    }

    fun pauseOrResume() {
        when (powerState) {
            VmPowerState.RUNNING_BINARY -> {
                powerState = VmPowerState.PAUSED
                statusMessage = "CPU Paused at %04X:%04X".format(cpu.segs[X86Cpu.CS], cpu.ip)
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

    fun singleStep() {
        if (powerState != VmPowerState.PAUSED && powerState != VmPowerState.HALTED_FAULT) return
        if (cpu.halted) return
        val outcome = cpu.step()
        statusMessage = "Stepped -> %04X:%04X (%s)".format(cpu.segs[X86Cpu.CS], cpu.ip, outcome.name)
        if (outcome == StepOutcome.PROGRAM_EXIT || outcome == StepOutcome.HALTED) {
            returnToDosShell("Program exited (code ${kernel.exitCode})")
        } else if (outcome == StepOutcome.FAULT) {
            powerState = VmPowerState.HALTED_FAULT
            statusMessage = cpu.lastFault ?: "CPU Fault"
        }
        onStateChanged?.invoke()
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

    fun launchFile(fileName: String, args: String = ""): Boolean {
        if (powerState == VmPowerState.POWERED_OFF) {
            powerOn()
        }
        val clean = disk.sanitizeDosName(fileName)
        if (clean.endsWith(".BAT")) {
            val text = disk.readText(clean) ?: return false
            for (line in text.lines()) {
                val cmd = line.trim()
                if (cmd.isNotEmpty() && !cmd.startsWith("@ECHO OFF", ignoreCase = true)) {
                    executeShellCommand(cmd.removePrefix("@"))
                }
            }
            return true
        }

        val bytes = disk.readBytes(clean)
        if (bytes == null) {
            writeShellLine("Bad command or file name: $clean")
            return false
        }

        stopCpuThread()
        mem.reset()
        vga.reset()
        ports.reset()
        keyboard.clear()
        kernel.reset()

        val loadRes = BinaryLoader.loadExecutable(cpu, mem, clean, bytes, args)
        if (!loadRes.ok) {
            powerState = VmPowerState.DOS_SHELL
            writeShellLine(loadRes.message)
            printPrompt()
            onStateChanged?.invoke()
            return false
        }

        activeProgramName = clean
        powerState = VmPowerState.RUNNING_BINARY
        statusMessage = loadRes.message
        startCpuThread()
        onStateChanged?.invoke()
        return true
    }

    fun assembleSource(fileName: String, source: String): AssembleResult {
        val asmName = disk.sanitizeDosName(
            if (fileName.uppercase().endsWith(".ASM")) fileName else "$fileName.ASM"
        )
        disk.writeText(asmName, source)
        val res = assembler.assemble(source)
        if (res.ok) {
            val comName = asmName.removeSuffix(".ASM") + ".COM"
            disk.writeBytes(comName, res.bytes)
        }
        return res
    }

    fun listDiskFiles(): List<VirtualFileEntry> = disk.listFiles()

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

    fun readMemorySlice(segment: Int, offset: Int, length: Int = 128): ByteArray {
        val out = ByteArray(length)
        val base = mem.physAddr(segment, offset)
        for (i in 0 until length) {
            out[i] = mem.read8(base + i).toByte()
        }
        return out
    }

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
                    outcome = cpu.step()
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
                        returnToDosShell("Program finished (exit code ${kernel.exitCode})")
                        break
                    }
                    StepOutcome.FAULT -> {
                        powerState = VmPowerState.HALTED_FAULT
                        statusMessage = cpu.lastFault ?: "CPU Fault"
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

        when (verb) {
            "HELP", "?" -> {
                writeShellLine("PocketPC DOS 5.0 Built-in Commands:", 0x0B)
                writeShellLine("  DIR          List files on C:\\", 0x07)
                writeShellLine("  CLS          Clear screen", 0x07)
                writeShellLine("  VER / MEM    Show OS version & RAM info", 0x07)
                writeShellLine("  TYPE <file>  Display text or ASM file", 0x07)
                writeShellLine("  ASM <file>   Assemble .ASM into .COM", 0x07)
                writeShellLine("  DEL <file>   Delete file from C:\\", 0x07)
                writeShellLine("  <PROGRAM>    Run .COM or .EXE (e.g. SNAKE, PONG, BRICK, PLASMA)", 0x0E)
            }
            "CLS" -> vga.setMode(0x03)
            "VER" -> writeShellLine("PocketPC MS-DOS Compatible Kernel v5.0 (8086/80186 Real Mode)", 0x0A)
            "MEM" -> {
                writeShellLine("Conventional Memory : 640 KB (655,360 bytes)", 0x07)
                writeShellLine("Extended Bus RAM    : 1,024 KB Linear Physical Space", 0x07)
                writeShellLine("Video Adapter       : VGA Mode 03h (Text) / Mode 13h (320x200x256)", 0x07)
            }
            "DATE" -> {
                val fmt = SimpleDateFormat("EEE MM-dd-yyyy", Locale.US).format(Date())
                writeShellLine("Current date is $fmt", 0x07)
            }
            "TIME" -> {
                val fmt = SimpleDateFormat("HH:mm:ss.SS", Locale.US).format(Date())
                writeShellLine("Current time is $fmt", 0x07)
            }
            "ECHO" -> writeShellLine(arg, 0x07)
            "DIR" -> {
                val files = disk.listFiles()
                writeShellLine(" Volume in drive C is POCKETPC", 0x0B)
                writeShellLine(" Directory of C:\\", 0x0B)
                var total = 0L
                for (f in files) {
                    total += f.sizeBytes
                    val attr = if (f.isExecutable) 0x0E else 0x07
                    writeShellLine(String.format(Locale.US, "  %-16s %,10d bytes", f.name, f.sizeBytes), attr)
                }
                writeShellLine(String.format(Locale.US, "  %d file(s), %,d bytes used", files.size, total), 0x0A)
            }
            "TYPE" -> {
                if (arg.isEmpty()) {
                    writeShellLine("Required parameter missing", 0x0C)
                } else {
                    val txt = disk.readText(arg)
                    if (txt == null) {
                        writeShellLine("File not found - $arg", 0x0C)
                    } else {
                        for (line in txt.lines().take(40)) {
                            writeShellLine(line, 0x07)
                        }
                    }
                }
            }
            "DEL", "ERASE" -> {
                if (arg.isEmpty()) {
                    writeShellLine("Required parameter missing", 0x0C)
                } else if (disk.deleteFile(arg)) {
                    writeShellLine("Deleted $arg", 0x0A)
                } else {
                    writeShellLine("File not found - $arg", 0x0C)
                }
            }
            "ASM" -> {
                if (arg.isEmpty()) {
                    writeShellLine("Usage: ASM <FILE.ASM>", 0x0C)
                } else {
                    val src = disk.readText(arg)
                    if (src == null) {
                        writeShellLine("Source not found - $arg", 0x0C)
                    } else {
                        val res = assembleSource(arg, src)
                        if (res.ok) {
                            val outName = disk.sanitizeDosName(arg).removeSuffix(".ASM") + ".COM"
                            writeShellLine("Assembled $outName (${res.bytes.size} bytes) OK.", 0x0A)
                        } else {
                            res.errors.take(6).forEach { writeShellLine(it, 0x0C) }
                        }
                    }
                }
            }
            "RUN" -> {
                if (arg.isNotEmpty()) launchExecutableByName(arg)
                else writeShellLine("Usage: RUN <PROGRAM>", 0x0C)
            }
            else -> launchExecutableByName(verb, arg)
        }
    }

    private fun launchExecutableByName(name: String, args: String = "") {
        val upper = disk.sanitizeDosName(name)
        val candidates = listOf(upper, "$upper.COM", "$upper.EXE", "$upper.BAT")
        val match = candidates.firstOrNull { disk.exists(it) }
        if (match != null) {
            launchFile(match, args)
        } else {
            writeShellLine("Bad command or file name: $name", 0x0C)
        }
    }

    private fun printBootBanner() {
        writeShellLine("PocketPC BIOS v1.04 - 8086/80186 Real-Mode Virtual Hardware", 0x0B)
        writeShellLine("640 KB Conventional RAM OK | VGA 256-Color DAC | PIT Speaker OK", 0x07)
        writeShellLine("Type HELP for commands, DIR for programs, or tap Quick Launch.", 0x0E)
        writeShellLine("")
    }

    private fun printPrompt() {
        writeShellText("C:\\>", 0x0A)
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
