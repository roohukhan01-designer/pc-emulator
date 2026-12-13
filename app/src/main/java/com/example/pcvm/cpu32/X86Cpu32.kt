package com.example.pcvm.cpu32

import com.example.pcvm.cpu.StepOutcome

fun interface Win32ThunkHandler {
    fun invoke(apiId: Int, cpu: X86Cpu32): StepOutcome
}

/**
 * Authentic 32-bit Flat Protected-Mode x86 (i386/i486/Pentium) CPU interpreter.
 * Executes real compiled 32-bit Windows PE32 instructions (ModR/M + SIB, 16/32-bit
 * operand overrides, FS: TEB segment access, REP string ops, x87 init/basic stack,
 * and zero-overhead IAT Win32 API thunk interception).
 */
class X86Cpu32(val mem: VirtualMemory32) {
    companion object {
        const val EAX = 0
        const val ECX = 1
        const val EDX = 2
        const val EBX = 3
        const val ESP = 4
        const val EBP = 5
        const val ESI = 6
        const val EDI = 7

        const val FLAG_CF = 0x0001
        const val FLAG_PF = 0x0004
        const val FLAG_AF = 0x0010
        const val FLAG_ZF = 0x0040
        const val FLAG_SF = 0x0080
        const val FLAG_DF = 0x0400
        const val FLAG_OF = 0x0800
    }

    val regs = IntArray(8)
    var eip: Int = 0
    var eflags: Int = 0x00000202
    var fsBase: Int = VirtualMemory32.TEB_BASE
    var gsBase: Int = 0
    var totalCycles: Long = 0L
    var lastFault: String? = null
    var halted: Boolean = false

    // x87 FPU 8-slot stack for CRT startup (FNINIT / FLDCW / FSTCW / FILD / FSTP)
    val fpuStack = DoubleArray(8)
    var fpuTop: Int = 0
    var fpuControlWord: Int = 0x037F
    var fpuStatusWord: Int = 0

    var thunkHandler: Win32ThunkHandler? = null

    // Per-instruction decode state
    internal var op16 = false
    internal var segFs = false
    internal var segGs = false
    internal var repMode = 0 // 0 = none, 1 = REPNE (F2), 2 = REP/REPE (F3)

    private val parityTable = BooleanArray(256) { i -> Integer.bitCount(i) % 2 == 0 }

    fun reset() {
        regs.fill(0)
        eip = 0
        eflags = 0x00000202
        fsBase = VirtualMemory32.TEB_BASE
        gsBase = 0
        totalCycles = 0L
        lastFault = null
        halted = false
        fpuStack.fill(0.0)
        fpuTop = 0
        fpuControlWord = 0x037F
        fpuStatusWord = 0
    }

    fun getFlag(mask: Int): Boolean = (eflags and mask) != 0
    fun setFlag(mask: Int, on: Boolean) {
        eflags = if (on) (eflags or mask) else (eflags and mask.inv())
    }

    fun getReg16(idx: Int): Int = regs[idx] and 0xFFFF
    fun setReg16(idx: Int, v: Int) {
        regs[idx] = (regs[idx] and 0xFFFF0000.toInt()) or (v and 0xFFFF)
    }

    fun getReg8(idx: Int): Int =
        if (idx < 4) regs[idx] and 0xFF else (regs[idx - 4] ushr 8) and 0xFF

    fun setReg8(idx: Int, v: Int) {
        val b = v and 0xFF
        if (idx < 4) {
            regs[idx] = (regs[idx] and 0xFFFFFF00.toInt()) or b
        } else {
            val r = idx - 4
            regs[r] = (regs[r] and 0xFFFF00FF.toInt()) or (b shl 8)
        }
    }

    fun getRegSize(idx: Int): Int = if (op16) getReg16(idx) else regs[idx]
    fun setRegSize(idx: Int, v: Int) {
        if (op16) setReg16(idx, v) else regs[idx] = v
    }

    fun push32(v: Int) {
        regs[ESP] -= 4
        mem.write32(regs[ESP], v)
    }

    fun pop32(): Int {
        val v = mem.read32(regs[ESP])
        regs[ESP] += 4
        return v
    }

    fun push16(v: Int) {
        regs[ESP] -= 2
        mem.write16(regs[ESP], v)
    }

    fun pop16(): Int {
        val v = mem.read16(regs[ESP])
        regs[ESP] += 2
        return v
    }

    internal fun fetch8(): Int = mem.read8(eip++)
    internal fun fetchS8(): Int = fetch8().toByte().toInt()
    internal fun fetch16(): Int {
        val v = mem.read16(eip)
        eip += 2
        return v
    }
    internal fun fetchS16(): Int = fetch16().toShort().toInt()
    internal fun fetch32(): Int {
        val v = mem.read32(eip)
        eip += 4
        return v
    }
    internal fun fetchImmSize(): Int = if (op16) fetch16() else fetch32()
    internal fun fetchSimmSize(): Int = if (op16) fetchS16() else fetch32()

    internal fun segBias(): Int = when {
        segFs -> fsBase
        segGs -> gsBase
        else -> 0
    }

    internal fun decodeModRM(): Long {
        val modrm = fetch8()
        val mod = (modrm ushr 6) and 3
        val reg = (modrm ushr 3) and 7
        val rm = modrm and 7
        if (mod == 3) {
            return (1L shl 62) or ((reg.toLong() and 7L) shl 32) or (rm.toLong() and 7L)
        }
        var ea = if (rm == 4) {
            decodeSib(mod)
        } else if (mod == 0 && rm == 5) {
            fetch32()
        } else {
            regs[rm]
        }
        ea += when (mod) {
            1 -> fetchS8()
            2 -> fetch32()
            else -> 0
        }
        ea += segBias()
        return ((reg.toLong() and 7L) shl 32) or (ea.toLong() and 0xFFFFFFFFL)
    }

    private fun decodeSib(mod: Int): Int {
        val sib = fetch8()
        val scale = (sib ushr 6) and 3
        val index = (sib ushr 3) and 7
        val base = sib and 7
        val baseVal = if (base == 5 && mod == 0) fetch32() else regs[base]
        val indexVal = if (index == 4) 0 else (regs[index] shl scale)
        return baseVal + indexVal
    }

    internal fun readRm8(m: Long): Int =
        if ((m ushr 62) != 0L) getReg8((m and 7L).toInt()) else mem.read8(m.toInt())

    internal fun writeRm8(m: Long, v: Int) {
        if ((m ushr 62) != 0L) setReg8((m and 7L).toInt(), v) else mem.write8(m.toInt(), v)
    }

    internal fun readRmSize(m: Long): Int =
        if ((m ushr 62) != 0L) {
            getRegSize((m and 7L).toInt())
        } else if (op16) {
            mem.read16(m.toInt())
        } else {
            mem.read32(m.toInt())
        }

    internal fun writeRmSize(m: Long, v: Int) {
        if ((m ushr 62) != 0L) {
            setRegSize((m and 7L).toInt(), v)
        } else if (op16) {
            mem.write16(m.toInt(), v)
        } else {
            mem.write32(m.toInt(), v)
        }
    }

    internal fun readRm32(m: Long): Int =
        if ((m ushr 62) != 0L) regs[(m and 7L).toInt()] else mem.read32(m.toInt())

    internal fun writeRm32(m: Long, v: Int) {
        if ((m ushr 62) != 0L) regs[(m and 7L).toInt()] = v else mem.write32(m.toInt(), v)
    }

    internal fun readRm16(m: Long): Int =
        if ((m ushr 62) != 0L) getReg16((m and 7L).toInt()) else mem.read16(m.toInt())

    internal fun writeRm16(m: Long, v: Int) {
        if ((m ushr 62) != 0L) setReg16((m and 7L).toInt(), v) else mem.write16(m.toInt(), v)
    }

    internal fun modReg(m: Long): Int = ((m ushr 32) and 7L).toInt()
    internal fun modIsReg(m: Long): Boolean = (m ushr 62) != 0L

    internal fun evalCond(cc: Int): Boolean {
        val cf = getFlag(FLAG_CF)
        val zf = getFlag(FLAG_ZF)
        val sf = getFlag(FLAG_SF)
        val of = getFlag(FLAG_OF)
        val pf = getFlag(FLAG_PF)
        return when (cc and 0xF) {
            0x0 -> of
            0x1 -> !of
            0x2 -> cf
            0x3 -> !cf
            0x4 -> zf
            0x5 -> !zf
            0x6 -> cf || zf
            0x7 -> !cf && !zf
            0x8 -> sf
            0x9 -> !sf
            0xA -> pf
            0xB -> !pf
            0xC -> sf != of
            0xD -> sf == of
            0xE -> zf || (sf != of)
            else -> !zf && (sf == of)
        }
    }

    private fun updateSzp8(v: Int) {
        val r = v and 0xFF
        setFlag(FLAG_ZF, r == 0)
        setFlag(FLAG_SF, (r and 0x80) != 0)
        setFlag(FLAG_PF, parityTable[r])
    }

    internal fun updateSzpSize(v: Int) {
        if (op16) {
            val r = v and 0xFFFF
            setFlag(FLAG_ZF, r == 0)
            setFlag(FLAG_SF, (r and 0x8000) != 0)
            setFlag(FLAG_PF, parityTable[r and 0xFF])
        } else {
            setFlag(FLAG_ZF, v == 0)
            setFlag(FLAG_SF, v < 0)
            setFlag(FLAG_PF, parityTable[v and 0xFF])
        }
    }

    internal fun alu8(op: Int, dst: Int, src: Int): Int {
        val a = dst and 0xFF
        val b = src and 0xFF
        return when (op) {
            0 -> { // ADD
                val r = a + b
                setFlag(FLAG_CF, r > 0xFF)
                setFlag(FLAG_OF, (((a xor r) and (b xor r)) and 0x80) != 0)
                setFlag(FLAG_AF, ((a xor b xor r) and 0x10) != 0)
                updateSzp8(r)
                r and 0xFF
            }
            1 -> { // OR
                val r = a or b
                setFlag(FLAG_CF, false); setFlag(FLAG_OF, false); updateSzp8(r); r
            }
            2 -> { // ADC
                val c = if (getFlag(FLAG_CF)) 1 else 0
                val r = a + b + c
                setFlag(FLAG_CF, r > 0xFF)
                setFlag(FLAG_OF, (((a xor r) and (b xor r)) and 0x80) != 0)
                setFlag(FLAG_AF, ((a xor b xor r) and 0x10) != 0)
                updateSzp8(r)
                r and 0xFF
            }
            3 -> { // SBB
                val c = if (getFlag(FLAG_CF)) 1 else 0
                val r = a - b - c
                setFlag(FLAG_CF, r < 0)
                setFlag(FLAG_OF, (((a xor b) and (a xor r)) and 0x80) != 0)
                setFlag(FLAG_AF, ((a xor b xor r) and 0x10) != 0)
                updateSzp8(r)
                r and 0xFF
            }
            4 -> { // AND
                val r = a and b
                setFlag(FLAG_CF, false); setFlag(FLAG_OF, false); updateSzp8(r); r
            }
            5, 7 -> { // SUB / CMP
                val r = a - b
                setFlag(FLAG_CF, a < b)
                setFlag(FLAG_OF, (((a xor b) and (a xor r)) and 0x80) != 0)
                setFlag(FLAG_AF, ((a xor b xor r) and 0x10) != 0)
                updateSzp8(r)
                r and 0xFF
            }
            else -> { // XOR
                val r = a xor b
                setFlag(FLAG_CF, false); setFlag(FLAG_OF, false); updateSzp8(r); r
            }
        }
    }

    internal fun aluSize(op: Int, dst: Int, src: Int): Int {
        if (op16) {
            val a = dst and 0xFFFF
            val b = src and 0xFFFF
            return when (op) {
                0 -> {
                    val r = a + b
                    setFlag(FLAG_CF, r > 0xFFFF)
                    setFlag(FLAG_OF, (((a xor r) and (b xor r)) and 0x8000) != 0)
                    setFlag(FLAG_AF, ((a xor b xor r) and 0x10) != 0)
                    updateSzpSize(r)
                    r and 0xFFFF
                }
                1 -> { val r = a or b; setFlag(FLAG_CF, false); setFlag(FLAG_OF, false); updateSzpSize(r); r }
                2 -> {
                    val c = if (getFlag(FLAG_CF)) 1 else 0
                    val r = a + b + c
                    setFlag(FLAG_CF, r > 0xFFFF)
                    setFlag(FLAG_OF, (((a xor r) and (b xor r)) and 0x8000) != 0)
                    setFlag(FLAG_AF, ((a xor b xor r) and 0x10) != 0)
                    updateSzpSize(r)
                    r and 0xFFFF
                }
                3 -> {
                    val c = if (getFlag(FLAG_CF)) 1 else 0
                    val r = a - b - c
                    setFlag(FLAG_CF, r < 0)
                    setFlag(FLAG_OF, (((a xor b) and (a xor r)) and 0x8000) != 0)
                    setFlag(FLAG_AF, ((a xor b xor r) and 0x10) != 0)
                    updateSzpSize(r)
                    r and 0xFFFF
                }
                4 -> { val r = a and b; setFlag(FLAG_CF, false); setFlag(FLAG_OF, false); updateSzpSize(r); r }
                5, 7 -> {
                    val r = a - b
                    setFlag(FLAG_CF, a < b)
                    setFlag(FLAG_OF, (((a xor b) and (a xor r)) and 0x8000) != 0)
                    setFlag(FLAG_AF, ((a xor b xor r) and 0x10) != 0)
                    updateSzpSize(r)
                    r and 0xFFFF
                }
                else -> { val r = a xor b; setFlag(FLAG_CF, false); setFlag(FLAG_OF, false); updateSzpSize(r); r }
            }
        } else {
            val ua = dst.toLong() and 0xFFFFFFFFL
            val ub = src.toLong() and 0xFFFFFFFFL
            return when (op) {
                0 -> {
                    val r = ua + ub
                    val ri = r.toInt()
                    setFlag(FLAG_CF, r > 0xFFFFFFFFL)
                    setFlag(FLAG_OF, ((dst xor ri) and (src xor ri)) < 0)
                    setFlag(FLAG_AF, ((dst xor src xor ri) and 0x10) != 0)
                    updateSzpSize(ri)
                    ri
                }
                1 -> { val r = dst or src; setFlag(FLAG_CF, false); setFlag(FLAG_OF, false); updateSzpSize(r); r }
                2 -> {
                    val c = if (getFlag(FLAG_CF)) 1L else 0L
                    val r = ua + ub + c
                    val ri = r.toInt()
                    setFlag(FLAG_CF, r > 0xFFFFFFFFL)
                    setFlag(FLAG_OF, ((dst xor ri) and (src xor ri)) < 0)
                    setFlag(FLAG_AF, ((dst xor src xor ri) and 0x10) != 0)
                    updateSzpSize(ri)
                    ri
                }
                3 -> {
                    val c = if (getFlag(FLAG_CF)) 1L else 0L
                    val r = ua - ub - c
                    val ri = r.toInt()
                    setFlag(FLAG_CF, r < 0L)
                    setFlag(FLAG_OF, ((dst xor src) and (dst xor ri)) < 0)
                    setFlag(FLAG_AF, ((dst xor src xor ri) and 0x10) != 0)
                    updateSzpSize(ri)
                    ri
                }
                4 -> { val r = dst and src; setFlag(FLAG_CF, false); setFlag(FLAG_OF, false); updateSzpSize(r); r }
                5, 7 -> {
                    val r = ua - ub
                    val ri = r.toInt()
                    setFlag(FLAG_CF, ua < ub)
                    setFlag(FLAG_OF, ((dst xor src) and (dst xor ri)) < 0)
                    setFlag(FLAG_AF, ((dst xor src xor ri) and 0x10) != 0)
                    updateSzpSize(ri)
                    ri
                }
                else -> { val r = dst xor src; setFlag(FLAG_CF, false); setFlag(FLAG_OF, false); updateSzpSize(r); r }
            }
        }
    }

    fun step(): StepOutcome {
        if (halted) return StepOutcome.HALTED
        // Intercept Win32 IAT Thunk address space: 0x70000000..0x70FFFFFF
        if (eip in VirtualMemory32.THUNK_BASE..VirtualMemory32.THUNK_LIMIT) {
            val apiId = (eip - VirtualMemory32.THUNK_BASE) ushr 2
            val h = thunkHandler
            if (h != null) {
                totalCycles++
                return h.invoke(apiId, this)
            }
            lastFault = "Unbound Win32 API thunk #$apiId"
            return StepOutcome.FAULT
        }

        op16 = false
        segFs = false
        segGs = false
        repMode = 0

        var op = fetch8()
        var prefixes = 0
        while (prefixes < 6) {
            when (op) {
                0x66 -> op16 = true
                0x67 -> { /* 32-bit default address mode; ignore */ }
                0x64 -> segFs = true
                0x65 -> segGs = true
                0xF2 -> repMode = 1
                0xF3 -> repMode = 2
                0x26, 0x2E, 0x36, 0x3E, 0xF0 -> { /* flat ES/CS/SS/DS/LOCK */ }
                else -> break
            }
            op = fetch8()
            prefixes++
        }

        totalCycles++
        return executeOpcode(op)
    }

    private fun executeOpcode(op: Int): StepOutcome {
        when (op) {
            in 0x00..0x3F -> {
                val col = op and 7
                val aluOp = (op ushr 3) and 7
                when (col) {
                    0 -> {
                        val m = decodeModRM()
                        val r = alu8(aluOp, readRm8(m), getReg8(modReg(m)))
                        if (aluOp != 7) writeRm8(m, r)
                    }
                    1 -> {
                        val m = decodeModRM()
                        val r = aluSize(aluOp, readRmSize(m), getRegSize(modReg(m)))
                        if (aluOp != 7) writeRmSize(m, r)
                    }
                    2 -> {
                        val m = decodeModRM()
                        val r = alu8(aluOp, getReg8(modReg(m)), readRm8(m))
                        if (aluOp != 7) setReg8(modReg(m), r)
                    }
                    3 -> {
                        val m = decodeModRM()
                        val r = aluSize(aluOp, getRegSize(modReg(m)), readRmSize(m))
                        if (aluOp != 7) setRegSize(modReg(m), r)
                    }
                    4 -> {
                        val r = alu8(aluOp, regs[EAX] and 0xFF, fetch8())
                        if (aluOp != 7) setReg8(EAX, r)
                    }
                    5 -> {
                        val r = aluSize(aluOp, if (op16) getReg16(EAX) else regs[EAX], fetchImmSize())
                        if (aluOp != 7) setRegSize(EAX, r)
                    }
                    else -> {
                        lastFault = "Invalid flat-mode segment op 0x%02X at 0x%08X".format(op, eip - 1)
                        return StepOutcome.FAULT
                    }
                }
            }
            in 0x40..0x47 -> {
                val r = op - 0x40
                val cf = getFlag(FLAG_CF)
                setRegSize(r, aluSize(0, getRegSize(r), 1))
                setFlag(FLAG_CF, cf)
            }
            in 0x48..0x4F -> {
                val r = op - 0x48
                val cf = getFlag(FLAG_CF)
                setRegSize(r, aluSize(5, getRegSize(r), 1))
                setFlag(FLAG_CF, cf)
            }
            in 0x50..0x57 -> {
                val r = op - 0x50
                if (op16) push16(getReg16(r)) else push32(regs[r])
            }
            in 0x58..0x5F -> {
                val r = op - 0x58
                if (op16) setReg16(r, pop16()) else regs[r] = pop32()
            }
            0x60 -> { // PUSHAD
                val sp = regs[ESP]
                for (i in 0..7) push32(if (i == ESP) sp else regs[i])
            }
            0x61 -> { // POPAD
                val vals = IntArray(8)
                for (i in 7 downTo 0) vals[i] = pop32()
                for (i in 0..7) if (i != ESP) regs[i] = vals[i]
            }
            0x68 -> if (op16) push16(fetch16()) else push32(fetch32())
            0x6A -> {
                val v = fetchS8()
                if (op16) push16(v) else push32(v)
            }
            0x69, 0x6B -> { // IMUL r, rm, imm
                val m = decodeModRM()
                val imm = if (op == 0x69) fetchSimmSize() else fetchS8()
                val res = readRmSize(m).toLong() * imm.toLong()
                setRegSize(modReg(m), res.toInt())
                val overflow = if (op16) res !in Short.MIN_VALUE..Short.MAX_VALUE else res !in Int.MIN_VALUE..Int.MAX_VALUE
                setFlag(FLAG_CF, overflow); setFlag(FLAG_OF, overflow)
            }
            in 0x70..0x7F -> {
                val disp = fetchS8()
                if (evalCond(op)) eip += disp
            }
            0x80, 0x82 -> {
                val m = decodeModRM()
                val sub = modReg(m)
                val r = alu8(sub, readRm8(m), fetch8())
                if (sub != 7) writeRm8(m, r)
            }
            0x81, 0x83 -> {
                val m = decodeModRM()
                val sub = modReg(m)
                val imm = if (op == 0x83) fetchS8() else fetchImmSize()
                val r = aluSize(sub, readRmSize(m), imm)
                if (sub != 7) writeRmSize(m, r)
            }
            0x84 -> { val m = decodeModRM(); alu8(4, readRm8(m), getReg8(modReg(m))) }
            0x85 -> { val m = decodeModRM(); aluSize(4, readRmSize(m), getRegSize(modReg(m))) }
            0x86 -> {
                val m = decodeModRM(); val r = modReg(m)
                val a = readRm8(m); val b = getReg8(r)
                writeRm8(m, b); setReg8(r, a)
            }
            0x87 -> {
                val m = decodeModRM(); val r = modReg(m)
                val a = readRmSize(m); val b = getRegSize(r)
                writeRmSize(m, b); setRegSize(r, a)
            }
            0x88 -> { val m = decodeModRM(); writeRm8(m, getReg8(modReg(m))) }
            0x89 -> { val m = decodeModRM(); writeRmSize(m, getRegSize(modReg(m))) }
            0x8A -> { val m = decodeModRM(); setReg8(modReg(m), readRm8(m)) }
            0x8B -> { val m = decodeModRM(); setRegSize(modReg(m), readRmSize(m)) }
            0x8C -> { val m = decodeModRM(); writeRm16(m, 0x0023) }
            0x8D -> { val m = decodeModRM(); setRegSize(modReg(m), m.toInt()) }
            0x8E -> { decodeModRM() /* segment load stub */ }
            0x8F -> { val m = decodeModRM(); writeRmSize(m, if (op16) pop16() else pop32()) }
            0x90 -> { /* NOP */ }
            in 0x91..0x97 -> {
                val r = op - 0x90
                val tmp = getRegSize(EAX)
                setRegSize(EAX, getRegSize(r))
                setRegSize(r, tmp)
            }
            0x98 -> if (op16) setReg16(EAX, (regs[EAX] and 0xFF).toByte().toInt()) else regs[EAX] = regs[EAX].toShort().toInt()
            0x99 -> if (op16) setReg16(EDX, if ((regs[EAX] and 0x8000) != 0) 0xFFFF else 0) else regs[EDX] = if (regs[EAX] < 0) -1 else 0
            0x9C -> push32(eflags)
            0x9D -> eflags = (pop32() and 0x00000FD5) or 0x0202
            0x9E -> eflags = (eflags and 0xFFFFFF00.toInt()) or ((regs[EAX] ushr 8) and 0xD5) or 2
            0x9F -> setReg8(4, eflags and 0xFF)
            0xA0 -> setReg8(EAX, mem.read8(fetch32() + segBias()))
            0xA1 -> {
                val a = fetch32() + segBias()
                setRegSize(EAX, if (op16) mem.read16(a) else mem.read32(a))
            }
            0xA2 -> mem.write8(fetch32() + segBias(), regs[EAX] and 0xFF)
            0xA3 -> {
                val a = fetch32() + segBias()
                if (op16) mem.write16(a, regs[EAX]) else mem.write32(a, regs[EAX])
            }
            in 0xA4..0xA7, in 0xAA..0xAF -> execStringOp(op)
            0xA8 -> alu8(4, regs[EAX] and 0xFF, fetch8())
            0xA9 -> aluSize(4, getRegSize(EAX), fetchImmSize())
            in 0xB0..0xB7 -> setReg8(op - 0xB0, fetch8())
            in 0xB8..0xBF -> setRegSize(op - 0xB8, fetchImmSize())
            0xC0, 0xC1, in 0xD0..0xD3 -> execShift(op)
            0xC2 -> { val imm = fetch16(); val ret = pop32(); regs[ESP] += imm; eip = ret }
            0xC3 -> eip = pop32()
            0xC6 -> { val m = decodeModRM(); writeRm8(m, fetch8()) }
            0xC7 -> { val m = decodeModRM(); writeRmSize(m, fetchImmSize()) }
            0xC8 -> { // ENTER
                val frame = fetch16(); val level = fetch8()
                push32(regs[EBP]); val sp = regs[ESP]
                if (level > 0) regs[ESP] -= level * 4
                regs[EBP] = sp; regs[ESP] -= frame
            }
            0xC9 -> { regs[ESP] = regs[EBP]; regs[EBP] = pop32() }
            0xCC -> { /* INT 3 breakpoint skip */ }
            0xCD -> {
                val vec = fetch8()
                if (vec == 0x20 || vec == 0x21) { halted = true; return StepOutcome.PROGRAM_EXIT }
            }
            0xD6 -> setReg8(EAX, if (getFlag(FLAG_CF)) 0xFF else 0x00)
            0xD7 -> setReg8(EAX, mem.read8(regs[EBX] + (regs[EAX] and 0xFF)))
            in 0xD8..0xDF -> return X86Cpu32Extended.executeFpu(this, op)
            0xE0, 0xE1, 0xE2 -> {
                val disp = fetchS8()
                regs[ECX]--
                val cond = when (op) {
                    0xE0 -> regs[ECX] != 0 && !getFlag(FLAG_ZF)
                    0xE1 -> regs[ECX] != 0 && getFlag(FLAG_ZF)
                    else -> regs[ECX] != 0
                }
                if (cond) eip += disp
            }
            0xE3 -> { val disp = fetchS8(); if (regs[ECX] == 0) eip += disp }
            0xE8 -> { val rel = fetch32(); push32(eip); eip += rel }
            0xE9 -> eip += fetch32()
            0xEB -> eip += fetchS8()
            0xF4 -> { halted = true; return StepOutcome.HALTED }
            0xF5 -> setFlag(FLAG_CF, !getFlag(FLAG_CF))
            0xF6 -> execGroup3_8()
            0xF7 -> execGroup3Size()
            0xF8 -> setFlag(FLAG_CF, false)
            0xF9 -> setFlag(FLAG_CF, true)
            0xFC -> setFlag(FLAG_DF, false)
            0xFD -> setFlag(FLAG_DF, true)
            0xFE -> {
                val m = decodeModRM()
                val sub = modReg(m)
                val cf = getFlag(FLAG_CF)
                if (sub == 0) writeRm8(m, alu8(0, readRm8(m), 1))
                else if (sub == 1) writeRm8(m, alu8(5, readRm8(m), 1))
                setFlag(FLAG_CF, cf)
            }
            0xFF -> {
                val m = decodeModRM()
                when (modReg(m)) {
                    0 -> { val cf = getFlag(FLAG_CF); writeRmSize(m, aluSize(0, readRmSize(m), 1)); setFlag(FLAG_CF, cf) }
                    1 -> { val cf = getFlag(FLAG_CF); writeRmSize(m, aluSize(5, readRmSize(m), 1)); setFlag(FLAG_CF, cf) }
                    2 -> { val target = readRm32(m); push32(eip); eip = target }
                    4 -> eip = readRm32(m)
                    6 -> push32(readRm32(m))
                    else -> {
                        lastFault = "Unsupported FF/%d at 0x%08X".format(modReg(m), eip - 1)
                        return StepOutcome.FAULT
                    }
                }
            }
            0x0F -> return X86Cpu32Extended.execute0F(this)
            else -> {
                lastFault = "Unsupported x86-32 opcode 0x%02X at 0x%08X".format(op, eip - 1)
                return StepOutcome.FAULT
            }
        }
        return StepOutcome.OK
    }

    private fun execShift(op: Int) {
        val m = decodeModRM()
        val sub = modReg(m)
        val is8 = (op and 1) == 0
        val count = when (op) {
            0xC0, 0xC1 -> fetch8() and 0x1F
            0xD0, 0xD1 -> 1
            else -> regs[ECX] and 0x1F
        }
        if (count == 0) return
        if (is8) {
            var v = readRm8(m)
            when (sub) {
                0 -> { repeat(count) { val b = (v ushr 7) and 1; v = ((v shl 1) or b) and 0xFF; setFlag(FLAG_CF, b != 0) } }
                1 -> { repeat(count) { val b = v and 1; v = ((v ushr 1) or (b shl 7)) and 0xFF; setFlag(FLAG_CF, b != 0) } }
                2 -> { repeat(count) { val c = if (getFlag(FLAG_CF)) 1 else 0; val b = (v ushr 7) and 1; v = ((v shl 1) or c) and 0xFF; setFlag(FLAG_CF, b != 0) } }
                3 -> { repeat(count) { val c = if (getFlag(FLAG_CF)) 1 else 0; val b = v and 1; v = ((v ushr 1) or (c shl 7)) and 0xFF; setFlag(FLAG_CF, b != 0) } }
                4, 6 -> { val nv = v shl (count - 1); setFlag(FLAG_CF, (nv and 0x80) != 0); v = (nv shl 1) and 0xFF; updateSzp8(v) }
                5 -> { val nv = v ushr (count - 1); setFlag(FLAG_CF, (nv and 1) != 0); v = (nv ushr 1) and 0xFF; updateSzp8(v) }
                7 -> { val s = v.toByte().toInt() shr (count - 1); setFlag(FLAG_CF, (s and 1) != 0); v = (s shr 1) and 0xFF; updateSzp8(v) }
            }
            writeRm8(m, v)
        } else {
            val bits = if (op16) 16 else 32
            val mask = if (op16) 0xFFFF else -1
            var v = readRmSize(m)
            when (sub) {
                0 -> { repeat(count) { val b = (v ushr (bits - 1)) and 1; v = ((v shl 1) or b) and mask; setFlag(FLAG_CF, b != 0) } }
                1 -> { repeat(count) { val b = v and 1; v = ((v ushr 1) or (b shl (bits - 1))) and mask; setFlag(FLAG_CF, b != 0) } }
                2 -> { repeat(count) { val c = if (getFlag(FLAG_CF)) 1 else 0; val b = (v ushr (bits - 1)) and 1; v = ((v shl 1) or c) and mask; setFlag(FLAG_CF, b != 0) } }
                3 -> { repeat(count) { val c = if (getFlag(FLAG_CF)) 1 else 0; val b = v and 1; v = ((v ushr 1) or (c shl (bits - 1))) and mask; setFlag(FLAG_CF, b != 0) } }
                4, 6 -> { val nv = v shl (count - 1); setFlag(FLAG_CF, ((nv ushr (bits - 1)) and 1) != 0); v = (nv shl 1) and mask; updateSzpSize(v) }
                5 -> { val nv = (v and mask) ushr (count - 1); setFlag(FLAG_CF, (nv and 1) != 0); v = nv ushr 1; updateSzpSize(v) }
                7 -> {
                    val sv = if (op16) v.toShort().toInt() else v
                    val nv = sv shr (count - 1)
                    setFlag(FLAG_CF, (nv and 1) != 0)
                    v = (nv shr 1) and mask
                    updateSzpSize(v)
                }
            }
            writeRmSize(m, v)
        }
    }

    private fun execGroup3_8() {
        val m = decodeModRM()
        val v = readRm8(m)
        when (modReg(m)) {
            0, 1 -> alu8(4, v, fetch8())
            2 -> writeRm8(m, v.inv() and 0xFF)
            3 -> { val r = alu8(5, 0, v); setFlag(FLAG_CF, v != 0); writeRm8(m, r) }
            4 -> {
                val res = (regs[EAX] and 0xFF) * v
                setReg16(EAX, res)
                val ov = (res ushr 8) != 0
                setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
            }
            5 -> {
                val res = ((regs[EAX] and 0xFF).toByte().toInt()) * v.toByte().toInt()
                setReg16(EAX, res)
                val ov = res !in Byte.MIN_VALUE..Byte.MAX_VALUE
                setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
            }
            6 -> if (v != 0) {
                val ax = getReg16(EAX)
                setReg8(EAX, ax / v); setReg8(4, ax % v)
            }
            7 -> if (v.toByte().toInt() != 0) {
                val ax = getReg16(EAX).toShort().toInt()
                val d = v.toByte().toInt()
                setReg8(EAX, ax / d); setReg8(4, ax % d)
            }
        }
    }

    private fun execGroup3Size() {
        val m = decodeModRM()
        val v = readRmSize(m)
        when (modReg(m)) {
            0, 1 -> aluSize(4, v, fetchImmSize())
            2 -> writeRmSize(m, v.inv())
            3 -> { val r = aluSize(5, 0, v); setFlag(FLAG_CF, v != 0); writeRmSize(m, r) }
            4 -> { // MUL
                if (op16) {
                    val res = (getReg16(EAX).toLong()) * (v and 0xFFFF).toLong()
                    setReg16(EAX, res.toInt()); setReg16(EDX, (res ushr 16).toInt())
                    val ov = (res ushr 16) != 0L
                    setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
                } else {
                    val res = (regs[EAX].toLong() and 0xFFFFFFFFL) * (v.toLong() and 0xFFFFFFFFL)
                    regs[EAX] = res.toInt(); regs[EDX] = (res ushr 32).toInt()
                    val ov = regs[EDX] != 0
                    setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
                }
            }
            5 -> { // IMUL
                if (op16) {
                    val res = getReg16(EAX).toShort().toInt() * v.toShort().toInt()
                    setReg16(EAX, res); setReg16(EDX, res shr 16)
                    val ov = res !in Short.MIN_VALUE..Short.MAX_VALUE
                    setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
                } else {
                    val res = regs[EAX].toLong() * v.toLong()
                    regs[EAX] = res.toInt(); regs[EDX] = (res shr 32).toInt()
                    val ov = res !in Int.MIN_VALUE..Int.MAX_VALUE
                    setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
                }
            }
            6 -> if (v != 0) { // DIV
                if (op16) {
                    val num = ((getReg16(EDX).toLong() shl 16) or getReg16(EAX).toLong())
                    val den = (v and 0xFFFF).toLong()
                    setReg16(EAX, (num / den).toInt()); setReg16(EDX, (num % den).toInt())
                } else {
                    val uDen = v.toLong() and 0xFFFFFFFFL
                    val q = java.lang.Long.divideUnsigned((regs[EDX].toLong() shl 32) or (regs[EAX].toLong() and 0xFFFFFFFFL), uDen)
                    val r = java.lang.Long.remainderUnsigned((regs[EDX].toLong() shl 32) or (regs[EAX].toLong() and 0xFFFFFFFFL), uDen)
                    regs[EAX] = q.toInt(); regs[EDX] = r.toInt()
                }
            }
            7 -> if (v != 0) { // IDIV
                if (op16) {
                    val num = (getReg16(EDX) shl 16) or getReg16(EAX)
                    val den = v.toShort().toInt()
                    setReg16(EAX, num / den); setReg16(EDX, num % den)
                } else {
                    val num = (regs[EDX].toLong() shl 32) or (regs[EAX].toLong() and 0xFFFFFFFFL)
                    val den = v.toLong()
                    regs[EAX] = (num / den).toInt(); regs[EDX] = (num % den).toInt()
                }
            }
        }
    }

    private fun execStringOp(op: Int) {
        val isByte = (op and 1) == 0
        val step = if (getFlag(FLAG_DF)) -(if (isByte) 1 else if (op16) 2 else 4) else (if (isByte) 1 else if (op16) 2 else 4)
        val count = if (repMode != 0) regs[ECX] else 1
        var done = 0
        while (done < count) {
            if (repMode != 0 && regs[ECX] == 0) break
            when (op) {
                0xA4 -> { mem.write8(regs[EDI], mem.read8(regs[ESI])); regs[ESI] += step; regs[EDI] += step }
                0xA5 -> {
                    if (op16) mem.write16(regs[EDI], mem.read16(regs[ESI])) else mem.write32(regs[EDI], mem.read32(regs[ESI]))
                    regs[ESI] += step; regs[EDI] += step
                }
                0xA6 -> {
                    alu8(5, mem.read8(regs[ESI]), mem.read8(regs[EDI]))
                    regs[ESI] += step; regs[EDI] += step
                }
                0xA7 -> {
                    val a = if (op16) mem.read16(regs[ESI]) else mem.read32(regs[ESI])
                    val b = if (op16) mem.read16(regs[EDI]) else mem.read32(regs[EDI])
                    aluSize(5, a, b)
                    regs[ESI] += step; regs[EDI] += step
                }
                0xAA -> { mem.write8(regs[EDI], regs[EAX]); regs[EDI] += step }
                0xAB -> {
                    if (op16) mem.write16(regs[EDI], regs[EAX]) else mem.write32(regs[EDI], regs[EAX])
                    regs[EDI] += step
                }
                0xAC -> { setReg8(EAX, mem.read8(regs[ESI])); regs[ESI] += step }
                0xAD -> {
                    setRegSize(EAX, if (op16) mem.read16(regs[ESI]) else mem.read32(regs[ESI]))
                    regs[ESI] += step
                }
                0xAE -> { alu8(5, regs[EAX] and 0xFF, mem.read8(regs[EDI])); regs[EDI] += step }
                0xAF -> {
                    val b = if (op16) mem.read16(regs[EDI]) else mem.read32(regs[EDI])
                    aluSize(5, getRegSize(EAX), b)
                    regs[EDI] += step
                }
            }
            if (repMode != 0) {
                regs[ECX]--
                if (op == 0xA6 || op == 0xA7 || op == 0xAE || op == 0xAF) {
                    if (repMode == 2 && !getFlag(FLAG_ZF)) break
                    if (repMode == 1 && getFlag(FLAG_ZF)) break
                }
            }
            done++
        }
    }
}
