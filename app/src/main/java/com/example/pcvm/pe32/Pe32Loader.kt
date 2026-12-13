package com.example.pcvm.pe32

import com.example.pcvm.cpu32.VirtualMemory32
import com.example.pcvm.cpu32.X86Cpu32
import com.example.pcvm.dos.BinaryInspection
import com.example.pcvm.dos.LoadResult

/**
 * Loads 32-bit x86 Windows PE32 (.EXE) executables into flat 32-bit virtual memory,
 * applies .reloc fixups if rebased, initializes PEB/TEB structures, and resolves
 * all Import Address Table (IAT) entries to Win32Runtime thunks.
 */
object Pe32Loader {
    private const val STACK_BOTTOM = 0x00100000
    private const val STACK_TOP = 0x00200000
    private const val STACK_INIT = 0x001FF000

    private fun u16(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 1 >= b.size) return 0
        return (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 3 >= b.size) return 0
        return (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    }

    fun loadPe32(
        cpu: X86Cpu32,
        mem: VirtualMemory32,
        runtime: Win32Runtime,
        fileName: String,
        bytes: ByteArray,
        args: String,
        inspection: BinaryInspection
    ): LoadResult {
        if (bytes.size < 0x40 || bytes[0] != 'M'.code.toByte() || bytes[1] != 'Z'.code.toByte()) {
            return LoadResult(false, "PE32", 0, 0, "Invalid MZ header", inspection)
        }
        val eLfanew = u32(bytes, 0x3C)
        if (eLfanew < 0x40 || eLfanew + 24 >= bytes.size) {
            return LoadResult(false, "PE32", 0, 0, "Invalid PE header offset", inspection)
        }
        val machine = u16(bytes, eLfanew + 4)
        if (machine != 0x014C) {
            return LoadResult(false, "PE32", 0, 0, "Only x86 (32-bit) PE32 executables are supported", inspection)
        }
        val numSections = u16(bytes, eLfanew + 6)
        val optSize = u16(bytes, eLfanew + 20)
        val optOff = eLfanew + 24
        if (u16(bytes, optOff) != 0x010B) {
            return LoadResult(false, "PE32", 0, 0, "Unsupported PE optional magic (not PE32)", inspection)
        }

        val entryRva = u32(bytes, optOff + 16)
        val preferredBase = u32(bytes, optOff + 28)
        val sizeOfImage = u32(bytes, optOff + 56).coerceAtLeast(0x1000)
        val sizeOfHeaders = u32(bytes, optOff + 60).coerceIn(0, bytes.size)

        mem.reset()
        cpu.reset()
        runtime.reset(fileName, args)

        // Reserve stack
        mem.allocBlock(STACK_TOP - STACK_BOTTOM, STACK_BOTTOM)

        // Map PE image
        val imageBase = mem.allocBlock(sizeOfImage, preferredBase)
        val relocDelta = imageBase - preferredBase
        mem.zeroRange(imageBase, sizeOfImage)
        if (sizeOfHeaders > 0) {
            mem.writeBytes(imageBase, bytes, 0, sizeOfHeaders)
        }

        val secTableOff = optOff + optSize
        for (i in 0 until minOf(numSections, 64)) {
            val sOff = secTableOff + i * 40
            if (sOff + 40 > bytes.size) break
            val virtSize = u32(bytes, sOff + 8)
            val virtAddr = u32(bytes, sOff + 12)
            val rawSize = u32(bytes, sOff + 16)
            val rawPtr = u32(bytes, sOff + 20)
            if (rawSize > 0 && rawPtr >= 0 && rawPtr < bytes.size) {
                val copyLen = minOf(rawSize, bytes.size - rawPtr)
                mem.writeBytes(imageBase + virtAddr, bytes, rawPtr, copyLen)
            }
            if (virtSize > rawSize) {
                mem.zeroRange(imageBase + virtAddr + rawSize, virtSize - rawSize)
            }
        }

        // Apply base relocations if relocated
        val dataDirOff = optOff + 96
        if (relocDelta != 0 && optSize >= 144) {
            val relocRva = u32(bytes, dataDirOff + 5 * 8)
            val relocSize = u32(bytes, dataDirOff + 5 * 8 + 4)
            if (relocRva != 0 && relocSize > 0) {
                applyRelocations(mem, imageBase, relocRva, relocSize, relocDelta)
            }
        }

        // Resolve Import Address Table (DataDirectory #1)
        var resolvedImports = 0
        if (optSize >= 112) {
            val importRva = u32(bytes, dataDirOff + 8)
            if (importRva != 0) {
                resolvedImports = resolveImports(mem, runtime, imageBase, importRva)
            }
        }

        // Initialize TEB & PEB
        setupTebAndPeb(mem, imageBase)

        cpu.eip = imageBase + entryRva
        cpu.regs[X86Cpu32.ESP] = STACK_INIT
        cpu.regs[X86Cpu32.EBP] = STACK_INIT
        // Push sentinel return address pointing to ExitProcess thunk
        val exitThunk = runtime.registerImport("kernel32.dll", "ExitProcess", 0)
        cpu.push32(exitThunk)

        return LoadResult(
            ok = true,
            format = "Win32-PE32",
            entryCs = 0,
            entryIp = cpu.eip,
            message = "Loaded 32-bit PE32 $fileName ($resolvedImports API imports resolved)",
            inspection = inspection
        )
    }

    private fun applyRelocations(
        mem: VirtualMemory32,
        imageBase: Int,
        relocRva: Int,
        relocSize: Int,
        delta: Int
    ) {
        var off = 0
        while (off + 8 <= relocSize) {
            val blockVa = mem.read32(imageBase + relocRva + off)
            val blockSize = mem.read32(imageBase + relocRva + off + 4)
            if (blockSize < 8) break
            val entries = (blockSize - 8) / 2
            for (i in 0 until entries) {
                val entry = mem.read16(imageBase + relocRva + off + 8 + i * 2)
                val type = (entry ushr 12) and 0xF
                val rva = blockVa + (entry and 0xFFF)
                if (type == 3) { // IMAGE_REL_BASED_HIGHLOW
                    val oldVal = mem.read32(imageBase + rva)
                    mem.write32(imageBase + rva, oldVal + delta)
                }
            }
            off += blockSize
        }
    }

    private fun resolveImports(
        mem: VirtualMemory32,
        runtime: Win32Runtime,
        imageBase: Int,
        importRva: Int
    ): Int {
        var count = 0
        var descAddr = imageBase + importRva
        var safety = 0
        while (safety++ < 128) {
            val origFirstThunk = mem.read32(descAddr)
            val nameRva = mem.read32(descAddr + 12)
            val firstThunk = mem.read32(descAddr + 16)
            if (origFirstThunk == 0 && nameRva == 0 && firstThunk == 0) break

            val dllName = mem.readCString(imageBase + nameRva)
            var iltAddr = imageBase + (if (origFirstThunk != 0) origFirstThunk else firstThunk)
            var iatAddr = imageBase + firstThunk

            var entrySafety = 0
            while (entrySafety++ < 4096) {
                val lookup = mem.read32(iltAddr)
                if (lookup == 0) break
                val thunkPtr = if ((lookup and 0x80000000.toInt()) != 0) {
                    val ordinal = lookup and 0xFFFF
                    runtime.registerImport(dllName, null, ordinal)
                } else {
                    val funcName = mem.readCString(imageBase + lookup + 2)
                    runtime.registerImport(dllName, funcName, 0)
                }
                mem.write32(iatAddr, thunkPtr)
                count++
                iltAddr += 4
                iatAddr += 4
            }
            descAddr += 20
        }
        return count
    }

    private fun setupTebAndPeb(mem: VirtualMemory32, imageBase: Int) {
        val teb = VirtualMemory32.TEB_BASE
        val peb = VirtualMemory32.PEB_BASE
        mem.allocBlock(4096, teb)
        mem.allocBlock(4096, peb)

        // TEB fields
        mem.write32(teb + 0x00, -1)          // SEH frame list end
        mem.write32(teb + 0x04, STACK_TOP)   // StackBase
        mem.write32(teb + 0x08, STACK_BOTTOM)// StackLimit
        mem.write32(teb + 0x18, teb)         // Self pointer (FS:[18h])
        mem.write32(teb + 0x20, 1000)        // ProcessId
        mem.write32(teb + 0x24, 1001)        // ThreadId
        mem.write32(teb + 0x2C, teb + 0x400) // TLS array
        mem.write32(teb + 0x30, peb)         // PEB pointer (FS:[30h])

        // PEB fields
        mem.write32(peb + 0x08, imageBase)   // ImageBaseAddress
        mem.write32(peb + 0x18, 0x00010000)  // ProcessHeap handle
    }
}
