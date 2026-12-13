package com.example.pcvm.dos

import com.example.pcvm.cpu.X86Cpu
import com.example.pcvm.hw.MemoryBus

data class LoadResult(
    val ok: Boolean,
    val format: String,
    val entryCs: Int,
    val entryIp: Int,
    val message: String
)

/**
 * Loads genuine x86 .COM flat binaries and MZ .EXE executables (including header
 * segment relocation) into guest RAM with a standard DOS Program Segment Prefix (PSP).
 */
object BinaryLoader {
    private const val PSP_SEGMENT = 0x1000

    fun loadExecutable(
        cpu: X86Cpu,
        mem: MemoryBus,
        fileName: String,
        bytes: ByteArray,
        args: String = ""
    ): LoadResult {
        if (bytes.isEmpty()) {
            return LoadResult(false, "NONE", 0, 0, "Empty executable file")
        }

        val isMz = bytes.size >= 28 && bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte()
        return if (isMz) {
            loadMzExe(cpu, mem, fileName, bytes, args)
        } else {
            loadCom(cpu, mem, fileName, bytes, args)
        }
    }

    private fun writePsp(mem: MemoryBus, args: String) {
        val pspBase = mem.physAddr(PSP_SEGMENT, 0)
        for (i in 0 until 256) mem.write8(pspBase + i, 0)
        // INT 20h at PSP:0000 for COM return-to-DOS convention
        mem.write8(pspBase, 0xCD)
        mem.write8(pspBase + 1, 0x20)
        // Top of memory segment (0x9FFF)
        mem.write16(pspBase + 2, 0x9FFF)

        val trimmed = args.take(126)
        mem.write8(pspBase + 0x80, trimmed.length)
        for (i in trimmed.indices) {
            mem.write8(pspBase + 0x81 + i, trimmed[i].code and 0xFF)
        }
        mem.write8(pspBase + 0x81 + trimmed.length, 0x0D)
    }

    private fun loadCom(
        cpu: X86Cpu,
        mem: MemoryBus,
        fileName: String,
        bytes: ByteArray,
        args: String
    ): LoadResult {
        if (bytes.size > 65280) {
            return LoadResult(false, "COM", 0, 0, "$fileName exceeds 64KB .COM limit")
        }
        writePsp(mem, args)
        val loadAddr = mem.physAddr(PSP_SEGMENT, 0x0100)
        mem.writeBytes(loadAddr, bytes)

        cpu.reset()
        cpu.segs[X86Cpu.CS] = PSP_SEGMENT
        cpu.segs[X86Cpu.DS] = PSP_SEGMENT
        cpu.segs[X86Cpu.ES] = PSP_SEGMENT
        cpu.segs[X86Cpu.SS] = PSP_SEGMENT
        cpu.regs[X86Cpu.SP] = 0xFFFE
        cpu.ip = 0x0100
        // Push 0x0000 so a bare RET jumps to PSP:0000 (INT 20h)
        cpu.push16(0x0000)

        return LoadResult(
            ok = true,
            format = "COM",
            entryCs = PSP_SEGMENT,
            entryIp = 0x0100,
            message = "Loaded $fileName (${bytes.size} bytes) at 1000:0100"
        )
    }

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun loadMzExe(
        cpu: X86Cpu,
        mem: MemoryBus,
        fileName: String,
        bytes: ByteArray,
        args: String
    ): LoadResult {
        val headerParas = u16(bytes, 8)
        val headerSize = headerParas * 16
        if (headerSize >= bytes.size) {
            return LoadResult(false, "MZ", 0, 0, "Invalid MZ header in $fileName")
        }
        val relocCount = u16(bytes, 6)
        val relocOffset = u16(bytes, 24)
        val initSs = u16(bytes, 14)
        val initSp = u16(bytes, 16)
        val initIp = u16(bytes, 20)
        val initCs = u16(bytes, 22)

        writePsp(mem, args)
        val loadSeg = PSP_SEGMENT + 0x10
        val loadPhys = mem.physAddr(loadSeg, 0)
        val imageSize = bytes.size - headerSize
        if (loadPhys + imageSize >= mem.ram.size) {
            return LoadResult(false, "MZ", 0, 0, "$fileName too large for 1MB RAM")
        }
        mem.writeBytes(loadPhys, bytes, offset = headerSize, length = imageSize)

        // Apply MZ segment relocations
        for (i in 0 until relocCount) {
            val entryPos = relocOffset + i * 4
            if (entryPos + 4 > bytes.size) break
            val rOff = u16(bytes, entryPos)
            val rSeg = u16(bytes, entryPos + 2)
            val targetSeg = (loadSeg + rSeg) and 0xFFFF
            val oldVal = mem.read16(targetSeg, rOff)
            mem.write16(targetSeg, rOff, (oldVal + loadSeg) and 0xFFFF)
        }

        cpu.reset()
        cpu.segs[X86Cpu.DS] = PSP_SEGMENT
        cpu.segs[X86Cpu.ES] = PSP_SEGMENT
        cpu.segs[X86Cpu.CS] = (loadSeg + initCs) and 0xFFFF
        cpu.ip = initIp
        cpu.segs[X86Cpu.SS] = (loadSeg + initSs) and 0xFFFF
        cpu.regs[X86Cpu.SP] = initSp

        return LoadResult(
            ok = true,
            format = "MZ-EXE",
            entryCs = cpu.segs[X86Cpu.CS],
            entryIp = cpu.ip,
            message = "Loaded MZ $fileName ($imageSize bytes, $relocCount relocs) at %04X:%04X"
                .format(cpu.segs[X86Cpu.CS], cpu.ip)
        )
    }
}
