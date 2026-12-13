package com.example.pcvm.dos

import com.example.pcvm.cpu.IntOutcome
import com.example.pcvm.cpu.InterruptInterceptor
import com.example.pcvm.cpu.X86Cpu
import com.example.pcvm.hw.KeyboardController
import com.example.pcvm.hw.MemoryBus
import com.example.pcvm.hw.VgaAdapter
import java.io.RandomAccessFile
import java.util.Calendar

/**
 * Emulates PC BIOS (INT 10h/16h/1Ah), Microsoft Mouse (INT 33h),
 * and MS-DOS 5.0 Kernel syscalls (INT 20h/21h) including directories,
 * IOCTL, memory blocks, and file handles on VirtualDisk C:\.
 */
class DosBiosKernel(
    private val mem: MemoryBus,
    private val vga: VgaAdapter,
    private val keyboard: KeyboardController,
    private val disk: VirtualDisk
) : InterruptInterceptor {

    var exitCode: Int = 0
        private set

    var onStdoutChar: ((Char) -> Unit)? = null

    @Volatile var mouseX: Int = 320
    @Volatile var mouseY: Int = 100
    @Volatile var mouseButtons: Int = 0

    private val openFiles = mutableMapOf<Int, RandomAccessFile>()
    private var nextHandle = 5
    private var pspSeg = 0x1000
    private var dtaSeg = 0x1000
    private var dtaOff = 0x0080
    private var nextFreeSegment = 0x3000

    private var findResults: List<VirtualFileEntry> = emptyList()
    private var findIndex = 0

    private var lineBufferActive = false
    private val lineInput = StringBuilder()

    private var startMillis = System.currentTimeMillis()

    fun reset(pspSegment: Int = 0x1000) {
        closeAllFiles()
        exitCode = 0
        pspSeg = pspSegment
        dtaSeg = pspSegment
        dtaOff = 0x0080
        nextFreeSegment = 0x3000
        findResults = emptyList()
        findIndex = 0
        lineBufferActive = false
        lineInput.clear()
        startMillis = System.currentTimeMillis()
    }

    fun closeAllFiles() {
        openFiles.values.forEach {
            try {
                it.close()
            } catch (_: Throwable) {
            }
        }
        openFiles.clear()
        nextHandle = 5
    }

    private fun outChar(ch: Int, attr: Int = 0x07) {
        vga.teletypeOutput(ch, attr)
        onStdoutChar?.invoke((ch and 0xFF).toChar())
    }

    override fun handleInterrupt(cpu: X86Cpu, intNum: Int): IntOutcome {
        return when (intNum) {
            0x10 -> handleInt10(cpu)
            0x16 -> handleInt16(cpu)
            0x1A -> handleInt1A(cpu)
            0x20 -> {
                exitCode = 0
                IntOutcome.PROGRAM_EXIT
            }
            0x21 -> handleInt21(cpu)
            0x33 -> handleInt33(cpu)
            else -> IntOutcome.UNHANDLED
        }
    }

    private fun handleInt10(cpu: X86Cpu): IntOutcome {
        val ah = cpu.getReg8(4)
        val al = cpu.getReg8(0)
        when (ah) {
            0x00 -> vga.setMode(al)
            0x01 -> vga.cursorVisible = (cpu.getReg8(5) and 0x20) == 0
            0x02 -> {
                vga.cursorRow = cpu.getReg8(6).coerceIn(0, 24)
                vga.cursorCol = cpu.getReg8(2).coerceIn(0, 79)
                vga.syncBdaCursor()
                mem.textDirty = true
            }
            0x03 -> {
                cpu.setReg8(6, vga.cursorRow)
                cpu.setReg8(2, vga.cursorCol)
                cpu.setReg16(X86Cpu.CX, 0x0607)
            }
            0x05 -> {}
            0x06 -> vga.scrollUp(
                lines = al,
                attr = cpu.getReg8(7),
                top = cpu.getReg8(5).coerceIn(0, 24),
                left = cpu.getReg8(1).coerceIn(0, 79),
                bottom = cpu.getReg8(6).coerceIn(0, 24),
                right = cpu.getReg8(2).coerceIn(0, 79)
            )
            0x07 -> vga.scrollDown(
                lines = al,
                attr = cpu.getReg8(7),
                top = cpu.getReg8(5).coerceIn(0, 24),
                left = cpu.getReg8(1).coerceIn(0, 79),
                bottom = cpu.getReg8(6).coerceIn(0, 24),
                right = cpu.getReg8(2).coerceIn(0, 79)
            )
            0x08 -> {
                val addr = 0xB8000 + (vga.cursorRow * 80 + vga.cursorCol) * 2
                cpu.setReg8(0, mem.read8(addr))
                cpu.setReg8(4, mem.read8(addr + 1))
            }
            0x09, 0x0A -> {
                val count = cpu.getReg16(X86Cpu.CX)
                val bl = cpu.getReg8(7)
                val pos = vga.cursorRow * 80 + vga.cursorCol
                for (i in 0 until count) {
                    val cell = 0xB8000 + ((pos + i) % (80 * 25)) * 2
                    mem.write8(cell, al)
                    if (ah == 0x09) mem.write8(cell + 1, bl)
                }
                mem.textDirty = true
            }
            0x0C -> if (vga.videoMode == 0x13) {
                val x = cpu.getReg16(X86Cpu.CX)
                val y = cpu.getReg16(X86Cpu.DX)
                if (x in 0 until 320 && y in 0 until 200) {
                    mem.write8(0xA0000 + y * 320 + x, al)
                }
            }
            0x0D -> if (vga.videoMode == 0x13) {
                val x = cpu.getReg16(X86Cpu.CX)
                val y = cpu.getReg16(X86Cpu.DX)
                val c = if (x in 0 until 320 && y in 0 until 200) mem.read8(0xA0000 + y * 320 + x) else 0
                cpu.setReg8(0, c)
            }
            0x0E -> {
                val bl = cpu.getReg8(7)
                outChar(al, if (bl == 0) 0x07 else bl)
            }
            0x0F -> {
                cpu.setReg8(0, vga.videoMode)
                cpu.setReg8(4, if (vga.videoMode == 0x13) 40 else 80)
                cpu.setReg8(7, 0)
            }
            0x10 -> when (al) {
                0x10 -> {
                    val bx = cpu.getReg16(X86Cpu.BX) and 0xFF
                    vga.writeDacWriteIndex(bx)
                    vga.writeDacData(cpu.getReg8(6))
                    vga.writeDacData(cpu.getReg8(5))
                    vga.writeDacData(cpu.getReg8(1))
                }
                0x12 -> {
                    val start = cpu.getReg16(X86Cpu.BX) and 0xFF
                    val count = cpu.getReg16(X86Cpu.CX)
                    val es = cpu.segs[X86Cpu.ES]
                    val dx = cpu.getReg16(X86Cpu.DX)
                    vga.writeDacWriteIndex(start)
                    for (i in 0 until count * 3) {
                        vga.writeDacData(mem.read8(es, (dx + i) and 0xFFFF))
                    }
                }
            }
            0x13 -> {
                val len = cpu.getReg16(X86Cpu.CX)
                val row = cpu.getReg8(6).coerceIn(0, 24)
                val col = cpu.getReg8(2).coerceIn(0, 79)
                val attr = cpu.getReg8(7)
                val es = cpu.segs[X86Cpu.ES]
                var bp = cpu.getReg16(X86Cpu.BP)
                vga.cursorRow = row
                vga.cursorCol = col
                for (i in 0 until len) {
                    val ch = mem.read8(es, bp)
                    bp = (bp + 1) and 0xFFFF
                    if ((al and 0x02) != 0) {
                        val a = mem.read8(es, bp)
                        bp = (bp + 1) and 0xFFFF
                        outChar(ch, a)
                    } else {
                        outChar(ch, attr)
                    }
                }
            }
        }
        return IntOutcome.HANDLED
    }

    private fun handleInt16(cpu: X86Cpu): IntOutcome {
        val ah = cpu.getReg8(4)
        return when (ah) {
            0x00, 0x10 -> {
                val key = keyboard.pollKey() ?: return IntOutcome.WAIT_FOR_KEY
                cpu.setReg8(0, key.ascii)
                cpu.setReg8(4, key.scanCode)
                IntOutcome.HANDLED
            }
            0x01, 0x11 -> {
                val key = keyboard.peekKey()
                if (key == null) {
                    cpu.setFlag(X86Cpu.FLAG_ZF, true)
                } else {
                    cpu.setFlag(X86Cpu.FLAG_ZF, false)
                    cpu.setReg8(0, key.ascii)
                    cpu.setReg8(4, key.scanCode)
                }
                IntOutcome.HANDLED
            }
            0x02, 0x12 -> {
                cpu.setReg8(0, keyboard.shiftFlags)
                IntOutcome.HANDLED
            }
            else -> IntOutcome.HANDLED
        }
    }

    private fun handleInt1A(cpu: X86Cpu): IntOutcome {
        val ah = cpu.getReg8(4)
        val cal = Calendar.getInstance()
        when (ah) {
            0x00 -> {
                val elapsedMs = System.currentTimeMillis() - startMillis
                val ticks = ((elapsedMs * 18206L) / 1_000_000L).toInt()
                cpu.setReg16(X86Cpu.CX, (ticks ushr 16) and 0xFFFF)
                cpu.setReg16(X86Cpu.DX, ticks and 0xFFFF)
                cpu.setReg8(0, 0)
                mem.write16(0x046C, ticks and 0xFFFF)
                mem.write16(0x046E, (ticks ushr 16) and 0xFFFF)
            }
            0x02 -> {
                cpu.setReg8(5, toBcd(cal.get(Calendar.HOUR_OF_DAY)))
                cpu.setReg8(1, toBcd(cal.get(Calendar.MINUTE)))
                cpu.setReg8(6, toBcd(cal.get(Calendar.SECOND)))
                cpu.setReg8(2, 0)
                cpu.setFlag(X86Cpu.FLAG_CF, false)
            }
            0x04 -> {
                val year = cal.get(Calendar.YEAR)
                cpu.setReg8(5, toBcd(year / 100))
                cpu.setReg8(1, toBcd(year % 100))
                cpu.setReg8(6, toBcd(cal.get(Calendar.MONTH) + 1))
                cpu.setReg8(2, toBcd(cal.get(Calendar.DAY_OF_MONTH)))
                cpu.setFlag(X86Cpu.FLAG_CF, false)
            }
        }
        return IntOutcome.HANDLED
    }

    private fun handleInt21(cpu: X86Cpu): IntOutcome {
        val ah = cpu.getReg8(4)
        val al = cpu.getReg8(0)
        val ds = cpu.segs[X86Cpu.DS]
        val dx = cpu.getReg16(X86Cpu.DX)

        when (ah) {
            0x01 -> {
                val k = keyboard.pollKey() ?: return IntOutcome.WAIT_FOR_KEY
                outChar(k.ascii)
                cpu.setReg8(0, k.ascii)
            }
            0x02 -> {
                val ch = cpu.getReg8(2)
                outChar(ch)
                cpu.setReg8(0, ch)
            }
            0x06 -> {
                val dl = cpu.getReg8(2)
                if (dl == 0xFF) {
                    val k = keyboard.pollKey()
                    if (k == null) {
                        cpu.setFlag(X86Cpu.FLAG_ZF, true)
                        cpu.setReg8(0, 0)
                    } else {
                        cpu.setFlag(X86Cpu.FLAG_ZF, false)
                        cpu.setReg8(0, k.ascii)
                    }
                } else {
                    outChar(dl)
                    cpu.setReg8(0, dl)
                }
            }
            0x07, 0x08 -> {
                val k = keyboard.pollKey() ?: return IntOutcome.WAIT_FOR_KEY
                cpu.setReg8(0, k.ascii)
            }
            0x09 -> {
                var offset = dx
                var safety = 0
                while (safety++ < 4096) {
                    val ch = mem.read8(ds, offset)
                    if (ch == '$'.code) break
                    outChar(ch)
                    offset = (offset + 1) and 0xFFFF
                }
            }
            0x0A -> {
                val maxLen = mem.read8(ds, dx).coerceAtLeast(1)
                if (!lineBufferActive) {
                    lineBufferActive = true
                    lineInput.clear()
                }
                while (true) {
                    val k = keyboard.pollKey() ?: return IntOutcome.WAIT_FOR_KEY
                    when (k.ascii) {
                        0x0D -> {
                            val len = lineInput.length.coerceAtMost(maxLen - 1)
                            mem.write8(ds, (dx + 1) and 0xFFFF, len)
                            for (i in 0 until len) {
                                mem.write8(ds, (dx + 2 + i) and 0xFFFF, lineInput[i].code)
                            }
                            mem.write8(ds, (dx + 2 + len) and 0xFFFF, 0x0D)
                            outChar(0x0D); outChar(0x0A)
                            lineBufferActive = false
                            lineInput.clear()
                            break
                        }
                        0x08 -> if (lineInput.isNotEmpty()) {
                            lineInput.deleteCharAt(lineInput.length - 1)
                            outChar(0x08); outChar(' '.code); outChar(0x08)
                        }
                        else -> if (k.ascii >= 0x20 && lineInput.length < maxLen - 1) {
                            lineInput.append(k.ascii.toChar())
                            outChar(k.ascii)
                        }
                    }
                }
            }
            0x0B -> cpu.setReg8(0, if (keyboard.hasKey()) 0xFF else 0x00)
            0x19 -> cpu.setReg8(0, 2) // Drive C:
            0x1A -> { dtaSeg = ds; dtaOff = dx }
            0x25 -> {
                val vecAddr = al * 4
                mem.write16(vecAddr, dx)
                mem.write16(vecAddr + 2, ds)
            }
            0x2A -> {
                val cal = Calendar.getInstance()
                cpu.setReg16(X86Cpu.CX, cal.get(Calendar.YEAR))
                cpu.setReg8(6, cal.get(Calendar.MONTH) + 1)
                cpu.setReg8(2, cal.get(Calendar.DAY_OF_MONTH))
                cpu.setReg8(0, cal.get(Calendar.DAY_OF_WEEK) - 1)
            }
            0x2C -> {
                val cal = Calendar.getInstance()
                cpu.setReg8(5, cal.get(Calendar.HOUR_OF_DAY))
                cpu.setReg8(1, cal.get(Calendar.MINUTE))
                cpu.setReg8(6, cal.get(Calendar.SECOND))
                cpu.setReg8(2, cal.get(Calendar.MILLISECOND) / 10)
            }
            0x30 -> {
                cpu.setReg8(0, 5)
                cpu.setReg8(4, 0)
                cpu.setReg16(X86Cpu.BX, 0)
                cpu.setReg16(X86Cpu.CX, 0)
            }
            0x33 -> { // Ctrl-Break check
                if (al == 0x00) cpu.setReg8(2, 0)
            }
            0x35 -> {
                val vecAddr = al * 4
                cpu.setReg16(X86Cpu.BX, mem.read16(vecAddr))
                cpu.segs[X86Cpu.ES] = mem.read16(vecAddr + 2)
            }
            0x39 -> { // MKDIR
                val ok = disk.makeDir(mem.readStringZ(ds, dx))
                cpu.setFlag(X86Cpu.FLAG_CF, !ok)
                if (!ok) cpu.setReg16(X86Cpu.AX, 5)
            }
            0x3A -> { // RMDIR
                val ok = disk.removeDir(mem.readStringZ(ds, dx))
                cpu.setFlag(X86Cpu.FLAG_CF, !ok)
                if (!ok) cpu.setReg16(X86Cpu.AX, 5)
            }
            0x3B -> { // CHDIR
                val ok = disk.changeDir(mem.readStringZ(ds, dx))
                cpu.setFlag(X86Cpu.FLAG_CF, !ok)
                if (!ok) cpu.setReg16(X86Cpu.AX, 3)
            }
            0x3C -> {
                val name = mem.readStringZ(ds, dx)
                val raf = disk.openRandomAccess(name, createIfMissing = true)
                if (raf == null) {
                    cpu.setFlag(X86Cpu.FLAG_CF, true)
                    cpu.setReg16(X86Cpu.AX, 3)
                } else {
                    raf.setLength(0)
                    val h = nextHandle++
                    openFiles[h] = raf
                    cpu.setFlag(X86Cpu.FLAG_CF, false)
                    cpu.setReg16(X86Cpu.AX, h)
                }
            }
            0x3D -> {
                val name = mem.readStringZ(ds, dx)
                val raf = disk.openRandomAccess(name, createIfMissing = false)
                if (raf == null) {
                    cpu.setFlag(X86Cpu.FLAG_CF, true)
                    cpu.setReg16(X86Cpu.AX, 2)
                } else {
                    val h = nextHandle++
                    openFiles[h] = raf
                    cpu.setFlag(X86Cpu.FLAG_CF, false)
                    cpu.setReg16(X86Cpu.AX, h)
                }
            }
            0x3E -> {
                val handle = cpu.getReg16(X86Cpu.BX)
                val raf = openFiles.remove(handle)
                if (raf != null) {
                    try { raf.close() } catch (_: Throwable) {}
                    cpu.setFlag(X86Cpu.FLAG_CF, false)
                } else {
                    cpu.setFlag(X86Cpu.FLAG_CF, true)
                    cpu.setReg16(X86Cpu.AX, 6)
                }
            }
            0x3F -> {
                val handle = cpu.getReg16(X86Cpu.BX)
                val count = cpu.getReg16(X86Cpu.CX)
                val raf = openFiles[handle]
                if (raf == null) {
                    cpu.setFlag(X86Cpu.FLAG_CF, true)
                    cpu.setReg16(X86Cpu.AX, 6)
                } else {
                    val buf = ByteArray(count)
                    val read = raf.read(buf).coerceAtLeast(0)
                    for (i in 0 until read) {
                        mem.write8(ds, (dx + i) and 0xFFFF, buf[i].toInt() and 0xFF)
                    }
                    cpu.setFlag(X86Cpu.FLAG_CF, false)
                    cpu.setReg16(X86Cpu.AX, read)
                }
            }
            0x40 -> {
                val handle = cpu.getReg16(X86Cpu.BX)
                val count = cpu.getReg16(X86Cpu.CX)
                if (handle == 1 || handle == 2) {
                    for (i in 0 until count) {
                        outChar(mem.read8(ds, (dx + i) and 0xFFFF))
                    }
                    cpu.setFlag(X86Cpu.FLAG_CF, false)
                    cpu.setReg16(X86Cpu.AX, count)
                } else {
                    val raf = openFiles[handle]
                    if (raf == null) {
                        cpu.setFlag(X86Cpu.FLAG_CF, true)
                        cpu.setReg16(X86Cpu.AX, 6)
                    } else {
                        val buf = ByteArray(count) { i ->
                            mem.read8(ds, (dx + i) and 0xFFFF).toByte()
                        }
                        raf.write(buf)
                        cpu.setFlag(X86Cpu.FLAG_CF, false)
                        cpu.setReg16(X86Cpu.AX, count)
                    }
                }
            }
            0x41 -> {
                val ok = disk.deleteFile(mem.readStringZ(ds, dx))
                cpu.setFlag(X86Cpu.FLAG_CF, !ok)
                if (!ok) cpu.setReg16(X86Cpu.AX, 2)
            }
            0x42 -> {
                val handle = cpu.getReg16(X86Cpu.BX)
                val raf = openFiles[handle]
                if (raf == null) {
                    cpu.setFlag(X86Cpu.FLAG_CF, true)
                    cpu.setReg16(X86Cpu.AX, 6)
                } else {
                    val off = ((cpu.getReg16(X86Cpu.CX).toLong() shl 16) or cpu.getReg16(X86Cpu.DX).toLong()).toInt().toLong()
                    val pos = when (al) {
                        0 -> off
                        1 -> raf.filePointer + off
                        2 -> raf.length() + off
                        else -> off
                    }.coerceAtLeast(0L)
                    raf.seek(pos)
                    cpu.setFlag(X86Cpu.FLAG_CF, false)
                    cpu.setReg16(X86Cpu.AX, (pos and 0xFFFF).toInt())
                    cpu.setReg16(X86Cpu.DX, ((pos ushr 16) and 0xFFFF).toInt())
                }
            }
            0x44 -> { // IOCTL Get Device Info
                val handle = cpu.getReg16(X86Cpu.BX)
                if (al == 0x00) {
                    if (handle in 0..2) {
                        cpu.setReg16(X86Cpu.DX, 0x80D3) // Console character device
                        cpu.setFlag(X86Cpu.FLAG_CF, false)
                    } else if (openFiles.containsKey(handle)) {
                        cpu.setReg16(X86Cpu.DX, 0x0002) // Regular file on C:
                        cpu.setFlag(X86Cpu.FLAG_CF, false)
                    } else {
                        cpu.setFlag(X86Cpu.FLAG_CF, true)
                        cpu.setReg16(X86Cpu.AX, 6)
                    }
                } else {
                    cpu.setFlag(X86Cpu.FLAG_CF, false)
                }
            }
            0x47 -> { // Get Current Directory into DS:SI (64 bytes ASCIIZ)
                val si = cpu.getReg16(X86Cpu.SI)
                val pathBytes = disk.currentDosPath().take(63).toByteArray(Charsets.US_ASCII)
                for (i in pathBytes.indices) {
                    mem.write8(ds, (si + i) and 0xFFFF, pathBytes[i].toInt() and 0xFF)
                }
                mem.write8(ds, (si + pathBytes.size) and 0xFFFF, 0)
                cpu.setFlag(X86Cpu.FLAG_CF, false)
            }
            0x48 -> { // Allocate memory block BX paragraphs
                val paras = cpu.getReg16(X86Cpu.BX)
                if (nextFreeSegment + paras <= 0x9FFF) {
                    val seg = nextFreeSegment
                    nextFreeSegment += paras
                    cpu.setReg16(X86Cpu.AX, seg)
                    cpu.setFlag(X86Cpu.FLAG_CF, false)
                } else {
                    cpu.setReg16(X86Cpu.AX, 8)
                    cpu.setReg16(X86Cpu.BX, (0x9FFF - nextFreeSegment).coerceAtLeast(0))
                    cpu.setFlag(X86Cpu.FLAG_CF, true)
                }
            }
            0x49, 0x4A -> { // Free / Resize memory block
                cpu.setFlag(X86Cpu.FLAG_CF, false)
            }
            0x4C -> {
                exitCode = al
                closeAllFiles()
                return IntOutcome.PROGRAM_EXIT
            }
            0x4E -> {
                val pattern = mem.readStringZ(ds, dx)
                val fileOnly = pattern.replace('\\', '/').substringAfterLast('/').ifEmpty { "*.*" }
                val regex = wildcardToRegex(fileOnly)
                findResults = disk.listFiles().filter { regex.matches(it.name.uppercase()) }
                findIndex = 0
                writeFindEntryToDta(cpu)
            }
            0x4F -> writeFindEntryToDta(cpu)
            0x51, 0x62 -> { // Get PSP segment
                cpu.setReg16(X86Cpu.BX, pspSeg)
            }
            else -> cpu.setFlag(X86Cpu.FLAG_CF, false)
        }
        return IntOutcome.HANDLED
    }

    private fun writeFindEntryToDta(cpu: X86Cpu) {
        if (findIndex >= findResults.size) {
            cpu.setFlag(X86Cpu.FLAG_CF, true)
            cpu.setReg16(X86Cpu.AX, 18)
            return
        }
        val entry = findResults[findIndex++]
        val base = mem.physAddr(dtaSeg, dtaOff)
        for (i in 0 until 43) mem.write8(base + i, 0)
        mem.write8(base + 0x15, if (entry.isDirectory) 0x10 else 0x20)
        val sz = entry.sizeBytes.toInt()
        mem.write16(base + 0x1A, sz and 0xFFFF)
        mem.write16(base + 0x1C, (sz ushr 16) and 0xFFFF)
        val nameBytes = entry.name.take(12).toByteArray(Charsets.US_ASCII)
        for (i in nameBytes.indices) {
            mem.write8(base + 0x1E + i, nameBytes[i].toInt() and 0xFF)
        }
        mem.write8(base + 0x1E + nameBytes.size, 0)
        cpu.setFlag(X86Cpu.FLAG_CF, false)
    }

    private fun handleInt33(cpu: X86Cpu): IntOutcome {
        when (cpu.getReg16(X86Cpu.AX)) {
            0x0000 -> {
                cpu.setReg16(X86Cpu.AX, 0xFFFF)
                cpu.setReg16(X86Cpu.BX, 2)
            }
            0x0003 -> {
                cpu.setReg16(X86Cpu.BX, mouseButtons)
                cpu.setReg16(X86Cpu.CX, mouseX.coerceIn(0, 639))
                cpu.setReg16(X86Cpu.DX, mouseY.coerceIn(0, 199))
            }
        }
        return IntOutcome.HANDLED
    }

    private fun wildcardToRegex(pattern: String): Regex {
        val sb = StringBuilder("^")
        for (c in pattern.uppercase()) {
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.' -> sb.append("\\.")
                else -> sb.append(Regex.escape(c.toString()))
            }
        }
        sb.append('$')
        return Regex(sb.toString())
    }

    private fun toBcd(value: Int): Int {
        val v = value.coerceIn(0, 99)
        return ((v / 10) shl 4) or (v % 10)
    }
}
