package com.example.pcvm.asm

data class AssembleResult(
    val ok: Boolean,
    val bytes: ByteArray,
    val origin: Int,
    val errors: List<String>,
    val labels: Map<String, Int>
)

/**
 * Real 2-pass 16-bit x86 Assembler supporting NASM/MASM-style syntax for .COM binaries.
 * Produces genuine x86 machine code executed directly by X86Cpu.
 */
class X86Assembler {

    private sealed class Operand {
        data class Reg8(val idx: Int) : Operand()
        data class Reg16(val idx: Int) : Operand()
        data class Seg(val idx: Int) : Operand()
        data class Mem(
            val segPrefix: Int, // -1 none, 0..3 ES/CS/SS/DS
            val sizeHint: Int,  // 0 unknown, 1 byte, 2 word
            val baseReg: Int,   // -1, 3=BX, 5=BP
            val indexReg: Int,  // -1, 6=SI, 7=DI
            val dispExpr: String?
        ) : Operand()
        data class Imm(val expr: String) : Operand()
    }

    private val reg8Names = mapOf(
        "AL" to 0, "CL" to 1, "DL" to 2, "BL" to 3,
        "AH" to 4, "CH" to 5, "DH" to 6, "BH" to 7
    )

    private val reg16Names = mapOf(
        "AX" to 0, "CX" to 1, "DX" to 2, "BX" to 3,
        "SP" to 4, "BP" to 5, "SI" to 6, "DI" to 7
    )

    private val segNames = mapOf(
        "ES" to 0, "CS" to 1, "SS" to 2, "DS" to 3
    )

    private val aluOps = mapOf(
        "ADD" to 0, "OR" to 1, "ADC" to 2, "SBB" to 3,
        "AND" to 4, "SUB" to 5, "XOR" to 6, "CMP" to 7
    )

    private val jccCodes = mapOf(
        "JO" to 0x70, "JNO" to 0x71,
        "JB" to 0x72, "JC" to 0x72, "JNAE" to 0x72,
        "JAE" to 0x73, "JNC" to 0x73, "JNB" to 0x73,
        "JE" to 0x74, "JZ" to 0x74,
        "JNE" to 0x75, "JNZ" to 0x75,
        "JBE" to 0x76, "JNA" to 0x76,
        "JA" to 0x77, "JNBE" to 0x77,
        "JS" to 0x78, "JNS" to 0x79,
        "JP" to 0x7A, "JPE" to 0x7A,
        "JNP" to 0x7B, "JPO" to 0x7B,
        "JL" to 0x7C, "JNGE" to 0x7C,
        "JGE" to 0x7D, "JNL" to 0x7D,
        "JLE" to 0x7E, "JNG" to 0x7E,
        "JG" to 0x7F, "JNLE" to 0x7F
    )

    private val shiftOps = mapOf(
        "ROL" to 0, "ROR" to 1, "RCL" to 2, "RCR" to 3,
        "SHL" to 4, "SAL" to 4, "SHR" to 5, "SAR" to 7
    )

    private val singleByteOps = mapOf(
        "NOP" to 0x90, "HLT" to 0xF4, "RET" to 0xC3, "RETF" to 0xCB,
        "IRET" to 0xCF, "CBW" to 0x98, "CWD" to 0x99, "XLAT" to 0xD7,
        "PUSHA" to 0x60, "POPA" to 0x61, "PUSHF" to 0x9C, "POPF" to 0x9D,
        "LAHF" to 0x9F, "SAHF" to 0x9E,
        "CLC" to 0xF8, "STC" to 0xF9, "CLI" to 0xFA, "STI" to 0xFB,
        "CLD" to 0xFC, "STD" to 0xFD, "CMC" to 0xF5,
        "MOVSB" to 0xA4, "MOVSW" to 0xA5, "CMPSB" to 0xA6, "CMPSW" to 0xA7,
        "STOSB" to 0xAA, "STOSW" to 0xAB, "LODSB" to 0xAC, "LODSW" to 0xAD,
        "SCASB" to 0xAE, "SCASW" to 0xAF,
        "AAA" to 0x37, "AAS" to 0x3F, "DAA" to 0x27, "DAS" to 0x2F
    )

    fun assemble(source: String): AssembleResult {
        val lines = source.lines()
        val symbols = mutableMapOf<String, Int>()
        val errors = mutableListOf<String>()
        var origin = 0x0100

        // Pass 1: Collect symbols, constants, and compute deterministic byte offsets
        var pc = origin
        for ((idx, rawLine) in lines.withIndex()) {
            val lineNum = idx + 1
            val stripped = stripComment(rawLine).trim()
            if (stripped.isEmpty()) continue

            var work = stripped
            // Check EQU first: NAME EQU EXPR
            val equMatch = Regex("^([A-Za-z_.$?][A-Za-z0-9_.$?]*)\\s+EQU\\s+(.+)$", RegexOption.IGNORE_CASE)
                .matchEntire(work)
            if (equMatch != null) {
                val name = equMatch.groupValues[1].uppercase()
                val expr = equMatch.groupValues[2].trim()
                val v = evalExpr(expr, symbols, pc)
                if (v == null) {
                    errors.add("Line $lineNum: Cannot evaluate EQU '$expr'")
                } else {
                    symbols[name] = v
                }
                continue
            }

            // Extract label(s) ending with ':'
            while (true) {
                val colonIdx = findLabelColon(work)
                if (colonIdx < 0) break
                val label = work.substring(0, colonIdx).trim().uppercase()
                if (label.isNotEmpty()) {
                    symbols[label] = pc
                }
                work = work.substring(colonIdx + 1).trim()
            }
            if (work.isEmpty()) continue

            // Check ORG
            val firstTok = work.split(Regex("\\s+"), limit = 2)
            val mnem = firstTok[0].uppercase()
            val rest = if (firstTok.size > 1) firstTok[1].trim() else ""

            if (mnem == "ORG") {
                val v = evalExpr(rest, symbols, pc)
                if (v == null) {
                    errors.add("Line $lineNum: Invalid ORG '$rest'")
                } else {
                    origin = v and 0xFFFF
                    pc = origin
                }
                continue
            }

            // Label without colon before DB/DW/RESB? e.g. "msg db 'hi'"
            val parts = work.split(Regex("\\s+"), limit = 3)
            if (parts.size >= 2 && parts[1].uppercase() in setOf("DB", "DW", "RESB", "EQU")) {
                val lbl = parts[0].uppercase()
                if (parts[1].uppercase() == "EQU") {
                    val v = evalExpr(if (parts.size > 2) parts[2] else "", symbols, pc)
                    if (v != null) symbols[lbl] = v
                    continue
                } else {
                    symbols[lbl] = pc
                    work = work.substring(parts[0].length).trim()
                }
            }

            val bytes = encodeLine(work, pc, symbols, pass2 = false, lineNum = lineNum, errors = errors)
            pc = (pc + bytes.size) and 0xFFFFF
        }

        if (errors.isNotEmpty()) {
            return AssembleResult(false, ByteArray(0), origin, errors, symbols)
        }

        // Pass 2: Emit actual machine code
        val output = ArrayList<Byte>(maxOf(256, pc - origin))
        pc = origin
        for ((idx, rawLine) in lines.withIndex()) {
            val lineNum = idx + 1
            var work = stripComment(rawLine).trim()
            if (work.isEmpty()) continue

            if (Regex("^([A-Za-z_.$?][A-Za-z0-9_.$?]*)\\s+EQU\\s+(.+)$", RegexOption.IGNORE_CASE).matches(work)) {
                continue
            }
            while (true) {
                val colonIdx = findLabelColon(work)
                if (colonIdx < 0) break
                work = work.substring(colonIdx + 1).trim()
            }
            if (work.isEmpty()) continue

            val firstTok = work.split(Regex("\\s+"), limit = 2)
            val mnem = firstTok[0].uppercase()
            if (mnem == "ORG") {
                val v = evalExpr(if (firstTok.size > 1) firstTok[1] else "0x100", symbols, pc) ?: origin
                pc = v and 0xFFFF
                continue
            }

            val parts = work.split(Regex("\\s+"), limit = 3)
            if (parts.size >= 2 && parts[1].uppercase() in setOf("DB", "DW", "RESB", "EQU")) {
                if (parts[1].uppercase() == "EQU") continue
                work = work.substring(parts[0].length).trim()
            }

            val bytes = encodeLine(work, pc, symbols, pass2 = true, lineNum = lineNum, errors = errors)
            for (b in bytes) output.add(b)
            pc = (pc + bytes.size) and 0xFFFFF
        }

        return AssembleResult(
            ok = errors.isEmpty(),
            bytes = output.toByteArray(),
            origin = origin,
            errors = errors,
            labels = symbols.toMap()
        )
    }

    private fun stripComment(line: String): String {
        var inQuotes = false
        var quoteChar = '\''
        for (i in line.indices) {
            val c = line[i]
            if (inQuotes) {
                if (c == quoteChar) inQuotes = false
            } else {
                if (c == '\'' || c == '"') {
                    inQuotes = true
                    quoteChar = c
                } else if (c == ';') {
                    return line.substring(0, i)
                }
            }
        }
        return line
    }

    private fun findLabelColon(s: String): Int {
        var inQuotes = false
        var q = '\''
        for (i in s.indices) {
            val c = s[i]
            if (inQuotes) {
                if (c == q) inQuotes = false
            } else {
                if (c == '\'' || c == '"') {
                    inQuotes = true; q = c
                } else if (c == '[') {
                    return -1 // Segment override like ES:[BX]
                } else if (c == ':') {
                    val prefix = s.substring(0, i).trim()
                    if (prefix.uppercase() in segNames) return -1
                    if (prefix.contains(' ') || prefix.contains('\t')) return -1
                    return i
                }
            }
        }
        return -1
    }

    private fun encodeLine(
        line: String,
        pc: Int,
        symbols: Map<String, Int>,
        pass2: Boolean,
        lineNum: Int,
        errors: MutableList<String>
    ): ByteArray {
        val out = ArrayList<Byte>()

        fun emit(vararg bytes: Int) {
            for (b in bytes) out.add((b and 0xFF).toByte())
        }

        fun emit16(v: Int) {
            emit(v and 0xFF, (v ushr 8) and 0xFF)
        }

        fun err(msg: String) {
            if (pass2 || msg.startsWith("Syntax")) {
                errors.add("Line $lineNum: $msg")
            }
        }

        val tok = line.split(Regex("\\s+"), limit = 2)
        var mnem = tok[0].uppercase()
        var rest = if (tok.size > 1) tok[1].trim() else ""

        // Handle REP / REPE / REPNE prefix before string op
        if (mnem in setOf("REP", "REPE", "REPZ", "REPNE", "REPNZ")) {
            emit(if (mnem == "REPNE" || mnem == "REPNZ") 0xF2 else 0xF3)
            if (rest.isEmpty()) return out.toByteArray()
            val t2 = rest.split(Regex("\\s+"), limit = 2)
            mnem = t2[0].uppercase()
            rest = if (t2.size > 1) t2[1].trim() else ""
        }

        // Directives: DB, DW, RESB, TIMES
        when (mnem) {
            "DB" -> {
                for (item in splitArgs(rest)) {
                    val t = item.trim()
                    if ((t.startsWith("'") && t.endsWith("'")) || (t.startsWith("\"") && t.endsWith("\""))) {
                        val inner = t.substring(1, t.length - 1)
                        for (ch in inner) emit(ch.code)
                    } else {
                        val v = evalExpr(t, symbols, pc)
                        if (v == null) {
                            if (pass2) err("Undefined expression '$t'")
                            emit(0)
                        } else {
                            emit(v)
                        }
                    }
                }
                return out.toByteArray()
            }
            "DW" -> {
                for (item in splitArgs(rest)) {
                    val v = evalExpr(item.trim(), symbols, pc)
                    if (v == null) {
                        if (pass2) err("Undefined expression '${item.trim()}'")
                        emit16(0)
                    } else {
                        emit16(v)
                    }
                }
                return out.toByteArray()
            }
            "RESB" -> {
                val count = evalExpr(rest, symbols, pc) ?: 0
                repeat(count.coerceIn(0, 65535)) { emit(0) }
                return out.toByteArray()
            }
            "TIMES" -> {
                val tParts = rest.split(Regex("\\s+"), limit = 2)
                val count = evalExpr(tParts[0], symbols, pc) ?: 0
                val inner = if (tParts.size > 1) tParts[1] else ""
                val single = encodeLine(inner, pc, symbols, pass2, lineNum, errors)
                repeat(count.coerceIn(0, 65535)) {
                    for (b in single) out.add(b)
                }
                return out.toByteArray()
            }
        }

        singleByteOps[mnem]?.let {
            emit(it)
            return out.toByteArray()
        }

        val args = if (rest.isEmpty()) emptyList() else splitArgs(rest)

        fun eval(expr: String): Int {
            val v = evalExpr(expr, symbols, pc)
            if (v == null && pass2) err("Undefined symbol in '$expr'")
            return v ?: 0
        }

        fun emitModRM(regField: Int, op: Operand) {
            when (op) {
                is Operand.Reg8 -> emit((3 shl 6) or ((regField and 7) shl 3) or op.idx)
                is Operand.Reg16 -> emit((3 shl 6) or ((regField and 7) shl 3) or op.idx)
                is Operand.Mem -> {
                    val b = op.baseReg
                    val x = op.indexReg
                    val rm = when {
                        b == 3 && x == 6 -> 0 // BX+SI
                        b == 3 && x == 7 -> 1 // BX+DI
                        b == 5 && x == 6 -> 2 // BP+SI
                        b == 5 && x == 7 -> 3 // BP+DI
                        b == -1 && x == 6 -> 4 // SI
                        b == -1 && x == 7 -> 5 // DI
                        b == 5 && x == -1 -> 6 // BP
                        b == 3 && x == -1 -> 7 // BX
                        b == -1 && x == -1 -> 6 // [disp16]
                        else -> { err("Unsupported addressing mode"); 6 }
                    }
                    if (b == -1 && x == -1) {
                        emit((0 shl 6) or ((regField and 7) shl 3) or 6)
                        emit16(eval(op.dispExpr ?: "0"))
                    } else if (op.dispExpr == null && rm != 6) {
                        emit((0 shl 6) or ((regField and 7) shl 3) or rm)
                    } else {
                        // Deterministic disp16 for [BP] or [reg+disp] so pass1/pass2 sizes always match
                        emit((2 shl 6) or ((regField and 7) shl 3) or rm)
                        emit16(if (op.dispExpr != null) eval(op.dispExpr) else 0)
                    }
                }
                else -> err("Expected register or memory operand")
            }
        }

        fun maybeEmitSegPrefix(op: Operand) {
            if (op is Operand.Mem && op.segPrefix >= 0) {
                emit(when (op.segPrefix) {
                    0 -> 0x26; 1 -> 0x2E; 2 -> 0x36; else -> 0x3E
                })
            }
        }

        // Branch instructions
        jccCodes[mnem]?.let { code ->
            val target = eval(args.getOrElse(0) { "0" })
            val disp = target - (pc + 2)
            if (pass2 && (disp < -128 || disp > 127)) {
                err("Jump target out of short range ($disp) for $mnem")
            }
            emit(code, disp)
            return out.toByteArray()
        }

        when (mnem) {
            "LOOP" -> {
                val disp = eval(args.getOrElse(0) { "0" }) - (pc + 2)
                if (pass2 && (disp < -128 || disp > 127)) err("LOOP target out of range ($disp)")
                emit(0xE2, disp)
            }
            "LOOPE", "LOOPZ" -> {
                val disp = eval(args.getOrElse(0) { "0" }) - (pc + 2)
                emit(0xE1, disp)
            }
            "LOOPNE", "LOOPNZ" -> {
                val disp = eval(args.getOrElse(0) { "0" }) - (pc + 2)
                emit(0xE0, disp)
            }
            "JCXZ" -> {
                val disp = eval(args.getOrElse(0) { "0" }) - (pc + 2)
                emit(0xE3, disp)
            }
            "JMP" -> {
                val raw = rest.trim()
                if (raw.uppercase().startsWith("SHORT ")) {
                    val target = eval(raw.substring(6).trim())
                    val disp = target - (pc + 2)
                    if (pass2 && (disp < -128 || disp > 127)) err("SHORT jump out of range ($disp)")
                    emit(0xEB, disp)
                } else {
                    val op = parseOperand(raw)
                    if (op is Operand.Imm) {
                        val target = eval(op.expr)
                        emit(0xE9)
                        emit16(target - (pc + 3))
                    } else {
                        maybeEmitSegPrefix(op)
                        emit(0xFF)
                        emitModRM(4, op)
                    }
                }
            }
            "CALL" -> {
                val op = parseOperand(rest)
                if (op is Operand.Imm) {
                    val target = eval(op.expr)
                    emit(0xE8)
                    emit16(target - (pc + 3))
                } else {
                    maybeEmitSegPrefix(op)
                    emit(0xFF)
                    emitModRM(2, op)
                }
            }
            "INT" -> {
                emit(0xCD, eval(args.getOrElse(0) { "0" }))
            }
            "PUSH" -> {
                val op = parseOperand(args.getOrElse(0) { "" })
                when (op) {
                    is Operand.Reg16 -> emit(0x50 + op.idx)
                    is Operand.Seg -> emit(when (op.idx) { 0 -> 0x06; 1 -> 0x0E; 2 -> 0x16; else -> 0x1E })
                    is Operand.Imm -> { emit(0x68); emit16(eval(op.expr)) }
                    is Operand.Mem -> { maybeEmitSegPrefix(op); emit(0xFF); emitModRM(6, op) }
                    else -> err("Invalid PUSH operand")
                }
            }
            "POP" -> {
                val op = parseOperand(args.getOrElse(0) { "" })
                when (op) {
                    is Operand.Reg16 -> emit(0x58 + op.idx)
                    is Operand.Seg -> emit(when (op.idx) { 0 -> 0x07; 2 -> 0x17; 3 -> 0x1F; else -> 0x1F })
                    is Operand.Mem -> { maybeEmitSegPrefix(op); emit(0x8F); emitModRM(0, op) }
                    else -> err("Invalid POP operand")
                }
            }
            "INC", "DEC" -> {
                val isDec = mnem == "DEC"
                val op = parseOperand(args.getOrElse(0) { "" })
                when (op) {
                    is Operand.Reg16 -> emit((if (isDec) 0x48 else 0x40) + op.idx)
                    is Operand.Reg8 -> { emit(0xFE); emitModRM(if (isDec) 1 else 0, op) }
                    is Operand.Mem -> {
                        maybeEmitSegPrefix(op)
                        emit(if (op.sizeHint == 1) 0xFE else 0xFF)
                        emitModRM(if (isDec) 1 else 0, op)
                    }
                    else -> err("Invalid $mnem operand")
                }
            }
            "NOT", "NEG", "MUL", "IMUL", "DIV", "IDIV" -> {
                val sub = when (mnem) { "NOT" -> 2; "NEG" -> 3; "MUL" -> 4; "IMUL" -> 5; "DIV" -> 6; else -> 7 }
                val op = parseOperand(args.getOrElse(0) { "" })
                when (op) {
                    is Operand.Reg8 -> { emit(0xF6); emitModRM(sub, op) }
                    is Operand.Reg16 -> { emit(0xF7); emitModRM(sub, op) }
                    is Operand.Mem -> {
                        maybeEmitSegPrefix(op)
                        emit(if (op.sizeHint == 1) 0xF6 else 0xF7)
                        emitModRM(sub, op)
                    }
                    else -> err("Invalid $mnem operand")
                }
            }
            "IN" -> {
                val dst = parseOperand(args.getOrElse(0) { "" })
                val src = parseOperand(args.getOrElse(1) { "" })
                val is16 = dst is Operand.Reg16
                if (src is Operand.Reg16 && src.idx == 2) { // DX
                    emit(if (is16) 0xED else 0xEC)
                } else if (src is Operand.Imm) {
                    emit(if (is16) 0xE5 else 0xE4, eval(src.expr))
                } else err("Invalid IN operands")
            }
            "OUT" -> {
                val dst = parseOperand(args.getOrElse(0) { "" })
                val src = parseOperand(args.getOrElse(1) { "" })
                val is16 = src is Operand.Reg16
                if (dst is Operand.Reg16 && dst.idx == 2) { // DX
                    emit(if (is16) 0xEF else 0xEE)
                } else if (dst is Operand.Imm) {
                    emit(if (is16) 0xE7 else 0xE6, eval(dst.expr))
                } else err("Invalid OUT operands")
            }
            "LEA" -> {
                val dst = parseOperand(args.getOrElse(0) { "" })
                val src = parseOperand(args.getOrElse(1) { "" })
                if (dst is Operand.Reg16 && src is Operand.Mem) {
                    emit(0x8D)
                    emitModRM(dst.idx, src)
                } else err("Invalid LEA operands")
            }
            "XCHG" -> {
                val dst = parseOperand(args.getOrElse(0) { "" })
                val src = parseOperand(args.getOrElse(1) { "" })
                if (dst is Operand.Reg16 && src is Operand.Reg16) {
                    emit(0x87); emitModRM(src.idx, dst)
                } else if (dst is Operand.Reg8 && src is Operand.Reg8) {
                    emit(0x86); emitModRM(src.idx, dst)
                } else err("Invalid XCHG operands")
            }
            "TEST" -> {
                val dst = parseOperand(args.getOrElse(0) { "" })
                val src = parseOperand(args.getOrElse(1) { "" })
                when {
                    dst is Operand.Reg8 && src is Operand.Reg8 -> { emit(0x84); emitModRM(src.idx, dst) }
                    dst is Operand.Reg16 && src is Operand.Reg16 -> { emit(0x85); emitModRM(src.idx, dst) }
                    dst is Operand.Reg8 && src is Operand.Imm -> { emit(0xF6); emitModRM(0, dst); emit(eval(src.expr)) }
                    dst is Operand.Reg16 && src is Operand.Imm -> { emit(0xF7); emitModRM(0, dst); emit16(eval(src.expr)) }
                    dst is Operand.Mem && src is Operand.Imm -> {
                        maybeEmitSegPrefix(dst)
                        if (dst.sizeHint == 1) { emit(0xF6); emitModRM(0, dst); emit(eval(src.expr)) }
                        else { emit(0xF7); emitModRM(0, dst); emit16(eval(src.expr)) }
                    }
                    else -> err("Invalid TEST operands")
                }
            }
            "MOV" -> {
                val dst = parseOperand(args.getOrElse(0) { "" })
                val src = parseOperand(args.getOrElse(1) { "" })
                when {
                    dst is Operand.Reg8 && src is Operand.Imm -> { emit(0xB0 + dst.idx, eval(src.expr)) }
                    dst is Operand.Reg16 && src is Operand.Imm -> { emit(0xB8 + dst.idx); emit16(eval(src.expr)) }
                    dst is Operand.Seg && (src is Operand.Reg16 || src is Operand.Mem) -> {
                        maybeEmitSegPrefix(src); emit(0x8E); emitModRM(dst.idx, src)
                    }
                    (dst is Operand.Reg16 || dst is Operand.Mem) && src is Operand.Seg -> {
                        maybeEmitSegPrefix(dst); emit(0x8C); emitModRM(src.idx, dst)
                    }
                    dst is Operand.Reg8 && (src is Operand.Reg8 || src is Operand.Mem) -> {
                        maybeEmitSegPrefix(src); emit(0x8A); emitModRM(dst.idx, src)
                    }
                    (dst is Operand.Reg8 || dst is Operand.Mem) && src is Operand.Reg8 -> {
                        maybeEmitSegPrefix(dst); emit(0x88); emitModRM(src.idx, dst)
                    }
                    dst is Operand.Reg16 && (src is Operand.Reg16 || src is Operand.Mem) -> {
                        maybeEmitSegPrefix(src); emit(0x8B); emitModRM(dst.idx, src)
                    }
                    (dst is Operand.Reg16 || dst is Operand.Mem) && src is Operand.Reg16 -> {
                        maybeEmitSegPrefix(dst); emit(0x89); emitModRM(src.idx, dst)
                    }
                    dst is Operand.Mem && src is Operand.Imm -> {
                        maybeEmitSegPrefix(dst)
                        if (dst.sizeHint == 1) { emit(0xC6); emitModRM(0, dst); emit(eval(src.expr)) }
                        else { emit(0xC7); emitModRM(0, dst); emit16(eval(src.expr)) }
                    }
                    else -> err("Unsupported MOV operands: $rest")
                }
            }
            in aluOps -> {
                val aluIdx = aluOps[mnem]!!
                val dst = parseOperand(args.getOrElse(0) { "" })
                val src = parseOperand(args.getOrElse(1) { "" })
                when {
                    dst is Operand.Reg8 && (src is Operand.Reg8 || src is Operand.Mem) -> {
                        maybeEmitSegPrefix(src); emit(aluIdx * 8 + 2); emitModRM(dst.idx, src)
                    }
                    (dst is Operand.Reg8 || dst is Operand.Mem) && src is Operand.Reg8 -> {
                        maybeEmitSegPrefix(dst); emit(aluIdx * 8); emitModRM(src.idx, dst)
                    }
                    dst is Operand.Reg16 && (src is Operand.Reg16 || src is Operand.Mem) -> {
                        maybeEmitSegPrefix(src); emit(aluIdx * 8 + 3); emitModRM(dst.idx, src)
                    }
                    (dst is Operand.Reg16 || dst is Operand.Mem) && src is Operand.Reg16 -> {
                        maybeEmitSegPrefix(dst); emit(aluIdx * 8 + 1); emitModRM(src.idx, dst)
                    }
                    dst is Operand.Reg8 && src is Operand.Imm -> {
                        emit(0x80); emitModRM(aluIdx, dst); emit(eval(src.expr))
                    }
                    dst is Operand.Reg16 && src is Operand.Imm -> {
                        emit(0x81); emitModRM(aluIdx, dst); emit16(eval(src.expr))
                    }
                    dst is Operand.Mem && src is Operand.Imm -> {
                        maybeEmitSegPrefix(dst)
                        if (dst.sizeHint == 1) { emit(0x80); emitModRM(aluIdx, dst); emit(eval(src.expr)) }
                        else { emit(0x81); emitModRM(aluIdx, dst); emit16(eval(src.expr)) }
                    }
                    else -> err("Unsupported $mnem operands: $rest")
                }
            }
            in shiftOps -> {
                val shIdx = shiftOps[mnem]!!
                val dst = parseOperand(args.getOrElse(0) { "" })
                val cnt = if (args.size > 1) parseOperand(args[1]) else Operand.Imm("1")
                val is8 = dst is Operand.Reg8 || (dst is Operand.Mem && dst.sizeHint == 1)
                maybeEmitSegPrefix(dst)
                when {
                    cnt is Operand.Reg8 && cnt.idx == 1 -> { // CL
                        emit(if (is8) 0xD2 else 0xD3)
                        emitModRM(shIdx, dst)
                    }
                    cnt is Operand.Imm -> {
                        val v = eval(cnt.expr)
                        if (v == 1) {
                            emit(if (is8) 0xD0 else 0xD1)
                            emitModRM(shIdx, dst)
                        } else {
                            emit(if (is8) 0xC0 else 0xC1)
                            emitModRM(shIdx, dst)
                            emit(v)
                        }
                    }
                    else -> err("Shift count must be CL or immediate")
                }
            }
            else -> err("Unknown instruction '$mnem'")
        }

        return out.toByteArray()
    }

    private fun parseOperand(rawInput: String): Operand {
        var s = rawInput.trim()
        var sizeHint = 0
        val upperStart = s.uppercase()
        when {
            upperStart.startsWith("BYTE PTR ") -> { sizeHint = 1; s = s.substring(9).trim() }
            upperStart.startsWith("WORD PTR ") -> { sizeHint = 2; s = s.substring(9).trim() }
            upperStart.startsWith("BYTE ") -> { sizeHint = 1; s = s.substring(5).trim() }
            upperStart.startsWith("WORD ") -> { sizeHint = 2; s = s.substring(5).trim() }
        }

        val u = s.uppercase()
        reg8Names[u]?.let { return Operand.Reg8(it) }
        reg16Names[u]?.let { return Operand.Reg16(it) }
        segNames[u]?.let { return Operand.Seg(it) }

        // Check memory operand [ ... ] with optional seg prefix ES:[...]
        var segPrefix = -1
        var inner = s
        val colonIdx = s.indexOf(':')
        if (colonIdx > 0 && colonIdx <= 3) {
            val maybeSeg = s.substring(0, colonIdx).trim().uppercase()
            segNames[maybeSeg]?.let {
                segPrefix = it
                inner = s.substring(colonIdx + 1).trim()
            }
        }
        if (inner.startsWith("[") && inner.endsWith("]")) {
            val body = inner.substring(1, inner.length - 1).trim()
            var baseReg = -1
            var indexReg = -1
            val dispParts = ArrayList<String>()

            // Tokenize additive terms inside [...]
            val normalized = body.replace("-", "+-")
            for (termRaw in normalized.split('+')) {
                val term = termRaw.trim()
                if (term.isEmpty()) continue
                when (term.uppercase()) {
                    "BX" -> baseReg = 3
                    "BP" -> baseReg = 5
                    "SI" -> indexReg = 6
                    "DI" -> indexReg = 7
                    else -> dispParts.add(term)
                }
            }
            val dispExpr = if (dispParts.isEmpty()) null else dispParts.joinToString("+")
            return Operand.Mem(segPrefix, sizeHint, baseReg, indexReg, dispExpr)
        }

        return Operand.Imm(s)
    }

    private fun splitArgs(s: String): List<String> {
        val result = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var q = '\''
        for (c in s) {
            if (inQuotes) {
                cur.append(c)
                if (c == q) inQuotes = false
            } else {
                when (c) {
                    '\'', '"' -> { inQuotes = true; q = c; cur.append(c) }
                    ',' -> { result.add(cur.toString().trim()); cur.clear() }
                    else -> cur.append(c)
                }
            }
        }
        if (cur.isNotEmpty()) result.add(cur.toString().trim())
        return result
    }

    private fun evalExpr(exprRaw: String, symbols: Map<String, Int>, pc: Int): Int? {
        val expr = exprRaw.trim()
        if (expr.isEmpty()) return null
        // Simple additive/subtractive expression evaluator supporting +, -, *, /, labels, $, hex/dec/bin/char
        val tokens = mutableListOf<String>()
        val cur = StringBuilder()
        var inChar = false
        var i = 0
        while (i < expr.length) {
            val c = expr[i]
            if (inChar) {
                cur.append(c)
                if (c == '\'') inChar = false
            } else if (c == '\'') {
                inChar = true
                cur.append(c)
            } else if (c == '+' || c == '-' || c == '*' || c == '/') {
                if (cur.isNotEmpty()) {
                    tokens.add(cur.toString().trim())
                    cur.clear()
                }
                tokens.add(c.toString())
            } else if (!c.isWhitespace()) {
                cur.append(c)
            }
            i++
        }
        if (cur.isNotEmpty()) tokens.add(cur.toString().trim())
        if (tokens.isEmpty()) return null

        var idx = 0
        fun parseAtom(): Int? {
            if (idx >= tokens.size) return null
            var sign = 1
            if (tokens[idx] == "-") { sign = -1; idx++ }
            else if (tokens[idx] == "+") { idx++ }
            if (idx >= tokens.size) return null
            val v = parseNumberOrSymbol(tokens[idx++], symbols, pc) ?: return null
            return sign * v
        }

        fun parseTerm(): Int? {
            var acc = parseAtom() ?: return null
            while (idx < tokens.size && (tokens[idx] == "*" || tokens[idx] == "/")) {
                val op = tokens[idx++]
                val rhs = parseAtom() ?: return null
                acc = if (op == "*") acc * rhs else if (rhs != 0) acc / rhs else 0
            }
            return acc
        }

        var total = parseTerm() ?: return null
        while (idx < tokens.size && (tokens[idx] == "+" || tokens[idx] == "-")) {
            val op = tokens[idx++]
            val rhs = parseTerm() ?: return null
            total = if (op == "+") total + rhs else total - rhs
        }
        return total
    }

    private fun parseNumberOrSymbol(tok: String, symbols: Map<String, Int>, pc: Int): Int? {
        val t = tok.trim()
        if (t == "$") return pc
        if (t.startsWith("'") && t.endsWith("'") && t.length == 3) {
            return t[1].code
        }
        val u = t.uppercase()
        symbols[u]?.let { return it }
        if (u.startsWith("0X")) return u.substring(2).toIntOrNull(16)
        if (u.endsWith("H") && u.length > 1 && u[0].isDigit()) {
            return u.dropLast(1).toIntOrNull(16)
        }
        if (u.endsWith("B") && u.length > 1 && u.all { it == '0' || it == '1' || it == 'B' }) {
            return u.dropLast(1).toIntOrNull(2)
        }
        return u.toIntOrNull(10)
    }
}
