package com.example.pcvm.hw

/**
 * Hardware I/O Port Bus (0x0000..0xFFFF) routing PIT 8253/8254 timers,
 * 8042 keyboard, PPI speaker gate, and VGA DAC/Status registers.
 */
class IoPorts(
    private val mem: MemoryBus,
    private val vga: VgaAdapter,
    private val keyboard: KeyboardController,
    private val speaker: PcSpeaker
) {
    private var pit0Latch = 0
    private var pit0ReadLow = true
    private var pit2LowByte = 0
    private var pit2WaitingHigh = false
    private var port61Value = 0

    fun reset() {
        pit0Latch = 0
        pit0ReadLow = true
        pit2LowByte = 0
        pit2WaitingHigh = false
        port61Value = 0
        speaker.setGate(0)
    }

    fun in8(port: Int): Int {
        return when (port and 0xFFFF) {
            0x0040 -> {
                // PIT channel 0 counter approximation
                val v = if (pit0ReadLow) {
                    pit0Latch = (System.nanoTime() / 838L).toInt() and 0xFFFF
                    pit0ReadLow = false
                    pit0Latch and 0xFF
                } else {
                    pit0ReadLow = true
                    (pit0Latch ushr 8) and 0xFF
                }
                v
            }
            0x0060 -> keyboard.readPort60()
            0x0061 -> port61Value xor 0x10 // Refresh toggle bit 4
            0x0064 -> keyboard.readPort64()
            0x03C9 -> vga.readDacData()
            0x03DA -> vga.readInputStatus1()
            else -> 0xFF
        }
    }

    fun in16(port: Int): Int {
        val lo = in8(port)
        val hi = in8(port + 1)
        return lo or (hi shl 8)
    }

    fun out8(port: Int, value: Int) {
        val v = value and 0xFF
        when (port and 0xFFFF) {
            0x0042 -> {
                if (!pit2WaitingHigh) {
                    pit2LowByte = v
                    pit2WaitingHigh = true
                } else {
                    val divisor = pit2LowByte or (v shl 8)
                    pit2WaitingHigh = false
                    speaker.setPitDivisor(divisor)
                }
            }
            0x0043 -> {
                val channel = (v ushr 6) and 0x03
                if (channel == 2) {
                    pit2WaitingHigh = false
                } else if (channel == 0 && (v and 0x30) == 0) {
                    pit0ReadLow = true
                }
            }
            0x0061 -> {
                port61Value = v
                speaker.setGate(v)
            }
            0x03C7 -> vga.writeDacReadIndex(v)
            0x03C8 -> vga.writeDacWriteIndex(v)
            0x03C9 -> vga.writeDacData(v)
            else -> { /* Ignored unimplemented hardware port */ }
        }
    }

    fun out16(port: Int, value: Int) {
        out8(port, value and 0xFF)
        out8(port + 1, (value ushr 8) and 0xFF)
    }
}
