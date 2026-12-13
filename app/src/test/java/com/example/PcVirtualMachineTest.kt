package com.example

import com.example.pcvm.PcVirtualMachine
import com.example.pcvm.asm.X86Assembler
import com.example.pcvm.cpu.StepOutcome
import com.example.pcvm.dos.BinaryLoader
import com.example.pcvm.dos.BuiltinPrograms
import com.example.pcvm.hw.KeyboardController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcVirtualMachineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun readVgaTextLine(vm: PcVirtualMachine, row: Int): String {
        val sb = StringBuilder()
        val base = 0xB8000 + row * 80 * 2
        for (c in 0 until 80) {
            sb.append((vm.mem.read8(base + c * 2)).toChar())
        }
        return sb.toString().trimEnd()
    }

    @Test
    fun `all builtin x86 assembly programs compile cleanly with zero errors`() {
        val asm = X86Assembler()
        for (spec in BuiltinPrograms.specs) {
            val res = asm.assemble(spec.asmSource)
            assertTrue(
                "${spec.baseName}.ASM failed to assemble: ${res.errors.joinToString("; ")}",
                res.ok
            )
            assertTrue("${spec.baseName}.COM should be non-empty", res.bytes.isNotEmpty())
        }
    }

    @Test
    fun `HELLO COM executes real x86 instructions and prints to VGA VRAM`() {
        val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_hello"))
        val bytes = vm.disk.readBytes("HELLO.COM")!!
        val load = BinaryLoader.loadExecutable(vm.cpu, vm.mem, "HELLO.COM", bytes)
        assertTrue(load.ok)

        var outcome = StepOutcome.OK
        var steps = 0
        while (steps < 5000) {
            outcome = vm.cpu.step()
            steps++
            if (outcome != StepOutcome.OK) break
        }
        assertEquals(StepOutcome.WAIT_FOR_KEY, outcome)

        val line0 = readVgaTextLine(vm, 0)
        assertEquals("Hello from Real x86 Machine Code!", line0)

        vm.keyboard.enqueueKey(' '.code, KeyboardController.SCAN_SPACE)
        while (steps < 6000) {
            outcome = vm.cpu.step()
            steps++
            if (outcome != StepOutcome.OK) break
        }
        assertEquals(StepOutcome.PROGRAM_EXIT, outcome)
    }

    @Test
    fun `SYSINFO COM queries DOS version and BIOS RAM`() {
        val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_sysinfo"))
        val bytes = vm.disk.readBytes("SYSINFO.COM")!!
        BinaryLoader.loadExecutable(vm.cpu, vm.mem, "SYSINFO.COM", bytes)

        var outcome = StepOutcome.OK
        var steps = 0
        while (steps < 20_000) {
            outcome = vm.cpu.step()
            steps++
            if (outcome != StepOutcome.OK) break
        }
        assertEquals(StepOutcome.WAIT_FOR_KEY, outcome)

        val screenText = (0 until 12).joinToString("\n") { readVgaTextLine(vm, it) }
        assertTrue("Expected DOS 5.0 in:\n$screenText", screenText.contains("5.0"))
        assertTrue("Expected 640 KB in:\n$screenText", screenText.contains("640 KB"))
    }

    @Test
    fun `PLASMA COM enters Mode 13h writes pixels and exits on ESC`() {
        val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_plasma"))
        val bytes = vm.disk.readBytes("PLASMA.COM")!!
        BinaryLoader.loadExecutable(vm.cpu, vm.mem, "PLASMA.COM", bytes)

        // Execute enough cycles to complete at least 1 full 320x200 frame (~400k cycles)
        var steps = 0
        while (steps < 450_000) {
            val out = vm.cpu.step()
            steps++
            assertEquals(StepOutcome.OK, out)
        }
        assertEquals(0x13, vm.vga.videoMode)

        // Verify non-zero pixels rendered into VGA 0xA0000 linear framebuffer
        var nonZero = 0
        for (i in 0 until 320 * 200) {
            if (vm.mem.read8(0xA0000 + i) != 0) nonZero++
        }
        assertTrue("Expected Mode 13h framebuffer pixels, got $nonZero", nonZero > 10_000)

        // Send ESC to exit cleanly
        vm.keyboard.enqueueKey(27, KeyboardController.SCAN_ESC)
        var outcome = StepOutcome.OK
        while (steps < 1_000_000) {
            outcome = vm.cpu.step()
            steps++
            if (outcome != StepOutcome.OK) break
        }
        assertEquals(StepOutcome.PROGRAM_EXIT, outcome)
        assertEquals(0x03, vm.vga.videoMode)
    }

    @Test
    fun `SNAKE PONG and BRICK boot and respond to ESC exit`() {
        for (prog in listOf("SNAKE.COM", "PONG.COM", "BRICK.COM")) {
            val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_$prog"))
            val bytes = vm.disk.readBytes(prog)!!
            val load = BinaryLoader.loadExecutable(vm.cpu, vm.mem, prog, bytes)
            assertTrue("$prog failed load", load.ok)

            var steps = 0
            while (steps < 120_000) {
                val out = vm.cpu.step()
                steps++
                assertTrue("$prog faulted: ${vm.cpu.lastFault}", out == StepOutcome.OK)
            }

            vm.keyboard.enqueueKey(27, KeyboardController.SCAN_ESC)
            var outcome = StepOutcome.OK
            while (steps < 400_000) {
                outcome = vm.cpu.step()
                steps++
                if (outcome != StepOutcome.OK) break
            }
            assertEquals("$prog did not exit on ESC", StepOutcome.PROGRAM_EXIT, outcome)
        }
    }

    @Test
    fun `DOS INT 21h file creation write and read work on VirtualDisk`() {
        val asm = X86Assembler()
        val source = """
            ORG 100h
            ; Create TEST.DAT
            MOV AH, 3Ch
            XOR CX, CX
            MOV DX, fname
            INT 21h
            MOV BX, AX
            ; Write 5 bytes
            MOV AH, 40h
            MOV CX, 5
            MOV DX, payload
            INT 21h
            ; Close
            MOV AH, 3Eh
            INT 21h
            INT 20h
            fname   DB 'TEST.DAT', 0
            payload DB 'X86VM'
        """.trimIndent()
        val compiled = asm.assemble(source)
        assertTrue(compiled.errors.joinToString(), compiled.ok)

        val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_io"))
        BinaryLoader.loadExecutable(vm.cpu, vm.mem, "IO.COM", compiled.bytes)
        var steps = 0
        var out = StepOutcome.OK
        while (steps < 1000) {
            out = vm.cpu.step()
            steps++
            if (out != StepOutcome.OK) break
        }
        assertEquals(StepOutcome.PROGRAM_EXIT, out)
        val written = vm.disk.readBytes("TEST.DAT")!!
        assertArrayEquals("X86VM".toByteArray(), written)
    }

    @Test
    fun `MZ EXE relocation loads and executes cleanly`() {
        // Minimal 32-byte MZ header + 1 relocation + code: MOV AX, 1234h; INT 20h
        val exe = ByteArray(48)
        exe[0] = 'M'.code.toByte()
        exe[1] = 'Z'.code.toByte()
        exe[6] = 1 // 1 relocation entry
        exe[8] = 2 // 2 header paragraphs = 32 bytes
        exe[14] = 0x10 // init SS
        exe[16] = 0xFE.toByte() // init SP = 0x00FE
        exe[20] = 0 // init IP = 0
        exe[22] = 0 // init CS = 0
        exe[24] = 28 // reloc table offset = 28
        // Reloc entry at 28: offset=1, seg=0 (relocate word at CS:0001)
        exe[28] = 1; exe[29] = 0; exe[30] = 0; exe[31] = 0
        // Code at offset 32: B8 00 00 (MOV AX, 0000 -> relocated to 1010h), CD 20 (INT 20h)
        exe[32] = 0xB8.toByte()
        exe[33] = 0x00
        exe[34] = 0x00
        exe[35] = 0xCD.toByte()
        exe[36] = 0x20

        val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_mz"))
        val load = BinaryLoader.loadExecutable(vm.cpu, vm.mem, "TEST.EXE", exe)
        assertTrue(load.ok)
        assertEquals("MZ-EXE", load.format)

        assertEquals(StepOutcome.OK, vm.cpu.step()) // MOV AX, 1010h
        assertEquals(0x1010, vm.cpu.regs[0])
        assertEquals(StepOutcome.PROGRAM_EXIT, vm.cpu.step()) // INT 20h
    }
}
