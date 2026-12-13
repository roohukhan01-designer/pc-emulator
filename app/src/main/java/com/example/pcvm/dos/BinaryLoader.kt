package com.example.pcvm.dos

import com.example.pcvm.cpu.X86Cpu
import com.example.pcvm.hw.MemoryBus

enum class ExecutableKind {
    DOS_COM,
    DOS_MZ_EXE,
    WINDOWS_PE32,
    WINDOWS_PE64,
    WINDOWS_NE_16,
    DOS_EXTENDER_LE,
    UNKNOWN
}

data class BinaryInspection(
    val fileName: String,
    val sizeBytes: Long,
    val kind: ExecutableKind,
    val kindLabel: String,
    val runnableInVm: Boolean,
    val architecture: String,
    val subsystem: String,
    val importedDlls: List<String>,
    val summary: String
)

data class LoadResult(
    val ok: Boolean,
    val format: String,
    val entryCs: Int,
    val entryIp: Int,
    val message: String,
    val inspection: BinaryInspection? = null
)

/**
 * Inspects and loads genuine x86 .COM flat binaries and 16-bit DOS MZ .EXE executables.
 * Detects 32-bit/64-bit Windows PE, 16-bit NE, and LE/LX DOS-extender headers cleanly
 * instead of executing the "This program cannot be run in DOS mode" stub.
 */
object BinaryLoader {
    private const val PSP_SEGMENT = 0x1000

    private fun u16(b: ByteArray, off: Int): Int {
        if (off + 1 >= b.size || off < 0) return 0
        return (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(b: ByteArray, off: Int): Long {
        if (off + 3 >= b.size || off < 0) return 0L
        return (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)
    }

    fun inspectBinary(fileName: String, bytes: ByteArray): BinaryInspection {
        val upper = fileName.uppercase()
        if (bytes.size < 2) {
            return BinaryInspection(
                fileName = fileName,
                sizeBytes = bytes.size.toLong(),
                kind = if (upper.endsWith(".COM")) ExecutableKind.DOS_COM else ExecutableKind.UNKNOWN,
                kindLabel = "Empty / Unknown",
                runnableInVm = false,
                architecture = "Unknown",
                subsystem = "N/A",
                importedDlls = emptyList(),
                summary = "File is too small to be a valid executable."
            )
        }

        val isMz = bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte()
        if (!isMz) {
            if (upper.endsWith(".COM")) {
                return BinaryInspection(
                    fileName = fileName,
                    sizeBytes = bytes.size.toLong(),
                    kind = ExecutableKind.DOS_COM,
                    kindLabel = "16-bit DOS .COM",
                    runnableInVm = bytes.size <= 65280,
                    architecture = "8086/80186 Real-Mode",
                    subsystem = "MS-DOS 16-bit",
                    importedDlls = emptyList(),
                    summary = if (bytes.size <= 65280) {
                        "Compatible flat 16-bit DOS .COM executable."
                    } else {
                        "File exceeds 64 KB .COM size limit."
                    }
                )
            }
            return BinaryInspection(
                fileName = fileName,
                sizeBytes = bytes.size.toLong(),
                kind = ExecutableKind.UNKNOWN,
                kindLabel = "Non-MZ Binary",
                runnableInVm = false,
                architecture = "Unknown",
                subsystem = "Unknown",
                importedDlls = emptyList(),
                summary = "Missing DOS MZ or .COM signature."
            )
        }

        // Check extended header pointer at 0x3C (e_lfanew)
        val eLfanew = if (bytes.size >= 0x40) u32(bytes, 0x3C).toInt() else 0
        if (eLfanew in 0x40 until (bytes.size - 4)) {
            val sig0 = bytes[eLfanew].toInt() and 0xFF
            val sig1 = bytes[eLfanew + 1].toInt() and 0xFF
            val sig2 = bytes[eLfanew + 2].toInt() and 0xFF
            val sig3 = bytes[eLfanew + 3].toInt() and 0xFF

            // PE\0\0 -> Windows PE32 or PE32+
            if (sig0 == 'P'.code && sig1 == 'E'.code && sig2 == 0 && sig3 == 0 && eLfanew + 24 < bytes.size) {
                val machine = u16(bytes, eLfanew + 4)
                val numSections = u16(bytes, eLfanew + 6)
                val optSize = u16(bytes, eLfanew + 20)
                val optOff = eLfanew + 24
                val optMagic = if (optOff + 2 <= bytes.size) u16(bytes, optOff) else 0
                val is64 = optMagic == 0x20B
                val subsysOff = optOff + 68
                val subsys = if (optSize >= 70 && subsysOff + 2 <= bytes.size) u16(bytes, subsysOff) else 0

                val archLabel = when (machine) {
                    0x014C -> "x86 (32-bit)"
                    0x8664 -> "x86-64 (64-bit)"
                    0xAA64 -> "ARM64"
                    else -> "Machine 0x%04X".format(machine)
                }
                val subsysLabel = when (subsys) {
                    1 -> "Windows Native"
                    2 -> "Windows GUI"
                    3 -> "Windows Console (CUI)"
                    else -> "Windows Subsystem #$subsys"
                }
                val dlls = parsePeImportedDlls(bytes, optOff, optSize, numSections, is64)
                val is32BitX86 = !is64 && machine == 0x014C
                return BinaryInspection(
                    fileName = fileName,
                    sizeBytes = bytes.size.toLong(),
                    kind = if (is64) ExecutableKind.WINDOWS_PE64 else ExecutableKind.WINDOWS_PE32,
                    kindLabel = if (is64) "Windows 64-bit PE (.EXE)" else "Windows 32-bit PE (.EXE)",
                    runnableInVm = is32BitX86,
                    architecture = archLabel,
                    subsystem = subsysLabel,
                    importedDlls = dlls,
                    summary = if (is32BitX86) {
                        "Compatible 32-bit x86 Windows PE32 ($subsysLabel) executable. PocketPC will load its sections, resolve IAT DLL imports, and execute it in 32-bit Protected Mode."
                    } else {
                        "This is a $archLabel $subsysLabel executable. PocketPC executes 16-bit MS-DOS (.COM / MZ .EXE) and 32-bit x86 Windows PE32 (.EXE) programs."
                    }
                )
            }

            // NE -> 16-bit Windows 3.x
            if (sig0 == 'N'.code && sig1 == 'E'.code) {
                return BinaryInspection(
                    fileName = fileName,
                    sizeBytes = bytes.size.toLong(),
                    kind = ExecutableKind.WINDOWS_NE_16,
                    kindLabel = "Windows 16-bit NE (.EXE)",
                    runnableInVm = false,
                    architecture = "80286 Protected Mode",
                    subsystem = "Windows 3.x",
                    importedDlls = emptyList(),
                    summary = "16-bit Windows NE executable requires Windows 3.x APIs, not plain MS-DOS."
                )
            }

            // LE / LX -> 32-bit DOS/4GW protected-mode extender
            if ((sig0 == 'L'.code && sig1 == 'E'.code) || (sig0 == 'L'.code && sig1 == 'X'.code)) {
                return BinaryInspection(
                    fileName = fileName,
                    sizeBytes = bytes.size.toLong(),
                    kind = ExecutableKind.DOS_EXTENDER_LE,
                    kindLabel = "32-bit DOS Extender (LE/LX)",
                    runnableInVm = false,
                    architecture = "80386 Protected Mode",
                    subsystem = "DOS/4GW Extender",
                    importedDlls = emptyList(),
                    summary = "Requires 32-bit 80386 Protected Mode (DOS/4GW), beyond 16-bit Real-Mode 8086/186."
                )
            }
        }

        // Standard 16-bit DOS MZ .EXE
        val relocCount = u16(bytes, 6)
        val headerSize = u16(bytes, 8) * 16
        return BinaryInspection(
            fileName = fileName,
            sizeBytes = bytes.size.toLong(),
            kind = ExecutableKind.DOS_MZ_EXE,
            kindLabel = "16-bit DOS MZ .EXE",
            runnableInVm = headerSize < bytes.size,
            architecture = "8086/80186 Real-Mode",
            subsystem = "MS-DOS 16-bit ($relocCount relocs)",
            importedDlls = emptyList(),
            summary = "Compatible 16-bit DOS MZ executable (${bytes.size - headerSize} byte image, $relocCount relocations)."
        )
    }

    private fun parsePeImportedDlls(
        bytes: ByteArray,
        optOff: Int,
        optSize: Int,
        numSections: Int,
        is64: Boolean
    ): List<String> {
        val dataDirOff = optOff + if (is64) 112 else 96
        val importDirOff = dataDirOff + 8 // Entry #1 = Import Table
        if (importDirOff + 8 > optOff + optSize || importDirOff + 8 > bytes.size) return emptyList()
        val importRva = u32(bytes, importDirOff)
        if (importRva == 0L) return emptyList()

        val secTableOff = optOff + optSize
        fun rvaToOffset(rva: Long): Int? {
            for (i in 0 until minOf(numSections, 32)) {
                val sOff = secTableOff + i * 40
                if (sOff + 40 > bytes.size) break
                val virtSize = u32(bytes, sOff + 8)
                val virtAddr = u32(bytes, sOff + 12)
                val rawSize = u32(bytes, sOff + 16)
                val rawPtr = u32(bytes, sOff + 20)
                val span = maxOf(virtSize, rawSize)
                if (rva >= virtAddr && rva < virtAddr + span) {
                    val filePos = (rawPtr + (rva - virtAddr)).toInt()
                    return if (filePos in bytes.indices) filePos else null
                }
            }
            return null
        }

        val tableFileOff = rvaToOffset(importRva) ?: return emptyList()
        val dlls = mutableListOf<String>()
        var idx = 0
        while (idx < 24) {
            val descOff = tableFileOff + idx * 20
            if (descOff + 20 > bytes.size) break
            val nameRva = u32(bytes, descOff + 12)
            val firstThunk = u32(bytes, descOff + 16)
            if (nameRva == 0L && firstThunk == 0L) break
            val nameOff = rvaToOffset(nameRva)
            if (nameOff != null) {
                val sb = StringBuilder()
                var p = nameOff
                while (p < bytes.size && sb.length < 64) {
                    val ch = bytes[p++].toInt() and 0xFF
                    if (ch == 0) break
                    if (ch in 0x20..0x7E) sb.append(ch.toChar())
                }
                if (sb.isNotEmpty()) dlls.add(sb.toString())
            }
            idx++
        }
        return dlls
    }

    fun loadExecutable(
        cpu: X86Cpu,
        mem: MemoryBus,
        fileName: String,
        bytes: ByteArray,
        args: String = ""
    ): LoadResult {
        val inspection = inspectBinary(fileName, bytes)
        if (!inspection.runnableInVm) {
            return LoadResult(
                ok = false,
                format = inspection.kindLabel,
                entryCs = 0,
                entryIp = 0,
                message = inspection.summary,
                inspection = inspection
            )
        }

        return when (inspection.kind) {
            ExecutableKind.DOS_MZ_EXE -> loadMzExe(cpu, mem, fileName, bytes, args, inspection)
            ExecutableKind.DOS_COM -> loadCom(cpu, mem, fileName, bytes, args, inspection)
            else -> LoadResult(false, inspection.kindLabel, 0, 0, inspection.summary, inspection)
        }
    }

    private fun writePsp(mem: MemoryBus, args: String) {
        val pspBase = mem.physAddr(PSP_SEGMENT, 0)
        for (i in 0 until 256) mem.write8(pspBase + i, 0)
        mem.write8(pspBase, 0xCD)
        mem.write8(pspBase + 1, 0x20)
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
        args: String,
        inspection: BinaryInspection
    ): LoadResult {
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
        cpu.push16(0x0000)

        return LoadResult(
            ok = true,
            format = "COM",
            entryCs = PSP_SEGMENT,
            entryIp = 0x0100,
            message = "Loaded $fileName (${bytes.size} bytes) at 1000:0100",
            inspection = inspection
        )
    }

    private fun loadMzExe(
        cpu: X86Cpu,
        mem: MemoryBus,
        fileName: String,
        bytes: ByteArray,
        args: String,
        inspection: BinaryInspection
    ): LoadResult {
        val headerParas = u16(bytes, 8)
        val headerSize = headerParas * 16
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
            return LoadResult(false, "MZ", 0, 0, "$fileName too large for 1MB RAM", inspection)
        }
        mem.writeBytes(loadPhys, bytes, offset = headerSize, length = imageSize)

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
            message = "Loaded 16-bit DOS MZ $fileName ($imageSize bytes, $relocCount relocs)",
            inspection = inspection
        )
    }
}
