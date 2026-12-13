package com.example.pcvm.cpu

import com.example.pcvm.hw.IoPorts
import com.example.pcvm.hw.MemoryBus

enum class StepOutcome {
    OK,
    HALTED,
    WAIT_FOR_KEY,
    PROGRAM_EXIT,
    FAULT
}

enum class IntOutcome {
    HANDLED,
    UNHANDLED,
    WAIT_FOR_KEY,
    PROGRAM_EXIT
}

fun interface InterruptInterceptor {
    fun handleInterrupt(cpu: X86Cpu, intNum: Int): IntOutcome
}

/**
 * Real-mode 8086 / 80186 CPU emulator with full ModR/M decoding, segment overrides,
 * REP string operations, hardware I/O ports, and BIOS/DOS interrupt trapping.
 */
class X86Cpu(
    val mem: MemoryBus,
    val ports: IoPorts
) {
    companion object {
        const val AX = 0; const val CX = 1; const val DX = 2; const val BX = 3
        const val SP = 4; const val BP = 5; const val SI = 6; const val DI = 7

        const val ES = 0; const val CS = 1; const val SS = 2; const val DS = 3

        const val FLAG_CF = 0x0001
        const val FLAG_PF = 0x0004
        const val FLAG_AF = 0x0010
        const val FLAG_ZF = 0x0040
        const val FLAG_SF = 0x0080
        const val FLAG_TF = 0x0100
        const val FLAG_IF = 0x0200
        const val FLAG_DF = 0x0400
        const val FLAG_OF = 0x0800

        private val PARITY_TABLE = BooleanArray(256) { i ->
            Integer.bitCount(i) % 2 == 0
        }
    }

    val regs = IntArray(8)
    val segs = IntArray(4)
    var ip: Int = 0x0100
    var flags: Int = 0x0202
    var halted: Boolean = false
    var totalCycles: Long = 0L
    var lastFault: String? = null

    var interceptor: InterruptInterceptor? = null

    private var segOverride: Int = -1
    private var repMode: Int = 0 // 0=none, 1=REP/REPE(F3), 2=REPNE(F2)

    fun reset() {
        regs.fill(0)
        segs[ES] = 0x1000
        segs[CS] = 0x1000
        segs[SS] = 0x1000
        segs[DS] = 0x1000
        regs[SP] = 0xFFFE
        ip = 0x0100
        flags = 0x0202
        halted = false
        totalCycles = 0L
        lastFault = null
        segOverride = -1
        repMode = 0
    }

    fun getReg8(idx: Int): Int {
        val r = idx and 3
        return if ((idx and 4) == 0) {
            regs[r] and 0xFF
        } else {
            (regs[r] ushr 8) and 0xFF
        }
    }

    fun setReg8(idx: Int, value: Int) {
        val r = idx and 3
        val v = value and 0xFF
        if ((idx and 4) == 0) {
            regs[r] = (regs[r] and 0xFF00) or v
        } else {
            regs[r] = (regs[r] and 0x00FF) or (v shl 8)
        }
    }

    fun getReg16(idx: Int): Int = regs[idx and 7] and 0xFFFF
    fun setReg16(idx: Int, value: Int) {
        regs[idx and 7] = value and 0xFFFF
    }

    fun getFlag(mask: Int): Boolean = (flags and mask) != 0
    fun setFlag(mask: Int, on: Boolean) {
        flags = if (on) (flags or mask) else (flags and mask.inv())
    }

    private fun fetch8(): Int {
        val v = mem.read8(segs[CS], ip)
        ip = (ip + 1) and 0xFFFF
        return v
    }

    private fun fetch16(): Int {
        val lo = fetch8()
        val hi = fetch8()
        return lo or (hi shl 8)
    }

    private fun s8(v: Int): Int = ((v and 0xFF) shl 24) shr 24
    private fun s16(v: Int): Int = ((v and 0xFFFF) shl 16) shr 16

    fun push16(value: Int) {
        regs[SP] = (regs[SP] - 2) and 0xFFFF
        mem.write16(segs[SS], regs[SP], value and 0xFFFF)
    }

    fun pop16(): Int {
        val v = mem.read16(segs[SS], regs[SP])
        regs[SP] = (regs[SP] + 2) and 0xFFFF
        return v
    }

    private fun dataSeg(defaultSeg: Int = DS): Int =
        if (segOverride >= 0) segOverride else defaultSeg

    private data class EffectiveAddr(val seg: Int, val off: Int)

    private fun decodeEA(mod: Int, rm: Int): EffectiveAddr {
        var useSS = false
        val baseOff = when (rm) {
            0 -> regs[BX] + regs[SI]
            1 -> regs[BX] + regs[DI]
            2 -> { useSS = true; regs[BP] + regs[SI] }
            3 -> { useSS = true; regs[BP] + regs[DI] }
            4 -> regs[SI]
            5 -> regs[DI]
            6 -> if (mod == 0) {
                fetch16()
            } else {
                useSS = true
                regs[BP]
            }
            7 -> regs[BX]
            else -> 0
        }
        val disp = when (mod) {
            1 -> s8(fetch8())
            2 -> s16(fetch16())
            else -> 0
        }
        val seg = dataSeg(if (useSS) SS else DS)
        return EffectiveAddr(seg, (baseOff + disp) and 0xFFFF)
    }

    private fun readRM8(modrm: Int, ea: EffectiveAddr?): Int {
        val mod = (modrm ushr 6) and 3
        val rm = modrm and 7
        return if (mod == 3) getReg8(rm) else mem.read8(ea!!.seg, ea.off)
    }

    private fun writeRM8(modrm: Int, ea: EffectiveAddr?, value: Int) {
        val mod = (modrm ushr 6) and 3
        val rm = modrm and 7
        if (mod == 3) setReg8(rm, value) else mem.write8(ea!!.seg, ea.off, value)
    }

    private fun readRM16(modrm: Int, ea: EffectiveAddr?): Int {
        val mod = (modrm ushr 6) and 3
        val rm = modrm and 7
        return if (mod == 3) getReg16(rm) else mem.read16(ea!!.seg, ea.off)
    }

    private fun writeRM16(modrm: Int, ea: EffectiveAddr?, value: Int) {
        val mod = (modrm ushr 6) and 3
        val rm = modrm and 7
        if (mod == 3) setReg16(rm, value) else mem.write16(ea!!.seg, ea.off, value)
    }

    private fun decodeModRM(): Triple<Int, Int, EffectiveAddr?> {
        val modrm = fetch8()
        val mod = (modrm ushr 6) and 3
        val reg = (modrm ushr 3) and 7
        val rm = modrm and 7
        val ea = if (mod == 3) null else decodeEA(mod, rm)
        return Triple(modrm, reg, ea)
    }

    // --- Flag helpers ---
    private fun updateSzp8(res: Int) {
        val r = res and 0xFF
        setFlag(FLAG_ZF, r == 0)
        setFlag(FLAG_SF, (r and 0x80) != 0)
        setFlag(FLAG_PF, PARITY_TABLE[r])
    }

    private fun updateSzp16(res: Int) {
        val r = res and 0xFFFF
        setFlag(FLAG_ZF, r == 0)
        setFlag(FLAG_SF, (r and 0x8000) != 0)
        setFlag(FLAG_PF, PARITY_TABLE[r and 0xFF])
    }

    private fun add8(a: Int, b: Int, carry: Int = 0): Int {
        val res = (a and 0xFF) + (b and 0xFF) + carry
        val r = res and 0xFF
        setFlag(FLAG_CF, res > 0xFF)
        setFlag(FLAG_AF, ((a xor b xor res) and 0x10) != 0)
        setFlag(FLAG_OF, (((a xor res) and (b xor res)) and 0x80) != 0)
        updateSzp8(r)
        return r
    }

    private fun add16(a: Int, b: Int, carry: Int = 0): Int {
        val res = (a and 0xFFFF) + (b and 0xFFFF) + carry
        val r = res and 0xFFFF
        setFlag(FLAG_CF, res > 0xFFFF)
        setFlag(FLAG_AF, ((a xor b xor res) and 0x10) != 0)
        setFlag(FLAG_OF, (((a xor res) and (b xor res)) and 0x8000) != 0)
        updateSzp16(r)
        return r
    }

    private fun sub8(a: Int, b: Int, borrow: Int = 0): Int {
        val av = a and 0xFF
        val bv = b and 0xFF
        val res = av - bv - borrow
        val r = res and 0xFF
        setFlag(FLAG_CF, res < 0)
        setFlag(FLAG_AF, ((av xor bv xor res) and 0x10) != 0)
        setFlag(FLAG_OF, (((av xor bv) and (av xor res)) and 0x80) != 0)
        updateSzp8(r)
        return r
    }

    private fun sub16(a: Int, b: Int, borrow: Int = 0): Int {
        val av = a and 0xFFFF
        val bv = b and 0xFFFF
        val res = av - bv - borrow
        val r = res and 0xFFFF
        setFlag(FLAG_CF, res < 0)
        setFlag(FLAG_AF, ((av xor bv xor res) and 0x10) != 0)
        setFlag(FLAG_OF, (((av xor bv) and (av xor res)) and 0x8000) != 0)
        updateSzp16(r)
        return r
    }

    private fun logic8(r: Int): Int {
        val v = r and 0xFF
        setFlag(FLAG_CF, false)
        setFlag(FLAG_OF, false)
        setFlag(FLAG_AF, false)
        updateSzp8(v)
        return v
    }

    private fun logic16(r: Int): Int {
        val v = r and 0xFFFF
        setFlag(FLAG_CF, false)
        setFlag(FLAG_OF, false)
        setFlag(FLAG_AF, false)
        updateSzp16(v)
        return v
    }

    private fun alu8(op: Int, a: Int, b: Int): Int = when (op and 7) {
        0 -> add8(a, b, 0)
        1 -> logic8(a or b)
        2 -> add8(a, b, if (getFlag(FLAG_CF)) 1 else 0)
        3 -> sub8(a, b, if (getFlag(FLAG_CF)) 1 else 0)
        4 -> logic8(a and b)
        5 -> sub8(a, b, 0)
        6 -> logic8(a xor b)
        7 -> { sub8(a, b, 0); a and 0xFF }
        else -> a
    }

    private fun alu16(op: Int, a: Int, b: Int): Int = when (op and 7) {
        0 -> add16(a, b, 0)
        1 -> logic16(a or b)
        2 -> add16(a, b, if (getFlag(FLAG_CF)) 1 else 0)
        3 -> sub16(a, b, if (getFlag(FLAG_CF)) 1 else 0)
        4 -> logic16(a and b)
        5 -> sub16(a, b, 0)
        6 -> logic16(a xor b)
        7 -> { sub16(a, b, 0); a and 0xFFFF }
        else -> a
    }

    private fun shift8(op: Int, value: Int, countRaw: Int): Int {
        val count = countRaw and 0x1F
        if (count == 0) return value and 0xFF
        var v = value and 0xFF
        when (op and 7) {
            0 -> { // ROL
                val c = count and 7
                if (c != 0) {
                    v = ((v shl c) or (v ushr (8 - c))) and 0xFF
                }
                setFlag(FLAG_CF, (v and 1) != 0)
                if (count == 1) setFlag(FLAG_OF, ((v ushr 7) xor (v and 1)) != 0)
            }
            1 -> { // ROR
                val c = count and 7
                if (c != 0) {
                    v = ((v ushr c) or (v shl (8 - c))) and 0xFF
                }
                setFlag(FLAG_CF, (v and 0x80) != 0)
                if (count == 1) setFlag(FLAG_OF, (((v ushr 7) xor (v ushr 6)) and 1) != 0)
            }
            2 -> { // RCL
                var cf = if (getFlag(FLAG_CF)) 1 else 0
                repeat(count) {
                    val newCf = (v ushr 7) and 1
                    v = ((v shl 1) or cf) and 0xFF
                    cf = newCf
                }
                setFlag(FLAG_CF, cf != 0)
                if (count == 1) setFlag(FLAG_OF, ((v ushr 7) xor cf) != 0)
            }
            3 -> { // RCR
                var cf = if (getFlag(FLAG_CF)) 1 else 0
                repeat(count) {
                    val newCf = v and 1
                    v = (v ushr 1) or (cf shl 7)
                    cf = newCf
                }
                setFlag(FLAG_CF, cf != 0)
                if (count == 1) setFlag(FLAG_OF, (((v ushr 7) xor (v ushr 6)) and 1) != 0)
            }
            4, 6 -> { // SHL/SAL
                val cf = if (count <= 8) ((v shl (count - 1)) and 0x80) != 0 else false
                val origMsb = (v and 0x80) != 0
                v = (v shl count) and 0xFF
                setFlag(FLAG_CF, cf)
                if (count == 1) setFlag(FLAG_OF, ((v and 0x80) != 0) xor origMsb)
                updateSzp8(v)
            }
            5 -> { // SHR
                val origMsb = (v and 0x80) != 0
                val cf = if (count <= 8) ((v ushr (count - 1)) and 1) != 0 else false
                v = v ushr count
                setFlag(FLAG_CF, cf)
                if (count == 1) setFlag(FLAG_OF, origMsb)
                updateSzp8(v)
            }
            7 -> { // SAR
                val sv = s8(v)
                val cf = ((sv shr minOf(count - 1, 7)) and 1) != 0
                v = (sv shr count) and 0xFF
                setFlag(FLAG_CF, cf)
                if (count == 1) setFlag(FLAG_OF, false)
                updateSzp8(v)
            }
        }
        return v
    }

    private fun shift16(op: Int, value: Int, countRaw: Int): Int {
        val count = countRaw and 0x1F
        if (count == 0) return value and 0xFFFF
        var v = value and 0xFFFF
        when (op and 7) {
            0 -> { // ROL
                val c = count and 15
                if (c != 0) {
                    v = ((v shl c) or (v ushr (16 - c))) and 0xFFFF
                }
                setFlag(FLAG_CF, (v and 1) != 0)
                if (count == 1) setFlag(FLAG_OF, ((v ushr 15) xor (v and 1)) != 0)
            }
            1 -> { // ROR
                val c = count and 15
                if (c != 0) {
                    v = ((v ushr c) or (v shl (16 - c))) and 0xFFFF
                }
                setFlag(FLAG_CF, (v and 0x8000) != 0)
                if (count == 1) setFlag(FLAG_OF, (((v ushr 15) xor (v ushr 14)) and 1) != 0)
            }
            2 -> { // RCL
                var cf = if (getFlag(FLAG_CF)) 1 else 0
                repeat(count) {
                    val newCf = (v ushr 15) and 1
                    v = ((v shl 1) or cf) and 0xFFFF
                    cf = newCf
                }
                setFlag(FLAG_CF, cf != 0)
                if (count == 1) setFlag(FLAG_OF, ((v ushr 15) xor cf) != 0)
            }
            3 -> { // RCR
                var cf = if (getFlag(FLAG_CF)) 1 else 0
                repeat(count) {
                    val newCf = v and 1
                    v = (v ushr 1) or (cf shl 15)
                    cf = newCf
                }
                setFlag(FLAG_CF, cf != 0)
                if (count == 1) setFlag(FLAG_OF, (((v ushr 15) xor (v ushr 14)) and 1) != 0)
            }
            4, 6 -> { // SHL/SAL
                val cf = if (count <= 16) ((v shl (count - 1)) and 0x8000) != 0 else false
                val origMsb = (v and 0x8000) != 0
                v = (v shl count) and 0xFFFF
                setFlag(FLAG_CF, cf)
                if (count == 1) setFlag(FLAG_OF, ((v and 0x8000) != 0) xor origMsb)
                updateSzp16(v)
            }
            5 -> { // SHR
                val origMsb = (v and 0x8000) != 0
                val cf = if (count <= 16) ((v ushr (count - 1)) and 1) != 0 else false
                v = v ushr count
                setFlag(FLAG_CF, cf)
                if (count == 1) setFlag(FLAG_OF, origMsb)
                updateSzp16(v)
            }
            7 -> { // SAR
                val sv = s16(v)
                val cf = ((sv shr minOf(count - 1, 15)) and 1) != 0
                v = (sv shr count) and 0xFFFF
                setFlag(FLAG_CF, cf)
                if (count == 1) setFlag(FLAG_OF, false)
                updateSzp16(v)
            }
        }
        return v
    }

    private fun checkCond(cc: Int): Boolean = when (cc and 0x0F) {
        0x0 -> getFlag(FLAG_OF)
        0x1 -> !getFlag(FLAG_OF)
        0x2 -> getFlag(FLAG_CF)
        0x3 -> !getFlag(FLAG_CF)
        0x4 -> getFlag(FLAG_ZF)
        0x5 -> !getFlag(FLAG_ZF)
        0x6 -> getFlag(FLAG_CF) || getFlag(FLAG_ZF)
        0x7 -> !getFlag(FLAG_CF) && !getFlag(FLAG_ZF)
        0x8 -> getFlag(FLAG_SF)
        0x9 -> !getFlag(FLAG_SF)
        0xA -> getFlag(FLAG_PF)
        0xB -> !getFlag(FLAG_PF)
        0xC -> getFlag(FLAG_SF) != getFlag(FLAG_OF)
        0xD -> getFlag(FLAG_SF) == getFlag(FLAG_OF)
        0xE -> getFlag(FLAG_ZF) || (getFlag(FLAG_SF) != getFlag(FLAG_OF))
        0xF -> !getFlag(FLAG_ZF) && (getFlag(FLAG_SF) == getFlag(FLAG_OF))
        else -> false
    }

    private fun invokeInterrupt(intNum: Int, instrStartIp: Int): StepOutcome {
        val handler = interceptor
        if (handler != null) {
            when (handler.handleInterrupt(this, intNum and 0xFF)) {
                IntOutcome.HANDLED -> return StepOutcome.OK
                IntOutcome.WAIT_FOR_KEY -> {
                    ip = instrStartIp
                    return StepOutcome.WAIT_FOR_KEY
                }
                IntOutcome.PROGRAM_EXIT -> {
                    halted = true
                    return StepOutcome.PROGRAM_EXIT
                }
                IntOutcome.UNHANDLED -> { /* Fall through to IVT if populated */ }
            }
        }
        val vecAddr = (intNum and 0xFF) * 4
        val newIp = mem.read16(vecAddr)
        val newCs = mem.read16(vecAddr + 2)
        if (newCs == 0 && newIp == 0) {
            return StepOutcome.OK
        }
        push16(flags)
        setFlag(FLAG_IF, false)
        setFlag(FLAG_TF, false)
        push16(segs[CS])
        push16(ip)
        segs[CS] = newCs
        ip = newIp
        return StepOutcome.OK
    }

    fun step(): StepOutcome {
        if (halted) return StepOutcome.HALTED
        val instrStartIp = ip
        segOverride = -1
        repMode = 0

        var op = fetch8()
        var prefixCount = 0
        while (prefixCount < 8) {
            when (op) {
                0x26 -> { segOverride = ES; op = fetch8(); prefixCount++ }
                0x2E -> { segOverride = CS; op = fetch8(); prefixCount++ }
                0x36 -> { segOverride = SS; op = fetch8(); prefixCount++ }
                0x3E -> { segOverride = DS; op = fetch8(); prefixCount++ }
                0xF2 -> { repMode = 2; op = fetch8(); prefixCount++ }
                0xF3 -> { repMode = 1; op = fetch8(); prefixCount++ }
                0xF0 -> { op = fetch8(); prefixCount++ } // LOCK
                else -> break
            }
        }

        totalCycles++

        when (op) {
            // ALU r/m8, r8 / r/m16, r16 / r8, r/m8 / r16, r/m16 / AL, imm8 / AX, imm16
            in 0x00..0x3D -> {
                val low = op and 7
                val aluOp = (op ushr 3) and 7
                if (low < 6) {
                    when (low) {
                        0 -> {
                            val (m, r, ea) = decodeModRM()
                            val res = alu8(aluOp, readRM8(m, ea), getReg8(r))
                            if (aluOp != 7) writeRM8(m, ea, res)
                        }
                        1 -> {
                            val (m, r, ea) = decodeModRM()
                            val res = alu16(aluOp, readRM16(m, ea), getReg16(r))
                            if (aluOp != 7) writeRM16(m, ea, res)
                        }
                        2 -> {
                            val (m, r, ea) = decodeModRM()
                            val res = alu8(aluOp, getReg8(r), readRM8(m, ea))
                            if (aluOp != 7) setReg8(r, res)
                        }
                        3 -> {
                            val (m, r, ea) = decodeModRM()
                            val res = alu16(aluOp, getReg16(r), readRM16(m, ea))
                            if (aluOp != 7) setReg16(r, res)
                        }
                        4 -> {
                            val imm = fetch8()
                            val res = alu8(aluOp, getReg8(0), imm)
                            if (aluOp != 7) setReg8(0, res)
                        }
                        5 -> {
                            val imm = fetch16()
                            val res = alu16(aluOp, getReg16(0), imm)
                            if (aluOp != 7) setReg16(0, res)
                        }
                    }
                } else {
                    // Segment push/pop and DAA/DAS/AAA/AAS
                    when (op) {
                        0x06 -> push16(segs[ES])
                        0x07 -> segs[ES] = pop16()
                        0x0E -> push16(segs[CS])
                        0x16 -> push16(segs[SS])
                        0x17 -> segs[SS] = pop16()
                        0x1E -> push16(segs[DS])
                        0x1F -> segs[DS] = pop16()
                        0x27 -> daa()
                        0x2F -> das()
                        0x37 -> aaa()
                        0x3F -> aas()
                    }
                }
            }

            // INC r16 (0x40..0x47) & DEC r16 (0x48..0x4F)
            in 0x40..0x47 -> {
                val r = op and 7
                val prevCf = getFlag(FLAG_CF)
                setReg16(r, add16(getReg16(r), 1, 0))
                setFlag(FLAG_CF, prevCf)
            }
            in 0x48..0x4F -> {
                val r = op and 7
                val prevCf = getFlag(FLAG_CF)
                setReg16(r, sub16(getReg16(r), 1, 0))
                setFlag(FLAG_CF, prevCf)
            }

            // PUSH r16 (0x50..0x57) & POP r16 (0x58..0x5F)
            in 0x50..0x57 -> {
                val r = op and 7
                if (r == SP) {
                    val v = (regs[SP] - 2) and 0xFFFF
                    regs[SP] = v
                    mem.write16(segs[SS], v, v)
                } else {
                    push16(getReg16(r))
                }
            }
            in 0x58..0x5F -> setReg16(op and 7, pop16())

            // 80186 PUSHA / POPA / PUSH imm16 / IMUL / PUSH imm8
            0x60 -> {
                val origSp = regs[SP]
                push16(regs[AX]); push16(regs[CX]); push16(regs[DX]); push16(regs[BX])
                push16(origSp); push16(regs[BP]); push16(regs[SI]); push16(regs[DI])
            }
            0x61 -> {
                regs[DI] = pop16(); regs[SI] = pop16(); regs[BP] = pop16()
                pop16() // discard SP
                regs[BX] = pop16(); regs[DX] = pop16(); regs[CX] = pop16(); regs[AX] = pop16()
            }
            0x68 -> push16(fetch16())
            0x69 -> {
                val (m, r, ea) = decodeModRM()
                val imm = s16(fetch16())
                val src = s16(readRM16(m, ea))
                val prod = src * imm
                setReg16(r, prod and 0xFFFF)
                val ov = prod < -32768 || prod > 32767
                setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
            }
            0x6A -> push16(s8(fetch8()) and 0xFFFF)
            0x6B -> {
                val (m, r, ea) = decodeModRM()
                val imm = s8(fetch8())
                val src = s16(readRM16(m, ea))
                val prod = src * imm
                setReg16(r, prod and 0xFFFF)
                val ov = prod < -32768 || prod > 32767
                setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
            }

            // INSB/INSW/OUTSB/OUTSW
            0x6C -> {
                val v = ports.in8(regs[DX])
                mem.write8(segs[ES], regs[DI], v)
                regs[DI] = (regs[DI] + if (getFlag(FLAG_DF)) -1 else 1) and 0xFFFF
            }
            0x6D -> {
                val v = ports.in16(regs[DX])
                mem.write16(segs[ES], regs[DI], v)
                regs[DI] = (regs[DI] + if (getFlag(FLAG_DF)) -2 else 2) and 0xFFFF
            }
            0x6E -> {
                val v = mem.read8(dataSeg(), regs[SI])
                ports.out8(regs[DX], v)
                regs[SI] = (regs[SI] + if (getFlag(FLAG_DF)) -1 else 1) and 0xFFFF
            }
            0x6F -> {
                val v = mem.read16(dataSeg(), regs[SI])
                ports.out16(regs[DX], v)
                regs[SI] = (regs[SI] + if (getFlag(FLAG_DF)) -2 else 2) and 0xFFFF
            }

            // Conditional jumps Jcc rel8 (0x70..0x7F)
            in 0x70..0x7F -> {
                val disp = s8(fetch8())
                if (checkCond(op)) {
                    ip = (ip + disp) and 0xFFFF
                }
            }

            // Immediate ALU group 0x80..0x83
            0x80, 0x82 -> {
                val (m, regOp, ea) = decodeModRM()
                val imm = fetch8()
                val res = alu8(regOp, readRM8(m, ea), imm)
                if (regOp != 7) writeRM8(m, ea, res)
            }
            0x81 -> {
                val (m, regOp, ea) = decodeModRM()
                val imm = fetch16()
                val res = alu16(regOp, readRM16(m, ea), imm)
                if (regOp != 7) writeRM16(m, ea, res)
            }
            0x83 -> {
                val (m, regOp, ea) = decodeModRM()
                val imm = s8(fetch8()) and 0xFFFF
                val res = alu16(regOp, readRM16(m, ea), imm)
                if (regOp != 7) writeRM16(m, ea, res)
            }

            // TEST / XCHG
            0x84 -> {
                val (m, r, ea) = decodeModRM()
                logic8(readRM8(m, ea) and getReg8(r))
            }
            0x85 -> {
                val (m, r, ea) = decodeModRM()
                logic16(readRM16(m, ea) and getReg16(r))
            }
            0x86 -> {
                val (m, r, ea) = decodeModRM()
                val a = readRM8(m, ea)
                val b = getReg8(r)
                writeRM8(m, ea, b)
                setReg8(r, a)
            }
            0x87 -> {
                val (m, r, ea) = decodeModRM()
                val a = readRM16(m, ea)
                val b = getReg16(r)
                writeRM16(m, ea, b)
                setReg16(r, a)
            }

            // MOV variants 0x88..0x8E
            0x88 -> { val (m, r, ea) = decodeModRM(); writeRM8(m, ea, getReg8(r)) }
            0x89 -> { val (m, r, ea) = decodeModRM(); writeRM16(m, ea, getReg16(r)) }
            0x8A -> { val (m, r, ea) = decodeModRM(); setReg8(r, readRM8(m, ea)) }
            0x8B -> { val (m, r, ea) = decodeModRM(); setReg16(r, readRM16(m, ea)) }
            0x8C -> { val (m, r, ea) = decodeModRM(); writeRM16(m, ea, segs[r and 3]) }
            0x8D -> { // LEA
                val (_, r, ea) = decodeModRM()
                if (ea != null) setReg16(r, ea.off)
            }
            0x8E -> { val (m, r, ea) = decodeModRM(); segs[r and 3] = readRM16(m, ea) }
            0x8F -> { // POP r/m16
                val (m, _, ea) = decodeModRM()
                writeRM16(m, ea, pop16())
            }

            // NOP / XCHG AX, r16 (0x90..0x97)
            0x90 -> { /* NOP */ }
            in 0x91..0x97 -> {
                val r = op and 7
                val tmp = regs[AX]
                regs[AX] = regs[r]
                regs[r] = tmp
            }

            0x98 -> { // CBW
                val al = getReg8(0)
                setReg16(AX, s8(al) and 0xFFFF)
            }
            0x99 -> { // CWD
                regs[DX] = if ((regs[AX] and 0x8000) != 0) 0xFFFF else 0x0000
            }
            0x9A -> { // CALL far ptr16:16
                val newIp = fetch16()
                val newCs = fetch16()
                push16(segs[CS])
                push16(ip)
                segs[CS] = newCs
                ip = newIp
            }
            0x9B -> { /* WAIT */ }
            0x9C -> push16(flags)
            0x9D -> flags = pop16() or 0x0002
            0x9E -> flags = (flags and 0xFF00) or (getReg8(4) and 0xD5) or 0x02 // SAHF
            0x9F -> setReg8(4, flags and 0xFF) // LAHF

            // MOV AL/AX, [moffs] and [moffs], AL/AX
            0xA0 -> setReg8(0, mem.read8(dataSeg(), fetch16()))
            0xA1 -> setReg16(AX, mem.read16(dataSeg(), fetch16()))
            0xA2 -> mem.write8(dataSeg(), fetch16(), getReg8(0))
            0xA3 -> mem.write16(dataSeg(), fetch16(), getReg16(AX))

            // String ops (with optional REP/REPE/REPNE)
            0xA4, 0xA5, 0xA6, 0xA7, 0xAA, 0xAB, 0xAC, 0xAD, 0xAE, 0xAF -> execStringOp(op)

            // TEST AL/AX, imm
            0xA8 -> logic8(getReg8(0) and fetch8())
            0xA9 -> logic16(getReg16(AX) and fetch16())

            // MOV r8/r16, imm (0xB0..0xBF)
            in 0xB0..0xB7 -> setReg8(op and 7, fetch8())
            in 0xB8..0xBF -> setReg16(op and 7, fetch16())

            // 80186 Shifts by imm8
            0xC0 -> {
                val (m, r, ea) = decodeModRM()
                val cnt = fetch8()
                writeRM8(m, ea, shift8(r, readRM8(m, ea), cnt))
            }
            0xC1 -> {
                val (m, r, ea) = decodeModRM()
                val cnt = fetch8()
                writeRM16(m, ea, shift16(r, readRM16(m, ea), cnt))
            }

            // RET / RETF
            0xC2 -> { val imm = fetch16(); ip = pop16(); regs[SP] = (regs[SP] + imm) and 0xFFFF }
            0xC3 -> { ip = pop16() }
            0xCA -> { val imm = fetch16(); ip = pop16(); segs[CS] = pop16(); regs[SP] = (regs[SP] + imm) and 0xFFFF }
            0xCB -> { ip = pop16(); segs[CS] = pop16() }

            // LES / LDS
            0xC4 -> {
                val (_, r, ea) = decodeModRM()
                if (ea != null) {
                    setReg16(r, mem.read16(ea.seg, ea.off))
                    segs[ES] = mem.read16(ea.seg, (ea.off + 2) and 0xFFFF)
                }
            }
            0xC5 -> {
                val (_, r, ea) = decodeModRM()
                if (ea != null) {
                    setReg16(r, mem.read16(ea.seg, ea.off))
                    segs[DS] = mem.read16(ea.seg, (ea.off + 2) and 0xFFFF)
                }
            }

            // MOV r/m, imm
            0xC6 -> {
                val (m, _, ea) = decodeModRM()
                writeRM8(m, ea, fetch8())
            }
            0xC7 -> {
                val (m, _, ea) = decodeModRM()
                writeRM16(m, ea, fetch16())
            }

            // ENTER / LEAVE (80186)
            0xC8 -> {
                val alloc = fetch16()
                val level = fetch8() and 0x1F
                push16(regs[BP])
                val frameTemp = regs[SP]
                if (level > 0) {
                    for (i in 1 until level) {
                        regs[BP] = (regs[BP] - 2) and 0xFFFF
                        push16(mem.read16(segs[SS], regs[BP]))
                    }
                    push16(frameTemp)
                }
                regs[BP] = frameTemp
                regs[SP] = (regs[SP] - alloc) and 0xFFFF
            }
            0xC9 -> {
                regs[SP] = regs[BP]
                regs[BP] = pop16()
            }

            // Interrupts
            0xCC -> return invokeInterrupt(3, instrStartIp)
            0xCD -> {
                val intNum = fetch8()
                return invokeInterrupt(intNum, instrStartIp)
            }
            0xCE -> if (getFlag(FLAG_OF)) return invokeInterrupt(4, instrStartIp)
            0xCF -> { // IRET
                ip = pop16()
                segs[CS] = pop16()
                flags = pop16() or 0x0002
            }

            // Shifts by 1 or CL (0xD0..0xD3)
            0xD0 -> { val (m, r, ea) = decodeModRM(); writeRM8(m, ea, shift8(r, readRM8(m, ea), 1)) }
            0xD1 -> { val (m, r, ea) = decodeModRM(); writeRM16(m, ea, shift16(r, readRM16(m, ea), 1)) }
            0xD2 -> { val (m, r, ea) = decodeModRM(); writeRM8(m, ea, shift8(r, readRM8(m, ea), getReg8(1))) }
            0xD3 -> { val (m, r, ea) = decodeModRM(); writeRM16(m, ea, shift16(r, readRM16(m, ea), getReg8(1))) }

            0xD4 -> { // AAM
                val base = fetch8()
                if (base != 0) {
                    val al = getReg8(0)
                    setReg8(4, al / base)
                    setReg8(0, al % base)
                    updateSzp8(getReg8(0))
                }
            }
            0xD5 -> { // AAD
                val base = fetch8()
                val res = (getReg8(0) + getReg8(4) * base) and 0xFF
                setReg16(AX, res)
                updateSzp8(res)
            }
            0xD7 -> { // XLAT
                val addr = (regs[BX] + getReg8(0)) and 0xFFFF
                setReg8(0, mem.read8(dataSeg(), addr))
            }

            // LOOPNE, LOOPE, LOOP, JCXZ
            0xE0 -> {
                val disp = s8(fetch8())
                regs[CX] = (regs[CX] - 1) and 0xFFFF
                if (regs[CX] != 0 && !getFlag(FLAG_ZF)) ip = (ip + disp) and 0xFFFF
            }
            0xE1 -> {
                val disp = s8(fetch8())
                regs[CX] = (regs[CX] - 1) and 0xFFFF
                if (regs[CX] != 0 && getFlag(FLAG_ZF)) ip = (ip + disp) and 0xFFFF
            }
            0xE2 -> {
                val disp = s8(fetch8())
                regs[CX] = (regs[CX] - 1) and 0xFFFF
                if (regs[CX] != 0) ip = (ip + disp) and 0xFFFF
            }
            0xE3 -> {
                val disp = s8(fetch8())
                if (regs[CX] == 0) ip = (ip + disp) and 0xFFFF
            }

            // IN/OUT imm8
            0xE4 -> setReg8(0, ports.in8(fetch8()))
            0xE5 -> setReg16(AX, ports.in16(fetch8()))
            0xE6 -> ports.out8(fetch8(), getReg8(0))
            0xE7 -> ports.out16(fetch8(), getReg16(AX))

            // CALL / JMP
            0xE8 -> {
                val disp = s16(fetch16())
                push16(ip)
                ip = (ip + disp) and 0xFFFF
            }
            0xE9 -> {
                val disp = s16(fetch16())
                ip = (ip + disp) and 0xFFFF
            }
            0xEA -> {
                val newIp = fetch16()
                val newCs = fetch16()
                segs[CS] = newCs
                ip = newIp
            }
            0xEB -> {
                val disp = s8(fetch8())
                ip = (ip + disp) and 0xFFFF
            }

            // IN/OUT DX
            0xEC -> setReg8(0, ports.in8(regs[DX]))
            0xED -> setReg16(AX, ports.in16(regs[DX]))
            0xEE -> ports.out8(regs[DX], getReg8(0))
            0xEF -> ports.out16(regs[DX], getReg16(AX))

            0xF4 -> { // HLT
                halted = true
                return StepOutcome.HALTED
            }
            0xF5 -> setFlag(FLAG_CF, !getFlag(FLAG_CF)) // CMC

            // Unary / Mul / Div groups 0xF6, 0xF7
            0xF6 -> execGroupF6()
            0xF7 -> execGroupF7()

            // Flag manipulations
            0xF8 -> setFlag(FLAG_CF, false) // CLC
            0xF9 -> setFlag(FLAG_CF, true)  // STC
            0xFA -> setFlag(FLAG_IF, false) // CLI
            0xFB -> setFlag(FLAG_IF, true)  // STI
            0xFC -> setFlag(FLAG_DF, false) // CLD
            0xFD -> setFlag(FLAG_DF, true)  // STD

            0xFE -> {
                val (m, r, ea) = decodeModRM()
                val v = readRM8(m, ea)
                val prevCf = getFlag(FLAG_CF)
                when (r) {
                    0 -> { writeRM8(m, ea, add8(v, 1, 0)); setFlag(FLAG_CF, prevCf) }
                    1 -> { writeRM8(m, ea, sub8(v, 1, 0)); setFlag(FLAG_CF, prevCf) }
                }
            }
            0xFF -> {
                val (m, r, ea) = decodeModRM()
                when (r) {
                    0 -> {
                        val prevCf = getFlag(FLAG_CF)
                        writeRM16(m, ea, add16(readRM16(m, ea), 1, 0))
                        setFlag(FLAG_CF, prevCf)
                    }
                    1 -> {
                        val prevCf = getFlag(FLAG_CF)
                        writeRM16(m, ea, sub16(readRM16(m, ea), 1, 0))
                        setFlag(FLAG_CF, prevCf)
                    }
                    2 -> { // CALL r/m16
                        val target = readRM16(m, ea)
                        push16(ip)
                        ip = target
                    }
                    3 -> { // CALL far m16:16
                        if (ea != null) {
                            val newIp = mem.read16(ea.seg, ea.off)
                            val newCs = mem.read16(ea.seg, (ea.off + 2) and 0xFFFF)
                            push16(segs[CS]); push16(ip)
                            segs[CS] = newCs; ip = newIp
                        }
                    }
                    4 -> { // JMP r/m16
                        ip = readRM16(m, ea)
                    }
                    5 -> { // JMP far m16:16
                        if (ea != null) {
                            ip = mem.read16(ea.seg, ea.off)
                            segs[CS] = mem.read16(ea.seg, (ea.off + 2) and 0xFFFF)
                        }
                    }
                    6 -> push16(readRM16(m, ea))
                }
            }

            else -> {
                // Unknown opcode: record fault cleanly instead of crashing VM host
                lastFault = String.format("Invalid opcode 0x%02X at %04X:%04X", op, segs[CS], instrStartIp)
                halted = true
                return StepOutcome.FAULT
            }
        }
        return StepOutcome.OK
    }

    private fun execGroupF6() {
        val (m, r, ea) = decodeModRM()
        val v = readRM8(m, ea)
        when (r) {
            0, 1 -> logic8(v and fetch8()) // TEST r/m8, imm8
            2 -> writeRM8(m, ea, v.inv() and 0xFF) // NOT
            3 -> { // NEG
                val res = sub8(0, v, 0)
                setFlag(FLAG_CF, v != 0)
                writeRM8(m, ea, res)
            }
            4 -> { // MUL AL * r/m8 -> AX
                val prod = getReg8(0) * v
                setReg16(AX, prod)
                val hi = (prod ushr 8) != 0
                setFlag(FLAG_CF, hi); setFlag(FLAG_OF, hi)
            }
            5 -> { // IMUL
                val prod = s8(getReg8(0)) * s8(v)
                setReg16(AX, prod and 0xFFFF)
                val ov = prod < -128 || prod > 127
                setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
            }
            6 -> { // DIV AX / r/m8
                if (v == 0) { invokeInterrupt(0, ip); return }
                val dividend = regs[AX]
                val q = dividend / v
                val rem = dividend % v
                if (q > 0xFF) { invokeInterrupt(0, ip); return }
                setReg8(0, q); setReg8(4, rem)
            }
            7 -> { // IDIV
                val sv = s8(v)
                if (sv == 0) { invokeInterrupt(0, ip); return }
                val dividend = s16(regs[AX])
                val q = dividend / sv
                val rem = dividend % sv
                if (q < -128 || q > 127) { invokeInterrupt(0, ip); return }
                setReg8(0, q and 0xFF); setReg8(4, rem and 0xFF)
            }
        }
    }

    private fun execGroupF7() {
        val (m, r, ea) = decodeModRM()
        val v = readRM16(m, ea)
        when (r) {
            0, 1 -> logic16(v and fetch16()) // TEST
            2 -> writeRM16(m, ea, v.inv() and 0xFFFF) // NOT
            3 -> { // NEG
                val res = sub16(0, v, 0)
                setFlag(FLAG_CF, v != 0)
                writeRM16(m, ea, res)
            }
            4 -> { // MUL AX * r/m16 -> DX:AX
                val prod = regs[AX].toLong() * v.toLong()
                regs[AX] = (prod and 0xFFFF).toInt()
                regs[DX] = ((prod ushr 16) and 0xFFFF).toInt()
                val hi = regs[DX] != 0
                setFlag(FLAG_CF, hi); setFlag(FLAG_OF, hi)
            }
            5 -> { // IMUL
                val prod = s16(regs[AX]).toLong() * s16(v).toLong()
                regs[AX] = (prod and 0xFFFF).toInt()
                regs[DX] = ((prod ushr 16) and 0xFFFF).toInt()
                val ov = prod < -32768L || prod > 32767L
                setFlag(FLAG_CF, ov); setFlag(FLAG_OF, ov)
            }
            6 -> { // DIV DX:AX / r/m16
                if (v == 0) { invokeInterrupt(0, ip); return }
                val dividend = ((regs[DX].toLong() shl 16) or regs[AX].toLong())
                val q = dividend / v.toLong()
                val rem = dividend % v.toLong()
                if (q > 0xFFFFL) { invokeInterrupt(0, ip); return }
                regs[AX] = q.toInt() and 0xFFFF
                regs[DX] = rem.toInt() and 0xFFFF
            }
            7 -> { // IDIV
                val sv = s16(v).toLong()
                if (sv == 0L) { invokeInterrupt(0, ip); return }
                val dividend = ((regs[DX].toLong() shl 16) or regs[AX].toLong()).toInt().toLong()
                val q = dividend / sv
                val rem = dividend % sv
                if (q < -32768L || q > 32767L) { invokeInterrupt(0, ip); return }
                regs[AX] = q.toInt() and 0xFFFF
                regs[DX] = rem.toInt() and 0xFFFF
            }
        }
    }

    private fun execStringOp(op: Int) {
        val dir = if (getFlag(FLAG_DF)) -1 else 1
        val word = (op and 1) != 0
        val step = if (word) 2 * dir else dir
        val srcSeg = dataSeg()
        val hasRep = repMode != 0
        val maxIter = if (hasRep) regs[CX] else 1
        if (hasRep && maxIter == 0) return

        var count = maxIter
        while (count > 0) {
            when (op) {
                0xA4 -> { // MOVSB
                    mem.write8(segs[ES], regs[DI], mem.read8(srcSeg, regs[SI]))
                    regs[SI] = (regs[SI] + step) and 0xFFFF
                    regs[DI] = (regs[DI] + step) and 0xFFFF
                }
                0xA5 -> { // MOVSW
                    mem.write16(segs[ES], regs[DI], mem.read16(srcSeg, regs[SI]))
                    regs[SI] = (regs[SI] + step) and 0xFFFF
                    regs[DI] = (regs[DI] + step) and 0xFFFF
                }
                0xA6 -> { // CMPSB
                    sub8(mem.read8(srcSeg, regs[SI]), mem.read8(segs[ES], regs[DI]))
                    regs[SI] = (regs[SI] + step) and 0xFFFF
                    regs[DI] = (regs[DI] + step) and 0xFFFF
                }
                0xA7 -> { // CMPSW
                    sub16(mem.read16(srcSeg, regs[SI]), mem.read16(segs[ES], regs[DI]))
                    regs[SI] = (regs[SI] + step) and 0xFFFF
                    regs[DI] = (regs[DI] + step) and 0xFFFF
                }
                0xAA -> { // STOSB
                    mem.write8(segs[ES], regs[DI], getReg8(0))
                    regs[DI] = (regs[DI] + step) and 0xFFFF
                }
                0xAB -> { // STOSW
                    mem.write16(segs[ES], regs[DI], regs[AX])
                    regs[DI] = (regs[DI] + step) and 0xFFFF
                }
                0xAC -> { // LODSB
                    setReg8(0, mem.read8(srcSeg, regs[SI]))
                    regs[SI] = (regs[SI] + step) and 0xFFFF
                }
                0xAD -> { // LODSW
                    regs[AX] = mem.read16(srcSeg, regs[SI])
                    regs[SI] = (regs[SI] + step) and 0xFFFF
                }
                0xAE -> { // SCASB
                    sub8(getReg8(0), mem.read8(segs[ES], regs[DI]))
                    regs[DI] = (regs[DI] + step) and 0xFFFF
                }
                0xAF -> { // SCASW
                    sub16(regs[AX], mem.read16(segs[ES], regs[DI]))
                    regs[DI] = (regs[DI] + step) and 0xFFFF
                }
            }
            count--
            if (hasRep) {
                regs[CX] = count and 0xFFFF
                if (op == 0xA6 || op == 0xA7 || op == 0xAE || op == 0xAF) {
                    if (repMode == 1 && !getFlag(FLAG_ZF)) break
                    if (repMode == 2 && getFlag(FLAG_ZF)) break
                }
            }
        }
    }

    private fun daa() {
        var al = getReg8(0)
        val oldCf = getFlag(FLAG_CF)
        setFlag(FLAG_CF, false)
        if ((al and 0x0F) > 9 || getFlag(FLAG_AF)) {
            al += 6
            setFlag(FLAG_CF, oldCf || al > 0xFF)
            setFlag(FLAG_AF, true)
        } else {
            setFlag(FLAG_AF, false)
        }
        if (al > 0x9F || oldCf) {
            al += 0x60
            setFlag(FLAG_CF, true)
        }
        al = al and 0xFF
        setReg8(0, al)
        updateSzp8(al)
    }

    private fun das() {
        var al = getReg8(0)
        val oldCf = getFlag(FLAG_CF)
        setFlag(FLAG_CF, false)
        if ((al and 0x0F) > 9 || getFlag(FLAG_AF)) {
            al -= 6
            setFlag(FLAG_CF, oldCf || al < 0)
            setFlag(FLAG_AF, true)
        } else {
            setFlag(FLAG_AF, false)
        }
        if (al > 0x9F || oldCf) {
            al -= 0x60
            setFlag(FLAG_CF, true)
        }
        al = al and 0xFF
        setReg8(0, al)
        updateSzp8(al)
    }

    private fun aaa() {
        var al = getReg8(0)
        var ah = getReg8(4)
        if ((al and 0x0F) > 9 || getFlag(FLAG_AF)) {
            al = (al + 6) and 0x0F
            ah = (ah + 1) and 0xFF
            setFlag(FLAG_AF, true); setFlag(FLAG_CF, true)
        } else {
            al = al and 0x0F
            setFlag(FLAG_AF, false); setFlag(FLAG_CF, false)
        }
        setReg8(0, al); setReg8(4, ah)
    }

    private fun aas() {
        var al = getReg8(0)
        var ah = getReg8(4)
        if ((al and 0x0F) > 9 || getFlag(FLAG_AF)) {
            al = (al - 6) and 0x0F
            ah = (ah - 1) and 0xFF
            setFlag(FLAG_AF, true); setFlag(FLAG_CF, true)
        } else {
            al = al and 0x0F
            setFlag(FLAG_AF, false); setFlag(FLAG_CF, false)
        }
        setReg8(0, al); setReg8(4, ah)
    }
}
