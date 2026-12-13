package com.example.pcvm.pe32

import com.example.pcvm.cpu32.VirtualMemory32
import com.example.pcvm.cpu32.X86Cpu32
import java.util.Locale

/**
 * Implements C runtime exports (msvcrt.dll / ucrtbase.dll) for 32-bit Win32 PE32 binaries
 * using cdecl calling convention (caller cleans stack).
 */
object Win32Msvcrt {

    fun handle(
        funcName: String,
        cpu: X86Cpu32,
        mem: VirtualMemory32,
        rt: Win32Runtime
    ): Boolean {
        val sp = cpu.regs[X86Cpu32.ESP]
        fun arg(i: Int): Int = mem.read32(sp + 4 + i * 4)

        when (funcName) {
            "puts" -> {
                val s = mem.readCString(arg(0))
                rt.writeConsoleText("$s\r\n", 0x07)
                cpu.regs[X86Cpu32.EAX] = s.length + 1
            }
            "putchar" -> {
                val ch = arg(0) and 0xFF
                rt.writeConsoleText(ch.toChar().toString(), 0x07)
                cpu.regs[X86Cpu32.EAX] = ch
            }
            "getchar" -> {
                val key = rt.pollCharBlocking()
                cpu.regs[X86Cpu32.EAX] = key
            }
            "printf" -> {
                val out = formatPrintf(mem, mem.readCString(arg(0)), sp + 8)
                rt.writeConsoleText(out, 0x07)
                cpu.regs[X86Cpu32.EAX] = out.length
            }
            "fprintf" -> {
                val out = formatPrintf(mem, mem.readCString(arg(1)), sp + 12)
                rt.writeConsoleText(out, 0x07)
                cpu.regs[X86Cpu32.EAX] = out.length
            }
            "sprintf" -> {
                val dst = arg(0)
                val out = formatPrintf(mem, mem.readCString(arg(1)), sp + 12)
                mem.writeCString(dst, out)
                cpu.regs[X86Cpu32.EAX] = out.length
            }
            "snprintf", "_snprintf" -> {
                val dst = arg(0)
                val maxN = arg(1).coerceAtLeast(0)
                val out = formatPrintf(mem, mem.readCString(arg(2)), sp + 16)
                mem.writeCString(dst, out, maxN)
                cpu.regs[X86Cpu32.EAX] = out.length
            }
            "malloc", "_malloc" -> {
                cpu.regs[X86Cpu32.EAX] = rt.heapAllocBytes(arg(0).coerceAtLeast(1))
            }
            "calloc" -> {
                val total = (arg(0).toLong() * arg(1).toLong()).coerceIn(1L, 32_000_000L).toInt()
                val ptr = rt.heapAllocBytes(total)
                mem.zeroRange(ptr, total)
                cpu.regs[X86Cpu32.EAX] = ptr
            }
            "realloc" -> {
                cpu.regs[X86Cpu32.EAX] = rt.heapReallocBytes(arg(0), arg(1).coerceAtLeast(1))
            }
            "free" -> {
                rt.heapFreePtr(arg(0))
                cpu.regs[X86Cpu32.EAX] = 0
            }
            "memcpy", "memmove" -> {
                val dst = arg(0); val src = arg(1); val n = arg(2).coerceAtLeast(0)
                val bytes = mem.readBytes(src, n)
                mem.writeBytes(dst, bytes)
                cpu.regs[X86Cpu32.EAX] = dst
            }
            "memset" -> {
                val dst = arg(0); val c = arg(1) and 0xFF; val n = arg(2).coerceAtLeast(0)
                val buf = ByteArray(n) { c.toByte() }
                mem.writeBytes(dst, buf)
                cpu.regs[X86Cpu32.EAX] = dst
            }
            "memcmp" -> {
                val a = arg(0); val b = arg(1); val n = arg(2).coerceAtLeast(0)
                var res = 0
                for (i in 0 until n) {
                    val d = mem.read8(a + i) - mem.read8(b + i)
                    if (d != 0) { res = d; break }
                }
                cpu.regs[X86Cpu32.EAX] = res
            }
            "strlen" -> {
                cpu.regs[X86Cpu32.EAX] = mem.readCString(arg(0)).length
            }
            "strcpy" -> {
                val dst = arg(0); val s = mem.readCString(arg(1))
                mem.writeCString(dst, s)
                cpu.regs[X86Cpu32.EAX] = dst
            }
            "strncpy" -> {
                val dst = arg(0); val s = mem.readCString(arg(1)); val n = arg(2).coerceAtLeast(0)
                for (i in 0 until n) {
                    mem.write8(dst + i, if (i < s.length) s[i].code else 0)
                }
                cpu.regs[X86Cpu32.EAX] = dst
            }
            "strcat" -> {
                val dst = arg(0)
                val cur = mem.readCString(dst)
                val add = mem.readCString(arg(1))
                mem.writeCString(dst, cur + add)
                cpu.regs[X86Cpu32.EAX] = dst
            }
            "strcmp" -> {
                cpu.regs[X86Cpu32.EAX] = mem.readCString(arg(0)).compareTo(mem.readCString(arg(1)))
            }
            "strncmp" -> {
                val n = arg(2).coerceAtLeast(0)
                val a = mem.readCString(arg(0)).take(n)
                val b = mem.readCString(arg(1)).take(n)
                cpu.regs[X86Cpu32.EAX] = a.compareTo(b)
            }
            "_stricmp", "stricmp" -> {
                cpu.regs[X86Cpu32.EAX] = mem.readCString(arg(0)).compareTo(mem.readCString(arg(1)), ignoreCase = true)
            }
            "atoi", "atol" -> {
                val s = mem.readCString(arg(0)).trim()
                cpu.regs[X86Cpu32.EAX] = s.toIntOrNull() ?: 0
            }
            "exit", "_exit", "_cexit", "_amsg_exit" -> {
                rt.requestExit(arg(0))
            }
            "__getmainargs" -> {
                val argcPtr = arg(0)
                val argvPtr = arg(1)
                val envPtr = arg(2)
                val argvPair = rt.allocScratch(16)
                mem.write32(argvPair, rt.getModulePathPtrA())
                mem.write32(argvPair + 4, 0)
                val envArr = rt.allocScratch(8)
                mem.write32(envArr, 0)
                if (argcPtr != 0) mem.write32(argcPtr, 1)
                if (argvPtr != 0) mem.write32(argvPtr, argvPair)
                if (envPtr != 0) mem.write32(envPtr, envArr)
                cpu.regs[X86Cpu32.EAX] = 0
            }
            "__p__fmode", "__p__commode", "__iob_func" -> {
                cpu.regs[X86Cpu32.EAX] = rt.allocScratch(128)
            }
            "_controlfp", "__set_app_type", "_initterm", "_set_invalid_parameter_handler", "srand" -> {
                cpu.regs[X86Cpu32.EAX] = 0
            }
            "rand" -> {
                cpu.regs[X86Cpu32.EAX] = (System.nanoTime() and 0x7FFF).toInt()
            }
            "time", "_time32" -> {
                val sec = (System.currentTimeMillis() / 1000L).toInt()
                val ptr = arg(0)
                if (ptr != 0) mem.write32(ptr, sec)
                cpu.regs[X86Cpu32.EAX] = sec
            }
            "clock" -> {
                cpu.regs[X86Cpu32.EAX] = (System.currentTimeMillis() - rt.startMs).toInt()
            }
            else -> return false
        }
        return true
    }

    fun formatPrintf(mem: VirtualMemory32, fmt: String, firstArgAddr: Int): String {
        val sb = StringBuilder()
        var argIdx = 0
        var i = 0
        while (i < fmt.length) {
            val ch = fmt[i]
            if (ch != '%' || i + 1 >= fmt.length) {
                sb.append(ch)
                i++
                continue
            }
            if (fmt[i + 1] == '%') {
                sb.append('%')
                i += 2
                continue
            }
            var j = i + 1
            while (j < fmt.length && fmt[j] in "0123456789.-+ #hlLz") j++
            if (j >= fmt.length) break
            val spec = fmt[j]
            val val32 = mem.read32(firstArgAddr + argIdx * 4)
            argIdx++
            when (spec) {
                'd', 'i' -> sb.append(val32)
                'u' -> sb.append(val32.toLong() and 0xFFFFFFFFL)
                'x' -> sb.append(String.format(Locale.US, "%x", val32))
                'X' -> sb.append(String.format(Locale.US, "%X", val32))
                'p' -> sb.append(String.format(Locale.US, "0x%08X", val32))
                'c' -> sb.append((val32 and 0xFF).toChar())
                's' -> sb.append(mem.readCString(val32))
                'S' -> sb.append(mem.readWString(val32))
                else -> sb.append(val32)
            }
            i = j + 1
        }
        return sb.toString()
    }
}
