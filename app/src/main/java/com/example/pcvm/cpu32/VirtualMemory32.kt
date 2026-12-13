package com.example.pcvm.cpu32

import java.nio.charset.StandardCharsets

/**
 * Sparse 4 GB (32-bit flat) paged virtual memory bus for x86-32 PE32 executables.
 * Pages (4 KB each) are allocated on demand so 0x00400000 image base, 0x00200000 stack,
 * 0x10000000+ heap, and 0x7FFD0000+ PEB/TEB coexist cleanly in minimal RAM.
 */
class VirtualMemory32 {
    companion object {
        const val PAGE_SIZE = 4096
        const val PAGE_SHIFT = 12
        const val PAGE_MASK = 0xFFF
        const val THUNK_BASE = 0x70000000
        const val THUNK_LIMIT = 0x70FFFFFF
        const val TEB_BASE = 0x7FFDF000
        const val PEB_BASE = 0x7FFD0000
    }

    private val pages = HashMap<Int, ByteArray>(256)
    private val allocations = HashMap<Int, Int>() // base -> aligned size
    private var nextAllocAddr = 0x10000000

    fun reset() {
        pages.clear()
        allocations.clear()
        nextAllocAddr = 0x10000000
    }

    private fun getOrAllocPage(pageIndex: Int): ByteArray =
        pages.getOrPut(pageIndex) { ByteArray(PAGE_SIZE) }

    fun isMapped(addr: Int): Boolean = pages.containsKey(addr ushr PAGE_SHIFT)

    fun read8(addr: Int): Int {
        val page = pages[addr ushr PAGE_SHIFT] ?: return 0
        return page[addr and PAGE_MASK].toInt() and 0xFF
    }

    fun read16(addr: Int): Int {
        val off = addr and PAGE_MASK
        if (off <= PAGE_SIZE - 2) {
            val page = pages[addr ushr PAGE_SHIFT] ?: return 0
            return (page[off].toInt() and 0xFF) or ((page[off + 1].toInt() and 0xFF) shl 8)
        }
        return read8(addr) or (read8(addr + 1) shl 8)
    }

    fun read32(addr: Int): Int {
        val off = addr and PAGE_MASK
        if (off <= PAGE_SIZE - 4) {
            val page = pages[addr ushr PAGE_SHIFT] ?: return 0
            return (page[off].toInt() and 0xFF) or
                ((page[off + 1].toInt() and 0xFF) shl 8) or
                ((page[off + 2].toInt() and 0xFF) shl 16) or
                ((page[off + 3].toInt() and 0xFF) shl 24)
        }
        return read8(addr) or
            (read8(addr + 1) shl 8) or
            (read8(addr + 2) shl 16) or
            (read8(addr + 3) shl 24)
    }

    fun write8(addr: Int, value: Int) {
        val page = getOrAllocPage(addr ushr PAGE_SHIFT)
        page[addr and PAGE_MASK] = (value and 0xFF).toByte()
    }

    fun write16(addr: Int, value: Int) {
        val off = addr and PAGE_MASK
        if (off <= PAGE_SIZE - 2) {
            val page = getOrAllocPage(addr ushr PAGE_SHIFT)
            page[off] = (value and 0xFF).toByte()
            page[off + 1] = ((value ushr 8) and 0xFF).toByte()
            return
        }
        write8(addr, value)
        write8(addr + 1, value ushr 8)
    }

    fun write32(addr: Int, value: Int) {
        val off = addr and PAGE_MASK
        if (off <= PAGE_SIZE - 4) {
            val page = getOrAllocPage(addr ushr PAGE_SHIFT)
            page[off] = (value and 0xFF).toByte()
            page[off + 1] = ((value ushr 8) and 0xFF).toByte()
            page[off + 2] = ((value ushr 16) and 0xFF).toByte()
            page[off + 3] = ((value ushr 24) and 0xFF).toByte()
            return
        }
        write8(addr, value)
        write8(addr + 1, value ushr 8)
        write8(addr + 2, value ushr 16)
        write8(addr + 3, value ushr 24)
    }

    fun writeBytes(addr: Int, data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
        val safeLen = minOf(length, data.size - offset).coerceAtLeast(0)
        var i = 0
        while (i < safeLen) {
            val curAddr = addr + i
            val page = getOrAllocPage(curAddr ushr PAGE_SHIFT)
            val pageOff = curAddr and PAGE_MASK
            val chunk = minOf(PAGE_SIZE - pageOff, safeLen - i)
            System.arraycopy(data, offset + i, page, pageOff, chunk)
            i += chunk
        }
    }

    fun readBytes(addr: Int, length: Int): ByteArray {
        val out = ByteArray(length.coerceAtLeast(0))
        var i = 0
        while (i < out.size) {
            val curAddr = addr + i
            val page = pages[curAddr ushr PAGE_SHIFT]
            val pageOff = curAddr and PAGE_MASK
            val chunk = minOf(PAGE_SIZE - pageOff, out.size - i)
            if (page != null) {
                System.arraycopy(page, pageOff, out, i, chunk)
            }
            i += chunk
        }
        return out
    }

    fun zeroRange(addr: Int, length: Int) {
        var i = 0
        while (i < length) {
            val curAddr = addr + i
            val page = getOrAllocPage(curAddr ushr PAGE_SHIFT)
            val pageOff = curAddr and PAGE_MASK
            val chunk = minOf(PAGE_SIZE - pageOff, length - i)
            page.fill(0, pageOff, pageOff + chunk)
            i += chunk
        }
    }

    fun allocBlock(sizeBytes: Int, requestedBase: Int = 0): Int {
        val alignedSize = ((sizeBytes.coerceAtLeast(1) + PAGE_MASK) and PAGE_MASK.inv())
        var base = if (requestedBase != 0) (requestedBase and PAGE_MASK.inv()) else nextAllocAddr
        while (hasOverlap(base, alignedSize)) {
            base += PAGE_SIZE
        }
        var off = 0
        while (off < alignedSize) {
            getOrAllocPage((base + off) ushr PAGE_SHIFT)
            off += PAGE_SIZE
        }
        allocations[base] = alignedSize
        if (requestedBase == 0 && (base + alignedSize) > nextAllocAddr) {
            nextAllocAddr = base + alignedSize + PAGE_SIZE
        }
        return base
    }

    fun freeBlock(base: Int): Boolean {
        val size = allocations.remove(base) ?: return false
        var off = 0
        while (off < size) {
            pages.remove((base + off) ushr PAGE_SHIFT)
            off += PAGE_SIZE
        }
        return true
    }

    fun getAllocationSize(base: Int): Int? = allocations[base]

    private fun hasOverlap(base: Int, size: Int): Boolean {
        val end = base.toLong() + size.toLong()
        for ((aBase, aSize) in allocations) {
            val aEnd = aBase.toLong() + aSize.toLong()
            if (base.toLong() < aEnd && end > aBase.toLong()) return true
        }
        return false
    }

    fun readCString(addr: Int, maxLen: Int = 8192): String {
        if (addr == 0) return ""
        val bytes = ArrayList<Byte>(64)
        for (i in 0 until maxLen) {
            val b = read8(addr + i)
            if (b == 0) break
            bytes.add(b.toByte())
        }
        return String(bytes.toByteArray(), StandardCharsets.ISO_8859_1)
    }

    fun readWString(addr: Int, maxChars: Int = 4096): String {
        if (addr == 0) return ""
        val sb = StringBuilder()
        for (i in 0 until maxChars) {
            val ch = read16(addr + i * 2)
            if (ch == 0) break
            sb.append(ch.toChar())
        }
        return sb.toString()
    }

    fun writeCString(addr: Int, text: String, maxBytes: Int = Int.MAX_VALUE): Int {
        val raw = text.toByteArray(StandardCharsets.ISO_8859_1)
        val count = minOf(raw.size, (maxBytes - 1).coerceAtLeast(0))
        for (i in 0 until count) write8(addr + i, raw[i].toInt() and 0xFF)
        if (maxBytes > 0) write8(addr + count, 0)
        return count
    }

    fun writeWString(addr: Int, text: String, maxChars: Int = Int.MAX_VALUE): Int {
        val count = minOf(text.length, (maxChars - 1).coerceAtLeast(0))
        for (i in 0 until count) write16(addr + i * 2, text[i].code)
        if (maxChars > 0) write16(addr + count * 2, 0)
        return count
    }
}
