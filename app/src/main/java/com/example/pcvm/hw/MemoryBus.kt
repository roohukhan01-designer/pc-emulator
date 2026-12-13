package com.example.pcvm.hw

/**
 * 1 MiB x86 Real-Mode physical address space with Bios Data Area (BDA),
 * VGA video RAM windows (0xA0000 graphics, 0xB8000 text), and dirty-tracking.
 */
class MemoryBus {
    val ram = ByteArray(1024 * 1024)

    @Volatile
    var textDirty: Boolean = true

    @Volatile
    var gfxDirty: Boolean = true

    fun reset() {
        ram.fill(0)
        // Initialize BIOS Data Area (BDA at 0x0040:0000 -> linear 0x0400)
        write8(0x0449, 0x03) // Video mode 03h (80x25 color text)
        write16(0x044A, 80)  // Columns per screen
        write16(0x044C, 4000) // Page size in bytes
        write16(0x0463, 0x03D4) // CRT base port
        write8(0x0484, 24)   // Rows - 1
        // Default equipment word (color video, keyboard, FPU-less)
        write16(0x0410, 0x0021)
        // Base memory size 640 KB
        write16(0x0413, 640)
        // Default text screen attributes (light gray on black, spaces)
        clearTextScreen(0x07)
        textDirty = true
        gfxDirty = true
    }

    fun clearTextScreen(attr: Int = 0x07) {
        val base = 0xB8000
        for (i in 0 until 80 * 25) {
            ram[base + i * 2] = 0x20
            ram[base + i * 2 + 1] = attr.toByte()
        }
        textDirty = true
    }

    fun clearGraphicsScreen(color: Int = 0) {
        val base = 0xA0000
        val c = color.toByte()
        for (i in 0 until 320 * 200) {
            ram[base + i] = c
        }
        gfxDirty = true
    }

    fun physAddr(segment: Int, offset: Int): Int {
        return (((segment and 0xFFFF) shl 4) + (offset and 0xFFFF)) and 0xFFFFF
    }

    fun read8(addr: Int): Int {
        return ram[addr and 0xFFFFF].toInt() and 0xFF
    }

    fun read16(addr: Int): Int {
        val a = addr and 0xFFFFF
        val lo = ram[a].toInt() and 0xFF
        val hi = ram[(a + 1) and 0xFFFFF].toInt() and 0xFF
        return lo or (hi shl 8)
    }

    fun write8(addr: Int, value: Int) {
        val a = addr and 0xFFFFF
        // Protect ROM area 0xF0000..0xFFFFF only lightly; allow standard writes below 0xF0000
        ram[a] = value.toByte()
        if (a in 0xB8000..0xBFFFF) {
            textDirty = true
        } else if (a in 0xA0000..0xAFFFF) {
            gfxDirty = true
        }
    }

    fun write16(addr: Int, value: Int) {
        write8(addr, value and 0xFF)
        write8(addr + 1, (value ushr 8) and 0xFF)
    }

    fun read8(segment: Int, offset: Int): Int = read8(physAddr(segment, offset))
    fun read16(segment: Int, offset: Int): Int = read16(physAddr(segment, offset))
    fun write8(segment: Int, offset: Int, value: Int) = write8(physAddr(segment, offset), value)
    fun write16(segment: Int, offset: Int, value: Int) = write16(physAddr(segment, offset), value)

    fun readStringZ(segment: Int, offset: Int, maxLen: Int = 256): String {
        val sb = StringBuilder()
        for (i in 0 until maxLen) {
            val ch = read8(segment, (offset + i) and 0xFFFF)
            if (ch == 0) break
            sb.append(ch.toChar())
        }
        return sb.toString()
    }

    fun writeBytes(addr: Int, data: ByteArray, offset: Int = 0, length: Int = data.size) {
        for (i in 0 until length) {
            write8(addr + i, data[offset + i].toInt() and 0xFF)
        }
    }
}
