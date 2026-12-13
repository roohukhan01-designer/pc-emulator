package com.example.pcvm.hw

/**
 * Emulated VGA Video Adapter supporting:
 * - Mode 03h: 80x25 16-color text mode (0xB8000) rendered at 640x400 ARGB
 * - Mode 13h: 320x200 256-color linear framebuffer (0xA0000) with programmable DAC
 */
class VgaAdapter(private val mem: MemoryBus) {
    @Volatile
    var videoMode: Int = 0x03
        private set

    @Volatile
    var cursorRow: Int = 0

    @Volatile
    var cursorCol: Int = 0

    @Volatile
    var cursorVisible: Boolean = true

    // 256-entry ARGB VGA DAC palette
    val dacPalette = IntArray(256)

    // DAC port state (3C7/3C8/3C9)
    private var dacWriteIndex = 0
    private var dacWriteComponent = 0
    private val dacWriteRgb = IntArray(3)
    private var dacReadIndex = 0
    private var dacReadComponent = 0

    // CGA 16-color text palette
    val textPalette = intArrayOf(
        0xFF000000.toInt(), // 0 Black
        0xFF0000AA.toInt(), // 1 Blue
        0xFF00AA00.toInt(), // 2 Green
        0xFF00AAAA.toInt(), // 3 Cyan
        0xFFAA0000.toInt(), // 4 Red
        0xFFAA00AA.toInt(), // 5 Magenta
        0xFFAA5500.toInt(), // 6 Brown
        0xFFAAAAAA.toInt(), // 7 Light Gray
        0xFF555555.toInt(), // 8 Dark Gray
        0xFF5555FF.toInt(), // 9 Light Blue
        0xFF55FF55.toInt(), // 10 Light Green
        0xFF55FFFF.toInt(), // 11 Light Cyan
        0xFFFF5555.toInt(), // 12 Light Red
        0xFFFF55FF.toInt(), // 13 Light Magenta
        0xFFFFFF55.toInt(), // 14 Yellow
        0xFFFFFFFF.toInt()  // 15 White
    )

    val textPixels = IntArray(640 * 400)
    val gfxPixels = IntArray(320 * 200)

    private var retraceCounter = 0

    init {
        resetPalette()
    }

    fun reset() {
        setMode(0x03)
        resetPalette()
        cursorRow = 0
        cursorCol = 0
        cursorVisible = true
    }

    fun setMode(mode: Int) {
        videoMode = mode and 0x7F
        mem.write8(0x0449, videoMode)
        if (videoMode == 0x13) {
            mem.write16(0x044A, 40)
            mem.clearGraphicsScreen(0)
        } else {
            mem.write16(0x044A, 80)
            mem.clearTextScreen(0x07)
            cursorRow = 0
            cursorCol = 0
            syncBdaCursor()
        }
        mem.textDirty = true
        mem.gfxDirty = true
    }

    fun resetPalette() {
        // 0..15: Standard CGA/EGA 16 colors
        for (i in 0..15) {
            dacPalette[i] = textPalette[i]
        }
        // 16..31: Grayscale ramp
        for (i in 0..15) {
            val v = (i * 255) / 15
            dacPalette[16 + i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        // 32..247: Standard VGA 6x6x6 / HSV rainbow spectrum approximation
        var idx = 32
        for (r in 0..5) {
            for (g in 0..5) {
                for (b in 0..5) {
                    val rr = (r * 255) / 5
                    val gg = (g * 255) / 5
                    val bb = (b * 255) / 5
                    dacPalette[idx++] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
        // 248..255: Black
        for (i in 248..255) {
            dacPalette[i] = 0xFF000000.toInt()
        }
    }

    fun writeDacReadIndex(index: Int) {
        dacReadIndex = index and 0xFF
        dacReadComponent = 0
    }

    fun writeDacWriteIndex(index: Int) {
        dacWriteIndex = index and 0xFF
        dacWriteComponent = 0
    }

    fun writeDacData(value6Bit: Int) {
        val v8 = ((value6Bit and 0x3F) * 255) / 63
        dacWriteRgb[dacWriteComponent] = v8
        dacWriteComponent++
        if (dacWriteComponent == 3) {
            dacPalette[dacWriteIndex] =
                (0xFF shl 24) or (dacWriteRgb[0] shl 16) or (dacWriteRgb[1] shl 8) or dacWriteRgb[2]
            dacWriteIndex = (dacWriteIndex + 1) and 0xFF
            dacWriteComponent = 0
            mem.gfxDirty = true
        }
    }

    fun readDacData(): Int {
        val argb = dacPalette[dacReadIndex]
        val c8 = when (dacReadComponent) {
            0 -> (argb ushr 16) and 0xFF
            1 -> (argb ushr 8) and 0xFF
            else -> argb and 0xFF
        }
        dacReadComponent++
        if (dacReadComponent == 3) {
            dacReadComponent = 0
            dacReadIndex = (dacReadIndex + 1) and 0xFF
        }
        return (c8 * 63) / 255
    }

    fun readInputStatus1(): Int {
        // Toggle bit 3 (VSync) and bit 0 (Display Enable) periodically so VSync loops never stall
        retraceCounter = (retraceCounter + 1) and 0x1F
        return if (retraceCounter < 8) 0x09 else 0x00
    }

    fun syncBdaCursor() {
        mem.write8(0x0450, cursorCol.coerceIn(0, 79))
        mem.write8(0x0451, cursorRow.coerceIn(0, 24))
    }

    fun teletypeOutput(ch: Int, attr: Int = 0x07) {
        val c = ch and 0xFF
        when (c) {
            0x07 -> { /* Bell - ignored or brief pulse */ }
            0x08 -> {
                if (cursorCol > 0) {
                    cursorCol--
                } else if (cursorRow > 0) {
                    cursorRow--
                    cursorCol = 79
                }
            }
            0x09 -> {
                val nextTab = ((cursorCol / 8) + 1) * 8
                cursorCol = nextTab.coerceAtMost(79)
            }
            0x0A -> {
                cursorRow++
                if (cursorRow >= 25) {
                    scrollUp(1, attr)
                    cursorRow = 24
                }
            }
            0x0D -> {
                cursorCol = 0
            }
            else -> {
                val pos = 0xB8000 + (cursorRow * 80 + cursorCol) * 2
                mem.ram[pos] = c.toByte()
                mem.ram[pos + 1] = attr.toByte()
                cursorCol++
                if (cursorCol >= 80) {
                    cursorCol = 0
                    cursorRow++
                    if (cursorRow >= 25) {
                        scrollUp(1, attr)
                        cursorRow = 24
                    }
                }
            }
        }
        syncBdaCursor()
        mem.textDirty = true
    }

    fun scrollUp(lines: Int, attr: Int = 0x07, top: Int = 0, left: Int = 0, bottom: Int = 24, right: Int = 79) {
        val n = if (lines <= 0) (bottom - top + 1) else lines
        val base = 0xB8000
        for (r in top..bottom) {
            val srcRow = r + n
            for (c in left..right) {
                val dstIdx = base + (r * 80 + c) * 2
                if (srcRow <= bottom) {
                    val srcIdx = base + (srcRow * 80 + c) * 2
                    mem.ram[dstIdx] = mem.ram[srcIdx]
                    mem.ram[dstIdx + 1] = mem.ram[srcIdx + 1]
                } else {
                    mem.ram[dstIdx] = 0x20
                    mem.ram[dstIdx + 1] = attr.toByte()
                }
            }
        }
        mem.textDirty = true
    }

    fun scrollDown(lines: Int, attr: Int = 0x07, top: Int = 0, left: Int = 0, bottom: Int = 24, right: Int = 79) {
        val n = if (lines <= 0) (bottom - top + 1) else lines
        val base = 0xB8000
        for (r in bottom downTo top) {
            val srcRow = r - n
            for (c in left..right) {
                val dstIdx = base + (r * 80 + c) * 2
                if (srcRow >= top) {
                    val srcIdx = base + (srcRow * 80 + c) * 2
                    mem.ram[dstIdx] = mem.ram[srcIdx]
                    mem.ram[dstIdx + 1] = mem.ram[srcIdx + 1]
                } else {
                    mem.ram[dstIdx] = 0x20
                    mem.ram[dstIdx + 1] = attr.toByte()
                }
            }
        }
        mem.textDirty = true
    }

    fun renderTextFrame(showCursorBlink: Boolean): IntArray {
        val base = 0xB8000
        for (row in 0 until 25) {
            for (col in 0 until 80) {
                val cell = base + (row * 80 + col) * 2
                val ch = mem.ram[cell].toInt() and 0xFF
                val attr = mem.ram[cell + 1].toInt() and 0xFF
                val fg = textPalette[attr and 0x0F]
                val bg = textPalette[(attr ushr 4) and 0x07]
                val isCursorHere = cursorVisible && showCursorBlink && row == cursorRow && col == cursorCol

                val baseY = row * 16
                val baseX = col * 8
                for (py in 0 until 16) {
                    val rowBits = Cp437Font.rowMask(ch, py)
                    val yOff = (baseY + py) * 640 + baseX
                    val cursorLine = isCursorHere && py >= 13
                    for (px in 0 until 8) {
                        val lit = ((rowBits ushr (7 - px)) and 1) == 1
                        textPixels[yOff + px] = if (cursorLine) {
                            if (lit) bg else fg
                        } else {
                            if (lit) fg else bg
                        }
                    }
                }
            }
        }
        mem.textDirty = false
        return textPixels
    }

    fun renderGraphicsFrame(): IntArray {
        val base = 0xA0000
        for (i in 0 until 320 * 200) {
            val idx = mem.ram[base + i].toInt() and 0xFF
            gfxPixels[i] = dacPalette[idx]
        }
        mem.gfxDirty = false
        return gfxPixels
    }
}
