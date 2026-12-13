package com.example.pcvm.cpu32

import com.example.pcvm.cpu.StepOutcome

/**
 * Extended x86-32 opcode handlers (0F xx two-byte prefix instructions + x87 FPU D8..DF).
 */
object X86Cpu32Extended {

    fun execute0F(cpu: X86Cpu32): StepOutcome {
        val op2 = cpu.fetch8()
        when (op2) {
            0x1F -> { // Multi-byte NOP
                cpu.decodeModRM()
            }
            0x31 -> { // RDTSC
                val tsc = cpu.totalCycles * 100L
                cpu.regs[X86Cpu32.EAX] = tsc.toInt()
                cpu.regs[X86Cpu32.EDX] = (tsc ushr 32).toInt()
            }
            in 0x40..0x4F -> { // CMOVcc r, rm
                val m = cpu.decodeModRM()
                val v = cpu.readRmSize(m)
                if (cpu.evalCond(op2)) cpu.setRegSize(cpu.modReg(m), v)
            }
            in 0x80..0x8F -> { // Jcc rel32 / rel16
                val disp = if (cpu.op16) cpu.fetchS16() else cpu.fetch32()
                if (cpu.evalCond(op2)) cpu.eip += disp
            }
            in 0x90..0x9F -> { // SETcc rm8
                val m = cpu.decodeModRM()
                cpu.writeRm8(m, if (cpu.evalCond(op2)) 1 else 0)
            }
            0xA2 -> { // CPUID
                when (cpu.regs[X86Cpu32.EAX]) {
                    0 -> {
                        cpu.regs[X86Cpu32.EAX] = 1
                        cpu.regs[X86Cpu32.EBX] = 0x756E6547 // "Genu"
                        cpu.regs[X86Cpu32.EDX] = 0x49656E69 // "ineI"
                        cpu.regs[X86Cpu32.ECX] = 0x6C65746E // "ntel"
                    }
                    else -> {
                        cpu.regs[X86Cpu32.EAX] = 0x00000686
                        cpu.regs[X86Cpu32.EBX] = 0x00010800
                        cpu.regs[X86Cpu32.ECX] = 0x00000000
                        cpu.regs[X86Cpu32.EDX] = 0x01800001 // FPU + CMOV + TSC + CX8
                    }
                }
            }
            0xA3 -> { // BT rm, r
                val m = cpu.decodeModRM()
                val bit = cpu.getRegSize(cpu.modReg(m)) and (if (cpu.op16) 15 else 31)
                cpu.setFlag(X86Cpu32.FLAG_CF, ((cpu.readRmSize(m) ushr bit) and 1) != 0)
            }
            0xA4, 0xA5 -> { // SHLD rm, r, imm8 / CL
                val m = cpu.decodeModRM()
                val src = cpu.getRegSize(cpu.modReg(m))
                val cnt = (if (op2 == 0xA4) cpu.fetch8() else cpu.regs[X86Cpu32.ECX]) and 31
                if (cnt > 0) {
                    val dst = cpu.readRmSize(m)
                    val res = if (cpu.op16) {
                        val combined = ((dst and 0xFFFF) shl cnt) or ((src and 0xFFFF) ushr (16 - cnt))
                        cpu.setFlag(X86Cpu32.FLAG_CF, (combined and 0x10000) != 0)
                        combined and 0xFFFF
                    } else {
                        val combined = (dst shl cnt) or (src ushr (32 - cnt))
                        cpu.setFlag(X86Cpu32.FLAG_CF, ((dst ushr (32 - cnt)) and 1) != 0)
                        combined
                    }
                    cpu.writeRmSize(m, res)
                    cpu.updateSzpSize(res)
                }
            }
            0xAC, 0xAD -> { // SHRD rm, r, imm8 / CL
                val m = cpu.decodeModRM()
                val src = cpu.getRegSize(cpu.modReg(m))
                val cnt = (if (op2 == 0xAC) cpu.fetch8() else cpu.regs[X86Cpu32.ECX]) and 31
                if (cnt > 0) {
                    val dst = cpu.readRmSize(m)
                    val res = if (cpu.op16) {
                        cpu.setFlag(X86Cpu32.FLAG_CF, ((dst ushr (cnt - 1)) and 1) != 0)
                        (((dst and 0xFFFF) ushr cnt) or ((src and 0xFFFF) shl (16 - cnt))) and 0xFFFF
                    } else {
                        cpu.setFlag(X86Cpu32.FLAG_CF, ((dst ushr (cnt - 1)) and 1) != 0)
                        (dst ushr cnt) or (src shl (32 - cnt))
                    }
                    cpu.writeRmSize(m, res)
                    cpu.updateSzpSize(res)
                }
            }
            0xAB -> { // BTS rm, r
                val m = cpu.decodeModRM()
                val bit = cpu.getRegSize(cpu.modReg(m)) and (if (cpu.op16) 15 else 31)
                val v = cpu.readRmSize(m)
                cpu.setFlag(X86Cpu32.FLAG_CF, ((v ushr bit) and 1) != 0)
                cpu.writeRmSize(m, v or (1 shl bit))
            }
            0xAF -> { // IMUL r, rm
                val m = cpu.decodeModRM()
                val r = cpu.modReg(m)
                val res = cpu.getRegSize(r).toLong() * cpu.readRmSize(m).toLong()
                cpu.setRegSize(r, res.toInt())
                val ov = if (cpu.op16) res !in Short.MIN_VALUE..Short.MAX_VALUE else res !in Int.MIN_VALUE..Int.MAX_VALUE
                cpu.setFlag(X86Cpu32.FLAG_CF, ov); cpu.setFlag(X86Cpu32.FLAG_OF, ov)
            }
            0xB0 -> { // CMPXCHG rm8, r8
                val m = cpu.decodeModRM()
                val cur = cpu.readRm8(m)
                val al = cpu.regs[X86Cpu32.EAX] and 0xFF
                cpu.alu8(7, al, cur)
                if (al == cur) cpu.writeRm8(m, cpu.getReg8(cpu.modReg(m))) else cpu.setReg8(X86Cpu32.EAX, cur)
            }
            0xB1 -> { // CMPXCHG rm, r
                val m = cpu.decodeModRM()
                val cur = cpu.readRmSize(m)
                val acc = cpu.getRegSize(X86Cpu32.EAX)
                cpu.aluSize(7, acc, cur)
                if (acc == cur) cpu.writeRmSize(m, cpu.getRegSize(cpu.modReg(m))) else cpu.setRegSize(X86Cpu32.EAX, cur)
            }
            0xB3 -> { // BTR rm, r
                val m = cpu.decodeModRM()
                val bit = cpu.getRegSize(cpu.modReg(m)) and (if (cpu.op16) 15 else 31)
                val v = cpu.readRmSize(m)
                cpu.setFlag(X86Cpu32.FLAG_CF, ((v ushr bit) and 1) != 0)
                cpu.writeRmSize(m, v and (1 shl bit).inv())
            }
            0xB6 -> { // MOVZX r, rm8
                val m = cpu.decodeModRM()
                cpu.setRegSize(cpu.modReg(m), cpu.readRm8(m) and 0xFF)
            }
            0xB7 -> { // MOVZX r32, rm16
                val m = cpu.decodeModRM()
                cpu.regs[cpu.modReg(m)] = cpu.readRm16(m) and 0xFFFF
            }
            0xBA -> { // Group 8: BT/BTS/BTR/BTC rm, imm8
                val m = cpu.decodeModRM()
                val sub = cpu.modReg(m)
                val bit = cpu.fetch8() and (if (cpu.op16) 15 else 31)
                val v = cpu.readRmSize(m)
                cpu.setFlag(X86Cpu32.FLAG_CF, ((v ushr bit) and 1) != 0)
                when (sub) {
                    5 -> cpu.writeRmSize(m, v or (1 shl bit))
                    6 -> cpu.writeRmSize(m, v and (1 shl bit).inv())
                    7 -> cpu.writeRmSize(m, v xor (1 shl bit))
                }
            }
            0xBB -> { // BTC rm, r
                val m = cpu.decodeModRM()
                val bit = cpu.getRegSize(cpu.modReg(m)) and (if (cpu.op16) 15 else 31)
                val v = cpu.readRmSize(m)
                cpu.setFlag(X86Cpu32.FLAG_CF, ((v ushr bit) and 1) != 0)
                cpu.writeRmSize(m, v xor (1 shl bit))
            }
            0xBC -> { // BSF r, rm
                val m = cpu.decodeModRM()
                val v = cpu.readRmSize(m)
                if (v == 0) cpu.setFlag(X86Cpu32.FLAG_ZF, true) else {
                    cpu.setFlag(X86Cpu32.FLAG_ZF, false)
                    cpu.setRegSize(cpu.modReg(m), Integer.numberOfTrailingZeros(v))
                }
            }
            0xBD -> { // BSR r, rm
                val m = cpu.decodeModRM()
                val v = cpu.readRmSize(m)
                if (v == 0) cpu.setFlag(X86Cpu32.FLAG_ZF, true) else {
                    cpu.setFlag(X86Cpu32.FLAG_ZF, false)
                    cpu.setRegSize(cpu.modReg(m), 31 - Integer.numberOfLeadingZeros(v))
                }
            }
            0xBE -> { // MOVSX r, rm8
                val m = cpu.decodeModRM()
                cpu.setRegSize(cpu.modReg(m), cpu.readRm8(m).toByte().toInt())
            }
            0xBF -> { // MOVSX r32, rm16
                val m = cpu.decodeModRM()
                cpu.regs[cpu.modReg(m)] = cpu.readRm16(m).toShort().toInt()
            }
            0xC0 -> { // XADD rm8, r8
                val m = cpu.decodeModRM()
                val r = cpu.modReg(m)
                val old = cpu.readRm8(m)
                val sum = cpu.alu8(0, old, cpu.getReg8(r))
                cpu.writeRm8(m, sum); cpu.setReg8(r, old)
            }
            0xC1 -> { // XADD rm, r
                val m = cpu.decodeModRM()
                val r = cpu.modReg(m)
                val old = cpu.readRmSize(m)
                val sum = cpu.aluSize(0, old, cpu.getRegSize(r))
                cpu.writeRmSize(m, sum); cpu.setRegSize(r, old)
            }
            in 0xC8..0xCF -> { // BSWAP r32
                val r = op2 - 0xC8
                cpu.regs[r] = Integer.reverseBytes(cpu.regs[r])
            }
            else -> {
                cpu.lastFault = "Unsupported 0F %02X at 0x%08X".format(op2, cpu.eip - 2)
                return StepOutcome.FAULT
            }
        }
        return StepOutcome.OK
    }

    /**
     * Handles essential x87 FPU instructions used by MinGW/MSVC CRTs (`FNINIT`, `FLDCW`,
     * `FSTCW`, `FILD`, `FSTP`, `FLD`) safely without crashing.
     */
    fun executeFpu(cpu: X86Cpu32, op: Int): StepOutcome {
        val m = cpu.decodeModRM()
        val isReg = cpu.modIsReg(m)
        val reg = cpu.modReg(m)
        val ea = m.toInt()

        if (!isReg) {
            when (op) {
                0xD9 -> when (reg) {
                    5 -> cpu.fpuControlWord = cpu.mem.read16(ea) // FLDCW
                    7 -> cpu.mem.write16(ea, cpu.fpuControlWord) // FNSTCW
                }
                0xDB -> when (reg) {
                    0 -> { // FILD m32
                        cpu.fpuTop = (cpu.fpuTop - 1) and 7
                        cpu.fpuStack[cpu.fpuTop] = cpu.mem.read32(ea).toDouble()
                    }
                    3 -> { // FISTP m32
                        cpu.mem.write32(ea, cpu.fpuStack[cpu.fpuTop].toInt())
                        cpu.fpuTop = (cpu.fpuTop + 1) and 7
                    }
                }
                0xDD -> when (reg) {
                    0 -> { // FLD m64
                        val lo = cpu.mem.read32(ea).toLong() and 0xFFFFFFFFL
                        val hi = cpu.mem.read32(ea + 4).toLong()
                        cpu.fpuTop = (cpu.fpuTop - 1) and 7
                        cpu.fpuStack[cpu.fpuTop] = java.lang.Double.longBitsToDouble((hi shl 32) or lo)
                    }
                    3 -> { // FSTP m64
                        val bits = java.lang.Double.doubleToRawLongBits(cpu.fpuStack[cpu.fpuTop])
                        cpu.mem.write32(ea, bits.toInt())
                        cpu.mem.write32(ea + 4, (bits ushr 32).toInt())
                        cpu.fpuTop = (cpu.fpuTop + 1) and 7
                    }
                    7 -> cpu.mem.write16(ea, cpu.fpuStatusWord)
                }
            }
        } else {
            val rawRm = (m and 7L).toInt()
            if (op == 0xDB && reg == 4 && rawRm == 3) {
                // FNINIT
                cpu.fpuStack.fill(0.0)
                cpu.fpuTop = 0
                cpu.fpuControlWord = 0x037F
                cpu.fpuStatusWord = 0
            } else if (op == 0xDF && reg == 4 && rawRm == 0) {
                // FNSTSW AX
                cpu.setReg16(X86Cpu32.EAX, cpu.fpuStatusWord)
            }
        }
        return StepOutcome.OK
    }
}
