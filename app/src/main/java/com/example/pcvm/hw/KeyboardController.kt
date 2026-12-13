package com.example.pcvm.hw

import kotlin.collections.ArrayDeque

data class KeyEventCode(
    val ascii: Int,
    val scanCode: Int
)

/**
 * Emulates the 8042 PS/2 keyboard controller + BIOS keyboard ring buffer.
 */
class KeyboardController {
    private val queue = ArrayDeque<KeyEventCode>()
    @Volatile
    var lastScanCode: Int = 0
        private set

    @Volatile
    var outputReady: Boolean = false
        private set

    @Volatile
    var shiftFlags: Int = 0

    @Synchronized
    fun enqueueKey(ascii: Int, scanCode: Int) {
        if (queue.size < 64) {
            queue.addLast(KeyEventCode(ascii and 0xFF, scanCode and 0xFF))
        }
        lastScanCode = scanCode and 0xFF
        outputReady = true
    }

    @Synchronized
    fun enqueueChar(ch: Char) {
        val code = ch.code
        val scan = when (ch) {
            '\n', '\r' -> return enqueueKey(0x0D, 0x1C)
            '\b' -> return enqueueKey(0x08, 0x0E)
            '\t' -> return enqueueKey(0x09, 0x0F)
            ' ' -> 0x39
            in 'a'..'z', in 'A'..'Z' -> letterScan(ch.uppercaseChar())
            in '1'..'9' -> 0x02 + (ch - '1')
            '0' -> 0x0B
            else -> 0x00
        }
        enqueueKey(code, scan)
    }

    @Synchronized
    fun releaseKey(scanCode: Int) {
        lastScanCode = (scanCode and 0x7F) or 0x80
        outputReady = false
    }

    @Synchronized
    fun pollKey(): KeyEventCode? {
        val k = if (queue.isNotEmpty()) queue.removeFirst() else null
        outputReady = queue.isNotEmpty()
        return k
    }

    @Synchronized
    fun peekKey(): KeyEventCode? = queue.firstOrNull()

    @Synchronized
    fun hasKey(): Boolean = queue.isNotEmpty()

    @Synchronized
    fun clear() {
        queue.clear()
        lastScanCode = 0
        outputReady = false
        shiftFlags = 0
    }

    fun readPort60(): Int {
        outputReady = false
        return lastScanCode
    }

    fun readPort64(): Int = if (outputReady) 0x01 else 0x00

    companion object {
        const val SCAN_ESC = 0x01
        const val SCAN_BACKSPACE = 0x0E
        const val SCAN_TAB = 0x0F
        const val SCAN_ENTER = 0x1C
        const val SCAN_SPACE = 0x39
        const val SCAN_F1 = 0x3B
        const val SCAN_F2 = 0x3C
        const val SCAN_F3 = 0x3D
        const val SCAN_F4 = 0x3E
        const val SCAN_F5 = 0x3F
        const val SCAN_F10 = 0x44
        const val SCAN_UP = 0x48
        const val SCAN_LEFT = 0x4B
        const val SCAN_RIGHT = 0x4D
        const val SCAN_DOWN = 0x50

        fun letterScan(c: Char): Int = when (c) {
            'Q' -> 0x10; 'W' -> 0x11; 'E' -> 0x12; 'R' -> 0x13; 'T' -> 0x14
            'Y' -> 0x15; 'U' -> 0x16; 'I' -> 0x17; 'O' -> 0x18; 'P' -> 0x19
            'A' -> 0x1E; 'S' -> 0x1F; 'D' -> 0x20; 'F' -> 0x21; 'G' -> 0x22
            'H' -> 0x23; 'J' -> 0x24; 'K' -> 0x25; 'L' -> 0x26
            'Z' -> 0x2C; 'X' -> 0x2D; 'C' -> 0x2E; 'V' -> 0x2F; 'B' -> 0x30
            'N' -> 0x31; 'M' -> 0x32
            else -> 0x00
        }
    }
}
