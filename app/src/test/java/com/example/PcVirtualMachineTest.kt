package com.example

import com.example.pcvm.PcVirtualMachine
import com.example.pcvm.asm.X86Assembler
import com.example.pcvm.cpu.StepOutcome
import com.example.pcvm.dos.BinaryLoader
import com.example.pcvm.dos.BuiltinPrograms
import com.example.pcvm.dos.ExecutableKind
import com.example.pcvm.hw.KeyboardController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
    fun `all builtin x86 programs compile cleanly with zero errors`() {
        val asm = X86Assembler()
        for (spec in BuiltinPrograms.specs) {
            val res = asm.assemble(spec.asmSource)
            assertTrue(
                "${spec.baseName}.ASM failed: ${res.errors.joinToString("; ")}",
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
        assertEquals("Hello from Real x86 Machine Code!", readVgaTextLine(vm, 0))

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

        var steps = 0
        while (steps < 450_000) {
            val out = vm.cpu.step()
            steps++
            assertEquals(StepOutcome.OK, out)
        }
        assertEquals(0x13, vm.vga.videoMode)

        var nonZero = 0
        for (i in 0 until 320 * 200) {
            if (vm.mem.read8(0xA0000 + i) != 0) nonZero++
        }
        assertTrue("Expected Mode 13h framebuffer pixels, got $nonZero", nonZero > 10_000)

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
            MOV AH, 3Ch
            XOR CX, CX
            MOV DX, fname
            INT 21h
            MOV BX, AX
            MOV AH, 40h
            MOV CX, 5
            MOV DX, payload
            INT 21h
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
        assertArrayEquals("X86VM".toByteArray(), vm.disk.readBytes("TEST.DAT")!!)
    }

    @Test
    fun `MZ EXE relocation loads and executes cleanly`() {
        val exe = ByteArray(48)
        exe[0] = 'M'.code.toByte()
        exe[1] = 'Z'.code.toByte()
        exe[6] = 1
        exe[8] = 2
        exe[14] = 0x10
        exe[16] = 0xFE.toByte()
        exe[20] = 0
        exe[22] = 0
        exe[24] = 28
        exe[28] = 1; exe[29] = 0; exe[30] = 0; exe[31] = 0
        exe[32] = 0xB8.toByte()
        exe[33] = 0x00
        exe[34] = 0x00
        exe[35] = 0xCD.toByte()
        exe[36] = 0x20

        val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_mz"))
        val load = BinaryLoader.loadExecutable(vm.cpu, vm.mem, "TEST.EXE", exe)
        assertTrue(load.ok)
        assertEquals("MZ-EXE", load.format)

        assertEquals(StepOutcome.OK, vm.cpu.step())
        assertEquals(0x1010, vm.cpu.regs[0])
        assertEquals(StepOutcome.PROGRAM_EXIT, vm.cpu.step())
    }

    @Test
    fun `Windows PE64 EXE is accurately detected as unsupported 64-bit`() {
        val pe = ByteArray(256)
        pe[0] = 'M'.code.toByte()
        pe[1] = 'Z'.code.toByte()
        pe[0x3C] = 0x80.toByte()
        pe[0x80] = 'P'.code.toByte()
        pe[0x81] = 'E'.code.toByte()
        // Machine = 0x8664 (x86-64)
        pe[0x84] = 0x64
        pe[0x85] = 0x86.toByte()
        pe[0x94] = 0xF0.toByte()
        // Optional header magic = 0x020B (PE32+)
        pe[0x98] = 0x0B
        pe[0x99] = 0x02
        pe[0xDC] = 2 // Windows GUI

        val info = BinaryLoader.inspectBinary("APP64.EXE", pe)
        assertEquals(ExecutableKind.WINDOWS_PE64, info.kind)
        assertFalse(info.runnableInVm)
        assertEquals("x86-64 (64-bit)", info.architecture)
        assertEquals("Windows GUI", info.subsystem)

        val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_pe64"))
        vm.disk.writeBytes("APP64.EXE", pe)
        val res = vm.launchFile("APP64.EXE")
        assertFalse(res.ok)
        assertEquals(ExecutableKind.WINDOWS_PE64, res.inspection?.kind)
    }

    @Test
    fun `32-bit Windows PE32 EXE loads IAT imports executes x86-32 code and prints to VGA`() {
        // Construct a valid 1024-byte 32-bit PE32 executable:
        // Headers: 0x000..0x1FF
        // .text  (RVA 0x1000, Raw 0x200, Size 0x200)
        // .rdata (RVA 0x2000, Raw 0x400, Size 0x200) -> Imports kernel32.dll & msvcrt.dll + strings
        val pe = ByteArray(0x600)
        fun w16(off: Int, v: Int) {
            pe[off] = (v and 0xFF).toByte()
            pe[off + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        fun w32(off: Int, v: Int) {
            pe[off] = (v and 0xFF).toByte()
            pe[off + 1] = ((v ushr 8) and 0xFF).toByte()
            pe[off + 2] = ((v ushr 16) and 0xFF).toByte()
            pe[off + 3] = ((v ushr 24) and 0xFF).toByte()
        }
        fun wStr(off: Int, s: String) {
            for (i in s.indices) pe[off + i] = s[i].code.toByte()
            pe[off + s.length] = 0
        }

        pe[0] = 'M'.code.toByte(); pe[1] = 'Z'.code.toByte()
        w32(0x3C, 0x80) // e_lfanew

        // PE File Header at 0x80
        w32(0x80, 0x00004550) // "PE\0\0"
        w16(0x84, 0x014C)     // IMAGE_FILE_MACHINE_I386
        w16(0x86, 2)          // NumberOfSections = 2
        w16(0x94, 0xE0)       // SizeOfOptionalHeader = 224
        w16(0x96, 0x0102)     // Characteristics

        // Optional Header at 0x98
        w16(0x98, 0x010B)     // Magic = PE32
        w32(0x98 + 16, 0x1000) // AddressOfEntryPoint
        w32(0x98 + 28, 0x00400000) // ImageBase
        w32(0x98 + 32, 0x1000) // SectionAlignment
        w32(0x98 + 36, 0x200)  // FileAlignment
        w32(0x98 + 56, 0x3000) // SizeOfImage
        w32(0x98 + 60, 0x200)  // SizeOfHeaders
        w16(0x98 + 68, 3)      // Subsystem = Windows CUI
        w32(0x98 + 92, 16)     // NumberOfRvaAndSizes
        // DataDirectory[1] = Import Table at optOff + 96 + 8 = 0x100
        w32(0x98 + 104, 0x2000) // Import RVA
        w32(0x98 + 108, 60)     // Import Size

        // Section 1: .text at 0x178
        wStr(0x178, ".text")
        w32(0x178 + 8, 0x200)
        w32(0x178 + 12, 0x1000)
        w32(0x178 + 16, 0x200)
        w32(0x178 + 20, 0x200)

        // Section 2: .rdata at 0x1A0
        wStr(0x1A0, ".rdata")
        w32(0x1A0 + 8, 0x200)
        w32(0x1A0 + 12, 0x2000)
        w32(0x1A0 + 16, 0x200)
        w32(0x1A0 + 20, 0x400)

        // .rdata layout at file offset 0x400 (RVA 0x2000, VA 0x00402000):
        // 0x2000..0x203B: 2 Import Descriptors + 1 null descriptor (3 * 20 = 60 bytes)
        // Desc 0 (kernel32.dll): Name=0x2060, FirstThunk=0x2040
        w32(0x400 + 12, 0x2060)
        w32(0x400 + 16, 0x2040)
        // Desc 1 (msvcrt.dll): Name=0x2070, FirstThunk=0x2050
        w32(0x414 + 12, 0x2070)
        w32(0x414 + 16, 0x2050)

        // Kernel32 IAT at RVA 0x2040 (file 0x440): GetStdHandle, WriteConsoleA, ExitProcess, 0
        w32(0x440, 0x2080)
        w32(0x444, 0x2090)
        w32(0x448, 0x20A2)
        w32(0x44C, 0)

        // Msvcrt IAT at RVA 0x2050 (file 0x450): puts, 0
        w32(0x450, 0x20B0)
        w32(0x454, 0)

        // Strings & Hints in .rdata
        wStr(0x460, "kernel32.dll")
        wStr(0x470, "msvcrt.dll")
        wStr(0x480 + 2, "GetStdHandle")
        wStr(0x490 + 2, "WriteConsoleA")
        wStr(0x4A2 + 2, "ExitProcess")
        wStr(0x4B0 + 2, "puts")
        val msg1 = "Win32 PE32 Active!"
        val msg2 = "MSVCRT puts OK"
        wStr(0x4C0, msg1) // VA 0x004020C0
        wStr(0x4E0, msg2) // VA 0x004020E0

        // .text x86-32 machine code at file 0x200 (VA 0x00401000)
        var pc = 0x200
        fun emit8(b: Int) { pe[pc++] = (b and 0xFF).toByte() }
        fun emit32(v: Int) {
            emit8(v); emit8(v ushr 8); emit8(v ushr 16); emit8(v ushr 24)
        }
        // PUSH -11 (STD_OUTPUT_HANDLE)
        emit8(0x6A); emit8(0xF5)
        // CALL DWORD PTR [0x00402040] (GetStdHandle)
        emit8(0xFF); emit8(0x15); emit32(0x00402040)
        // PUSH 0 (lpReserved)
        emit8(0x6A); emit8(0x00)
        // PUSH 0x00402120 (lpNumberOfCharsWritten)
        emit8(0x68); emit32(0x00402120)
        // PUSH msg1.length
        emit8(0x6A); emit8(msg1.length)
        // PUSH 0x004020C0 (msg1)
        emit8(0x68); emit32(0x004020C0)
        // PUSH EAX (hConsoleOutput)
        emit8(0x50)
        // CALL DWORD PTR [0x00402044] (WriteConsoleA)
        emit8(0xFF); emit8(0x15); emit32(0x00402044)
        // PUSH 0x004020E0 (msg2)
        emit8(0x68); emit32(0x004020E0)
        // CALL DWORD PTR [0x00402050] (msvcrt!puts)
        emit8(0xFF); emit8(0x15); emit32(0x00402050)
        // ADD ESP, 4 (cdecl cleanup)
        emit8(0x83); emit8(0xC4); emit8(0x04)
        // PUSH 42
        emit8(0x6A); emit8(42)
        // CALL DWORD PTR [0x00402048] (ExitProcess)
        emit8(0xFF); emit8(0x15); emit32(0x00402048)

        val info = BinaryLoader.inspectBinary("WINAPP.EXE", pe)
        assertEquals(ExecutableKind.WINDOWS_PE32, info.kind)
        assertTrue(info.runnableInVm)
        assertEquals(listOf("kernel32.dll", "msvcrt.dll"), info.importedDlls)

        val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_pe32_run"))
        val load = com.example.pcvm.pe32.Pe32Loader.loadPe32(
            vm.cpu32, vm.mem32, vm.win32, "WINAPP.EXE", pe, "", info
        )
        assertTrue(load.ok)

        var outcome = StepOutcome.OK
        var steps = 0
        while (steps < 2000) {
            outcome = vm.cpu32.step()
            steps++
            if (outcome != StepOutcome.OK) break
        }
        assertEquals("Fault: ${vm.cpu32.lastFault}", StepOutcome.PROGRAM_EXIT, outcome)
        assertEquals(42, vm.win32.exitCode)

        val screen = (0 until 6).joinToString("\n") { readVgaTextLine(vm, it) }
        assertTrue("Expected Win32 console text in:\n$screen", screen.contains("Win32 PE32 Active!"))
        assertTrue("Expected msvcrt puts text in:\n$screen", screen.contains("MSVCRT puts OK"))
    }

    @Test
    fun `ZIP archive installs into nested folder and launches executable`() {
        val vm = PcVirtualMachine(tempFolder.newFolder("vdisk_zip"))
        val helloBytes = vm.disk.readBytes("HELLO.COM")!!

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("BIN/APP.COM"))
                zos.write(helloBytes)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("DATA.TXT"))
                zos.write("Sample data".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        val installRes = vm.installZipPackage("MYGAME.ZIP", ByteArrayInputStream(zipBytes))
        assertTrue(installRes.ok)
        assertEquals(2, installRes.filesExtracted)
        assertTrue(installRes.executablesFound.any { it.endsWith("APP.COM", ignoreCase = true) })

        val exePath = installRes.executablesFound.first()
        val load = vm.launchFile("C:/$exePath")
        assertTrue(load.ok)
        vm.powerOff()
    }
}
