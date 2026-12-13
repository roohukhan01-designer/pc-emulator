package com.example.pcvm.pe32

import com.example.pcvm.cpu.StepOutcome
import com.example.pcvm.cpu32.VirtualMemory32
import com.example.pcvm.cpu32.Win32ThunkHandler
import com.example.pcvm.cpu32.X86Cpu32
import com.example.pcvm.dos.VirtualDisk
import com.example.pcvm.hw.KeyboardController
import com.example.pcvm.hw.VgaAdapter
import java.io.RandomAccessFile

private data class ImportedApi(
    val id: Int,
    val dll: String,
    val name: String,
    val ordinal: Int
)

private data class OpenWinFile(
    val handle: Int,
    val raf: RandomAccessFile,
    val path: String
)

/**
 * Genuine Win32 API compatibility layer for 32-bit x86 PE32 executables.
 * Connects kernel32, user32, msvcrt, gdi32, advapi32, shell32, and ole32 calls
 * to the virtual C: drive, VGA monitor, keyboard queue, and 32-bit heap/memory.
 */
class Win32Runtime(
    private val mem: VirtualMemory32,
    private val vga: VgaAdapter,
    private val keyboard: KeyboardController,
    private val disk: VirtualDisk
) : Win32ThunkHandler {

    private val imports = ArrayList<ImportedApi>()
    private val importKeyToId = HashMap<String, Int>()
    private val tlsSlots = IntArray(64)
    private var nextTlsSlot = 1
    private val openFiles = HashMap<Int, OpenWinFile>()
    private var nextFileHandle = 0x100
    private val heapSizes = HashMap<Int, Int>()

    private var scratchPtr = 0x00800000
    private var cmdLinePtrA = 0
    private var cmdLinePtrW = 0
    private var modulePathPtrA = 0
    private var modulePathPtrW = 0
    private var envPtrA = 0
    private var envPtrW = 0

    var lastError: Int = 0
    var exitCode: Int = 0
    var exitRequested: Boolean = false
        private set
    var startMs: Long = System.currentTimeMillis()
        private set
    val missingApis = LinkedHashSet<String>()

    fun reset(programName: String = "PROGRAM.EXE", args: String = "") {
        closeAllFiles()
        imports.clear()
        importKeyToId.clear()
        tlsSlots.fill(0)
        nextTlsSlot = 1
        nextFileHandle = 0x100
        heapSizes.clear()
        scratchPtr = 0x00800000
        lastError = 0
        exitCode = 0
        exitRequested = false
        startMs = System.currentTimeMillis()
        missingApis.clear()

        mem.allocBlock(64 * 1024, scratchPtr)
        val fullExePath = "C:\\$programName"
        val fullCmd = if (args.isBlank()) "\"$fullExePath\"" else "\"$fullExePath\" $args"
        modulePathPtrA = allocCString(fullExePath)
        modulePathPtrW = allocWString(fullExePath)
        cmdLinePtrA = allocCString(fullCmd)
        cmdLinePtrW = allocWString(fullCmd)

        envPtrA = allocScratch(64)
        mem.writeCString(envPtrA, "PATH=C:\\\u0000SYSTEMROOT=C:\\WINDOWS\u0000")
        envPtrW = allocScratch(128)
        mem.writeWString(envPtrW, "PATH=C:\\\u0000SYSTEMROOT=C:\\WINDOWS\u0000")
    }

    fun closeAllFiles() {
        openFiles.values.forEach { runCatching { it.raf.close() } }
        openFiles.clear()
    }

    fun allocScratch(bytes: Int): Int {
        val aligned = ((bytes + 15) and 15.inv()).coerceAtLeast(16)
        val addr = scratchPtr
        scratchPtr += aligned
        if (((addr + aligned) ushr 16) > (addr ushr 16)) {
            mem.allocBlock(64 * 1024, (addr + aligned) and 0xFFFF0000.toInt())
        }
        return addr
    }

    private fun allocCString(s: String): Int {
        val ptr = allocScratch(s.length + 2)
        mem.writeCString(ptr, s)
        return ptr
    }

    private fun allocWString(s: String): Int {
        val ptr = allocScratch((s.length + 2) * 2)
        mem.writeWString(ptr, s)
        return ptr
    }

    fun getModulePathPtrA(): Int = modulePathPtrA

    fun registerImport(dllName: String, funcName: String?, ordinal: Int): Int {
        val normDll = dllName.lowercase()
        val normFunc = funcName ?: "ORD_$ordinal"
        val key = "$normDll!$normFunc"
        val id = importKeyToId.getOrPut(key) {
            val newId = imports.size
            imports.add(ImportedApi(newId, normDll, normFunc, ordinal))
            newId
        }
        return VirtualMemory32.THUNK_BASE + id * 4
    }

    fun writeConsoleText(text: String, attr: Int = 0x07) {
        for (ch in text) {
            when (ch) {
                '\n' -> {
                    vga.teletypeOutput(0x0D, attr)
                    vga.teletypeOutput(0x0A, attr)
                }
                '\r' -> {}
                else -> vga.teletypeOutput(ch.code and 0xFF, attr)
            }
        }
    }

    fun pollCharBlocking(): Int {
        val key = keyboard.pollKey()
        return if (key != null) (key.ascii and 0xFF) else 0
    }

    fun heapAllocBytes(size: Int): Int {
        val ptr = mem.allocBlock(size.coerceAtLeast(16))
        heapSizes[ptr] = size.coerceAtLeast(16)
        return ptr
    }

    fun heapReallocBytes(oldPtr: Int, newSize: Int): Int {
        if (oldPtr == 0) return heapAllocBytes(newSize)
        val oldSize = heapSizes[oldPtr] ?: 0
        val newPtr = heapAllocBytes(newSize)
        if (oldSize > 0) {
            val copyLen = minOf(oldSize, newSize)
            mem.writeBytes(newPtr, mem.readBytes(oldPtr, copyLen))
        }
        heapFreePtr(oldPtr)
        return newPtr
    }

    fun heapFreePtr(ptr: Int): Boolean {
        if (ptr == 0) return true
        heapSizes.remove(ptr)
        return mem.freeBlock(ptr)
    }

    fun requestExit(code: Int) {
        exitCode = code
        exitRequested = true
    }

    override fun invoke(apiId: Int, cpu: X86Cpu32): StepOutcome {
        val api = imports.getOrNull(apiId)
        if (api == null) {
            cpu.lastFault = "Unknown Win32 thunk ID $apiId"
            return StepOutcome.FAULT
        }

        val sp = cpu.regs[X86Cpu32.ESP]
        val retAddr = mem.read32(sp)
        fun arg(i: Int): Int = mem.read32(sp + 4 + i * 4)

        // Check cdecl C-runtime DLLs first (caller pops args)
        if (api.dll.startsWith("msvcrt") || api.dll.startsWith("ucrtbase") || api.dll.startsWith("vcruntime")) {
            val handled = Win32Msvcrt.handle(api.name, cpu, mem, this)
            if (exitRequested) return StepOutcome.PROGRAM_EXIT
            if (!handled) {
                recordMissing(api)
                cpu.regs[X86Cpu32.EAX] = 0
            }
            cpu.regs[X86Cpu32.ESP] = sp + 4
            cpu.eip = retAddr
            return StepOutcome.OK
        }

        // stdcall Win32 APIs (callee pops retAddr + N * 4)
        var popArgs = -1 // -1 means unhandled
        when (api.name) {
            // --- Process / Exit / Module ---
            "ExitProcess", "TerminateProcess" -> {
                exitCode = if (api.name == "ExitProcess") arg(0) else arg(1)
                exitRequested = true
                return StepOutcome.PROGRAM_EXIT
            }
            "GetCurrentProcess" -> { cpu.regs[X86Cpu32.EAX] = -1; popArgs = 0 }
            "GetCurrentProcessId" -> { cpu.regs[X86Cpu32.EAX] = 1000; popArgs = 0 }
            "GetCurrentThread" -> { cpu.regs[X86Cpu32.EAX] = -2; popArgs = 0 }
            "GetCurrentThreadId" -> { cpu.regs[X86Cpu32.EAX] = 1001; popArgs = 0 }
            "GetCommandLineA" -> { cpu.regs[X86Cpu32.EAX] = cmdLinePtrA; popArgs = 0 }
            "GetCommandLineW" -> { cpu.regs[X86Cpu32.EAX] = cmdLinePtrW; popArgs = 0 }
            "GetEnvironmentStrings", "GetEnvironmentStringsA" -> { cpu.regs[X86Cpu32.EAX] = envPtrA; popArgs = 0 }
            "GetEnvironmentStringsW" -> { cpu.regs[X86Cpu32.EAX] = envPtrW; popArgs = 0 }
            "FreeEnvironmentStringsA", "FreeEnvironmentStringsW" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 1 }
            "GetStartupInfoA", "GetStartupInfoW" -> {
                val ptr = arg(0)
                if (ptr != 0) {
                    mem.zeroRange(ptr, 68)
                    mem.write32(ptr, 68)
                }
                popArgs = 1
            }
            "GetModuleHandleA", "GetModuleHandleW" -> {
                val p = arg(0)
                cpu.regs[X86Cpu32.EAX] = if (p == 0) mem.read32(VirtualMemory32.PEB_BASE + 0x08) else 0x71000000
                popArgs = 1
            }
            "LoadLibraryA", "LoadLibraryW" -> {
                val name = if (api.name.endsWith("W")) mem.readWString(arg(0)) else mem.readCString(arg(0))
                val modId = name.lowercase().hashCode() and 0x00FFFFFF
                cpu.regs[X86Cpu32.EAX] = 0x71000000 or modId
                popArgs = 1
            }
            "LoadLibraryExA", "LoadLibraryExW" -> {
                val name = if (api.name.endsWith("W")) mem.readWString(arg(0)) else mem.readCString(arg(0))
                val modId = name.lowercase().hashCode() and 0x00FFFFFF
                cpu.regs[X86Cpu32.EAX] = 0x71000000 or modId
                popArgs = 3
            }
            "FreeLibrary" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 1 }
            "GetProcAddress" -> {
                val fn = mem.readCString(arg(1))
                cpu.regs[X86Cpu32.EAX] = registerImport("kernel32.dll", fn, 0)
                popArgs = 2
            }
            "GetModuleFileNameA" -> {
                val buf = arg(1); val size = arg(2).coerceAtLeast(0)
                val s = mem.readCString(modulePathPtrA)
                cpu.regs[X86Cpu32.EAX] = mem.writeCString(buf, s, size)
                popArgs = 3
            }
            "GetModuleFileNameW" -> {
                val buf = arg(1); val size = arg(2).coerceAtLeast(0)
                val s = mem.readWString(modulePathPtrW)
                cpu.regs[X86Cpu32.EAX] = mem.writeWString(buf, s, size)
                popArgs = 3
            }

            // --- Console & File I/O ---
            "AllocConsole", "FreeConsole" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 0 }
            "SetConsoleTitleA", "SetConsoleTitleW" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 1 }
            "GetStdHandle" -> {
                cpu.regs[X86Cpu32.EAX] = when (arg(0)) {
                    -10 -> 1 // STD_INPUT
                    -11 -> 2 // STD_OUTPUT
                    -12 -> 3 // STD_ERROR
                    else -> -1
                }
                popArgs = 1
            }
            "GetConsoleMode" -> {
                val ptr = arg(1)
                if (ptr != 0) mem.write32(ptr, 0x07)
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 2
            }
            "SetConsoleMode" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 2 }
            "GetFileType" -> {
                val h = arg(0)
                cpu.regs[X86Cpu32.EAX] = if (h in 1..3) 2 /* CHAR */ else 1 /* DISK */
                popArgs = 1
            }
            "WriteConsoleA" -> {
                val buf = arg(1); val len = arg(2).coerceIn(0, 65536); val writtenPtr = arg(3)
                val text = String(mem.readBytes(buf, len), Charsets.ISO_8859_1)
                writeConsoleText(text, 0x07)
                if (writtenPtr != 0) mem.write32(writtenPtr, len)
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 5
            }
            "WriteConsoleW" -> {
                val buf = arg(1); val len = arg(2).coerceIn(0, 32768); val writtenPtr = arg(3)
                val sb = StringBuilder(len)
                for (i in 0 until len) sb.append(mem.read16(buf + i * 2).toChar())
                writeConsoleText(sb.toString(), 0x07)
                if (writtenPtr != 0) mem.write32(writtenPtr, len)
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 5
            }
            "WriteFile" -> {
                val h = arg(0); val buf = arg(1); val len = arg(2).coerceIn(0, 65536); val writtenPtr = arg(3)
                if (h == 2 || h == 3) {
                    val text = String(mem.readBytes(buf, len), Charsets.ISO_8859_1)
                    writeConsoleText(text, if (h == 3) 0x0C else 0x07)
                    if (writtenPtr != 0) mem.write32(writtenPtr, len)
                    cpu.regs[X86Cpu32.EAX] = 1
                } else {
                    val of = openFiles[h]
                    if (of != null) {
                        of.raf.write(mem.readBytes(buf, len))
                        if (writtenPtr != 0) mem.write32(writtenPtr, len)
                        cpu.regs[X86Cpu32.EAX] = 1
                    } else {
                        lastError = 6 // ERROR_INVALID_HANDLE
                        cpu.regs[X86Cpu32.EAX] = 0
                    }
                }
                popArgs = 5
            }
            "ReadConsoleA" -> {
                val buf = arg(1); val maxChars = arg(2).coerceIn(1, 256); val readPtr = arg(3)
                val k = keyboard.pollKey()
                if (k != null) {
                    mem.write8(buf, k.ascii and 0xFF)
                    if (readPtr != 0) mem.write32(readPtr, 1)
                } else {
                    if (readPtr != 0) mem.write32(readPtr, 0)
                }
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 5
            }
            "ReadFile" -> {
                val h = arg(0); val buf = arg(1); val toRead = arg(2).coerceIn(0, 1_048_576); val readPtr = arg(3)
                val of = openFiles[h]
                if (of != null) {
                    val tmp = ByteArray(toRead)
                    val got = of.raf.read(tmp).coerceAtLeast(0)
                    if (got > 0) mem.writeBytes(buf, tmp, 0, got)
                    if (readPtr != 0) mem.write32(readPtr, got)
                    cpu.regs[X86Cpu32.EAX] = 1
                } else {
                    if (readPtr != 0) mem.write32(readPtr, 0)
                    cpu.regs[X86Cpu32.EAX] = 0
                }
                popArgs = 5
            }
            "CreateFileA", "CreateFileW" -> {
                val path = if (api.name.endsWith("W")) mem.readWString(arg(0)) else mem.readCString(arg(0))
                val disp = arg(4) // 1=CREATE_NEW, 2=CREATE_ALWAYS, 3=OPEN_EXISTING, 4=OPEN_ALWAYS
                val f = disk.resolveFile(path)
                val mode = if (disp == 1 || disp == 2 || disp == 4) {
                    f.parentFile?.mkdirs()
                    if (disp == 2 && f.exists()) f.writeBytes(ByteArray(0))
                    "rw"
                } else {
                    if (!f.exists() || f.isDirectory) null else "r"
                }
                if (mode != null) {
                    val h = nextFileHandle++
                    openFiles[h] = OpenWinFile(h, RandomAccessFile(f, mode), path)
                    cpu.regs[X86Cpu32.EAX] = h
                } else {
                    lastError = 2 // ERROR_FILE_NOT_FOUND
                    cpu.regs[X86Cpu32.EAX] = -1
                }
                popArgs = 7
            }
            "CloseHandle" -> {
                val h = arg(0)
                openFiles.remove(h)?.let { runCatching { it.raf.close() } }
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 1
            }
            "GetFileSize" -> {
                val of = openFiles[arg(0)]
                cpu.regs[X86Cpu32.EAX] = of?.raf?.length()?.toInt() ?: -1
                popArgs = 2
            }
            "SetFilePointer" -> {
                val of = openFiles[arg(0)]; val dist = arg(1); val method = arg(3)
                if (of != null) {
                    val target = when (method) {
                        0 -> dist.toLong()
                        1 -> of.raf.filePointer + dist
                        2 -> of.raf.length() + dist
                        else -> dist.toLong()
                    }.coerceAtLeast(0L)
                    of.raf.seek(target)
                    cpu.regs[X86Cpu32.EAX] = target.toInt()
                } else cpu.regs[X86Cpu32.EAX] = -1
                popArgs = 4
            }
            "GetCurrentDirectoryA" -> {
                val len = arg(0); val buf = arg(1)
                val dir = disk.currentDosPrompt().removeSuffix(">")
                cpu.regs[X86Cpu32.EAX] = mem.writeCString(buf, dir, len)
                popArgs = 2
            }
            "SetCurrentDirectoryA" -> {
                cpu.regs[X86Cpu32.EAX] = if (disk.changeDir(mem.readCString(arg(0)))) 1 else 0
                popArgs = 1
            }
            "CreateDirectoryA", "CreateDirectoryW" -> {
                val p = if (api.name.endsWith("W")) mem.readWString(arg(0)) else mem.readCString(arg(0))
                cpu.regs[X86Cpu32.EAX] = if (disk.makeDir(p)) 1 else 0
                popArgs = 2
            }
            "DeleteFileA", "DeleteFileW" -> {
                val p = if (api.name.endsWith("W")) mem.readWString(arg(0)) else mem.readCString(arg(0))
                cpu.regs[X86Cpu32.EAX] = if (disk.deleteFile(p)) 1 else 0
                popArgs = 1
            }

            // --- Memory & Heap ---
            "VirtualAlloc" -> {
                val lpAddr = arg(0); val size = arg(1).coerceAtLeast(4096)
                cpu.regs[X86Cpu32.EAX] = mem.allocBlock(size, lpAddr)
                popArgs = 4
            }
            "VirtualFree" -> {
                mem.freeBlock(arg(0))
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 3
            }
            "VirtualProtect" -> {
                val oldProt = arg(3)
                if (oldProt != 0) mem.write32(oldProt, 0x40)
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 4
            }
            "GetProcessHeap" -> { cpu.regs[X86Cpu32.EAX] = 0x00010000; popArgs = 0 }
            "HeapCreate" -> { cpu.regs[X86Cpu32.EAX] = 0x00010000; popArgs = 3 }
            "HeapDestroy" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 1 }
            "HeapAlloc" -> {
                val flags = arg(1); val size = arg(2)
                val ptr = heapAllocBytes(size)
                if ((flags and 0x08) != 0) mem.zeroRange(ptr, size)
                cpu.regs[X86Cpu32.EAX] = ptr
                popArgs = 3
            }
            "HeapReAlloc" -> {
                cpu.regs[X86Cpu32.EAX] = heapReallocBytes(arg(2), arg(3))
                popArgs = 4
            }
            "HeapFree" -> { cpu.regs[X86Cpu32.EAX] = if (heapFreePtr(arg(2))) 1 else 0; popArgs = 3 }
            "HeapSize" -> { cpu.regs[X86Cpu32.EAX] = heapSizes[arg(2)] ?: 0; popArgs = 3 }
            "LocalAlloc", "GlobalAlloc" -> { cpu.regs[X86Cpu32.EAX] = heapAllocBytes(arg(1)); popArgs = 2 }
            "LocalFree", "GlobalFree" -> { heapFreePtr(arg(0)); cpu.regs[X86Cpu32.EAX] = 0; popArgs = 1 }
            "GlobalLock" -> { cpu.regs[X86Cpu32.EAX] = arg(0); popArgs = 1 }
            "GlobalUnlock" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 1 }

            // --- Error, Sync, TLS, Strings, Time, Version ---
            "GetLastError" -> { cpu.regs[X86Cpu32.EAX] = lastError; popArgs = 0 }
            "SetLastError" -> { lastError = arg(0); popArgs = 1 }
            "IsDebuggerPresent" -> { cpu.regs[X86Cpu32.EAX] = 0; popArgs = 0 }
            "IsProcessorFeaturePresent" -> { cpu.regs[X86Cpu32.EAX] = 0; popArgs = 1 }
            "SetUnhandledExceptionFilter" -> { cpu.regs[X86Cpu32.EAX] = 0; popArgs = 1 }
            "UnhandledExceptionFilter" -> { cpu.regs[X86Cpu32.EAX] = 0; popArgs = 1 }
            "InitializeCriticalSection", "DeleteCriticalSection",
            "EnterCriticalSection", "LeaveCriticalSection" -> { cpu.regs[X86Cpu32.EAX] = 0; popArgs = 1 }
            "InitializeCriticalSectionAndSpinCount" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 2 }
            "InitializeCriticalSectionEx" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 3 }
            "TlsAlloc" -> {
                val slot = if (nextTlsSlot < tlsSlots.size) nextTlsSlot++ else -1
                cpu.regs[X86Cpu32.EAX] = slot
                popArgs = 0
            }
            "TlsGetValue" -> {
                val slot = arg(0)
                cpu.regs[X86Cpu32.EAX] = if (slot in tlsSlots.indices) tlsSlots[slot] else 0
                popArgs = 1
            }
            "TlsSetValue" -> {
                val slot = arg(0); val v = arg(1)
                if (slot in tlsSlots.indices) { tlsSlots[slot] = v; cpu.regs[X86Cpu32.EAX] = 1 }
                else cpu.regs[X86Cpu32.EAX] = 0
                popArgs = 2
            }
            "TlsFree" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 1 }
            "GetVersion" -> { cpu.regs[X86Cpu32.EAX] = 0x0A280105; popArgs = 0 } // Win XP/NT 5.1
            "GetVersionExA", "GetVersionExW" -> {
                val ptr = arg(0)
                if (ptr != 0) {
                    mem.write32(ptr + 4, 5)
                    mem.write32(ptr + 8, 1)
                    mem.write32(ptr + 12, 2600)
                    mem.write32(ptr + 16, 2)
                }
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 1
            }
            "GetTickCount" -> { cpu.regs[X86Cpu32.EAX] = (System.currentTimeMillis() - startMs).toInt(); popArgs = 0 }
            "Sleep" -> {
                val ms = arg(0).coerceIn(0, 50)
                if (ms > 0) Thread.sleep(ms.toLong())
                popArgs = 1
            }
            "QueryPerformanceCounter" -> {
                val ptr = arg(0); val t = System.nanoTime()
                if (ptr != 0) { mem.write32(ptr, t.toInt()); mem.write32(ptr + 4, (t ushr 32).toInt()) }
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 1
            }
            "QueryPerformanceFrequency" -> {
                val ptr = arg(0)
                if (ptr != 0) { mem.write32(ptr, 1_000_000_000); mem.write32(ptr + 4, 0) }
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 1
            }
            "GetSystemTimeAsFileTime" -> {
                val ptr = arg(0)
                if (ptr != 0) { mem.write32(ptr, 0); mem.write32(ptr + 4, 0x01DB0000) }
                popArgs = 1
            }
            "GetACP", "GetOEMCP" -> { cpu.regs[X86Cpu32.EAX] = 437; popArgs = 0 }
            "GetCPInfo" -> {
                val ptr = arg(1)
                if (ptr != 0) { mem.zeroRange(ptr, 20); mem.write32(ptr, 1) }
                cpu.regs[X86Cpu32.EAX] = 1
                popArgs = 2
            }
            "MultiByteToWideChar" -> {
                val src = arg(2); val cb = arg(3); val dst = arg(4); val cch = arg(5)
                val s = mem.readCString(src, if (cb > 0) cb else 4096)
                if (dst == 0 || cch == 0) {
                    cpu.regs[X86Cpu32.EAX] = s.length + 1
                } else {
                    cpu.regs[X86Cpu32.EAX] = mem.writeWString(dst, s, cch) + 1
                }
                popArgs = 6
            }
            "WideCharToMultiByte" -> {
                val src = arg(2); val cch = arg(3); val dst = arg(4); val cb = arg(5)
                val s = mem.readWString(src, if (cch > 0) cch else 4096)
                if (dst == 0 || cb == 0) {
                    cpu.regs[X86Cpu32.EAX] = s.length + 1
                } else {
                    cpu.regs[X86Cpu32.EAX] = mem.writeCString(dst, s, cb) + 1
                }
                popArgs = 8
            }
            "lstrlenA" -> { cpu.regs[X86Cpu32.EAX] = mem.readCString(arg(0)).length; popArgs = 1 }
            "lstrlenW" -> { cpu.regs[X86Cpu32.EAX] = mem.readWString(arg(0)).length; popArgs = 1 }

            // --- User32 / GDI32 / Advapi32 / Shell / COM ---
            "MessageBoxA", "MessageBoxW" -> {
                val isW = api.name.endsWith("W")
                val text = if (isW) mem.readWString(arg(1)) else mem.readCString(arg(1))
                val caption = if (isW) mem.readWString(arg(2)) else mem.readCString(arg(2))
                writeConsoleText("\r\n[Win32 MessageBox] $caption\r\n  $text\r\n", 0x0B)
                cpu.regs[X86Cpu32.EAX] = 1 // IDOK
                popArgs = 4
            }
            "wsprintfA" -> {
                val dst = arg(0)
                val out = Win32Msvcrt.formatPrintf(mem, mem.readCString(arg(1)), sp + 12)
                mem.writeCString(dst, out)
                cpu.regs[X86Cpu32.EAX] = out.length
                popArgs = 0 // wsprintf is cdecl!
            }
            "GetSystemMetrics" -> {
                cpu.regs[X86Cpu32.EAX] = when (arg(0)) {
                    0 -> 640 // CXSCREEN
                    1 -> 400 // CYSCREEN
                    else -> 16
                }
                popArgs = 1
            }
            "GetDesktopWindow" -> { cpu.regs[X86Cpu32.EAX] = 0x00010001; popArgs = 0 }
            "GetDC" -> { cpu.regs[X86Cpu32.EAX] = 0x00020001; popArgs = 1 }
            "ReleaseDC" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 2 }
            "LoadIconA", "LoadIconW", "LoadCursorA", "LoadCursorW" -> { cpu.regs[X86Cpu32.EAX] = 0x1001; popArgs = 2 }
            "RegisterClassA", "RegisterClassW", "RegisterClassExA", "RegisterClassExW" -> {
                cpu.regs[X86Cpu32.EAX] = 0xC001
                popArgs = 1
            }
            "ShowWindow", "UpdateWindow" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = if (api.name == "ShowWindow") 2 else 1 }
            "PostQuitMessage" -> { requestExit(arg(0)); return StepOutcome.PROGRAM_EXIT }
            "InitCommonControls" -> { cpu.regs[X86Cpu32.EAX] = 0; popArgs = 0 }
            "InitCommonControlsEx" -> { cpu.regs[X86Cpu32.EAX] = 1; popArgs = 1 }
            "CoInitialize", "CoUninitialize" -> { cpu.regs[X86Cpu32.EAX] = 0; popArgs = if (api.name == "CoInitialize") 1 else 0 }
            "CoInitializeEx" -> { cpu.regs[X86Cpu32.EAX] = 0; popArgs = 2 }
            "RegOpenKeyExA", "RegOpenKeyExW" -> { cpu.regs[X86Cpu32.EAX] = 2 /* ERROR_FILE_NOT_FOUND */; popArgs = 5 }
            "RegCloseKey" -> { cpu.regs[X86Cpu32.EAX] = 0; popArgs = 1 }
        }

        if (popArgs < 0) {
            recordMissing(api)
            cpu.lastFault = "Missing Win32 API: ${api.dll}!${api.name}"
            return StepOutcome.FAULT
        }

        cpu.regs[X86Cpu32.ESP] = sp + 4 + popArgs * 4
        cpu.eip = retAddr
        return StepOutcome.OK
    }

    private fun recordMissing(api: ImportedApi) {
        val label = "${api.dll}!${api.name}"
        if (missingApis.add(label)) {
            writeConsoleText("\r\n[Win32] Unsupported API call: $label\r\n", 0x0C)
        }
    }
}
