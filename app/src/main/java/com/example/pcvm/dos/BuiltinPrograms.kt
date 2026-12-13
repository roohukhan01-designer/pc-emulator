package com.example.pcvm.dos

import com.example.pcvm.asm.X86Assembler

data class BuiltinAppSpec(
    val baseName: String,
    val title: String,
    val category: String,
    val description: String,
    val controlsHint: String,
    val asmSource: String
)

/**
 * Genuine x86 assembly applications, graphics demos, and arcade games.
 * Each program is compiled into real 8086 machine code (.COM) via X86Assembler
 * and executed instruction-by-instruction on the emulated x86 CPU.
 */
object BuiltinPrograms {

    val specs: List<BuiltinAppSpec> = listOf(
        BuiltinAppSpec(
            baseName = "HELLO",
            title = "Hello x86",
            category = "Utility",
            description = "Minimal DOS .COM binary printing via INT 21h and waiting for keypress.",
            controlsHint = "Press any key to return to DOS",
            asmSource = """
                ORG 100h
                MOV DX, msg
                MOV AH, 09h
                INT 21h
                MOV AH, 00h
                INT 16h
                INT 20h
                msg DB 'Hello from Real x86 Machine Code!', 13, 10
                    DB 'Executed on PocketPC 8086 VM via INT 21h.', 13, 10
                    DB 'Press any key to exit...', 13, 10, '$'
            """.trimIndent()
        ),
        BuiltinAppSpec(
            baseName = "SYSINFO",
            title = "PC SysInfo",
            category = "System",
            description = "Queries DOS kernel version (INT 21h/30h), BIOS memory (0413h), and RTC.",
            controlsHint = "Press any key to exit",
            asmSource = """
                ORG 100h
                MOV AX, 0003h
                INT 10h

                MOV DX, hdr
                MOV AH, 09h
                INT 21h

                MOV AH, 30h
                INT 21h
                PUSH AX
                MOV DX, dos_lbl
                MOV AH, 09h
                INT 21h
                POP AX
                ADD AL, '0'
                MOV DL, AL
                MOV AH, 02h
                INT 21h
                MOV DL, '.'
                INT 21h
                MOV DL, '0'
                INT 21h

                MOV DX, mem_lbl
                MOV AH, 09h
                INT 21h
                XOR AX, AX
                MOV ES, AX
                MOV AX, ES:[0413h]
                CALL print_dec

                MOV DX, kb_lbl
                MOV AH, 09h
                INT 21h

                MOV DX, time_lbl
                MOV AH, 09h
                INT 21h
                MOV AH, 2Ch
                INT 21h
                XOR AX, AX
                MOV AL, CH
                CALL print_two
                MOV DL, ':'
                MOV AH, 02h
                INT 21h
                XOR AX, AX
                MOV AL, CL
                CALL print_two
                MOV DL, ':'
                MOV AH, 02h
                INT 21h
                XOR AX, AX
                MOV AL, DH
                CALL print_two

                MOV DX, done_msg
                MOV AH, 09h
                INT 21h
                MOV AH, 00h
                INT 16h
                INT 20h

            print_two:
                PUSH BX
                MOV BL, 10
                DIV BL
                PUSH AX
                ADD AL, '0'
                MOV DL, AL
                MOV AH, 02h
                INT 21h
                POP AX
                MOV AL, AH
                ADD AL, '0'
                MOV DL, AL
                MOV AH, 02h
                INT 21h
                POP BX
                RET

            print_dec:
                PUSH BX
                PUSH CX
                PUSH DX
                MOV BX, 10
                XOR CX, CX
            pd_loop:
                XOR DX, DX
                DIV BX
                PUSH DX
                INC CX
                CMP AX, 0
                JNE pd_loop
            pd_out:
                POP DX
                ADD DL, '0'
                MOV AH, 02h
                INT 21h
                LOOP pd_out
                POP DX
                POP CX
                POP BX
                RET

            hdr      DB '========================================', 13, 10
                     DB '   PocketPC 8086 System Diagnostics     ', 13, 10
                     DB '========================================', 13, 10, '$'
            dos_lbl  DB '  DOS Kernel Version : $'
            mem_lbl  DB 13, 10, '  Conventional RAM   : $'
            kb_lbl   DB ' KB (640K Base)$'
            time_lbl DB 13, 10, '  System RTC Time    : $'
            done_msg DB 13, 10, 13, 10, 'Press any key to return to shell...', 13, 10, '$'
            """.trimIndent()
        ),
        BuiltinAppSpec(
            baseName = "PLASMA",
            title = "VGA Plasma",
            category = "Demo",
            description = "VGA Mode 13h (320x200x256) real-time cyber-wave shader with custom DAC palette.",
            controlsHint = "Press any key or ESC to stop demo",
            asmSource = """
                ORG 100h
                MOV AX, 0013h
                INT 10h

                ; Program smooth 256-color cyan/emerald/indigo VGA DAC palette
                MOV DX, 03C8h
                XOR AL, AL
                OUT DX, AL
                INC DX
                XOR CX, CX
            pal_loop:
                MOV AL, CL
                SHR AL, 2
                OUT DX, AL       ; Red
                MOV AL, CL
                AND AL, 3Fh
                OUT DX, AL       ; Green
                MOV AL, 63
                SUB AL, CL
                AND AL, 3Fh
                OUT DX, AL       ; Blue
                INC CX
                CMP CX, 256
                JNE pal_loop

                MOV AX, 0A000h
                MOV ES, AX
                XOR BX, BX       ; Frame counter

            frame_loop:
                XOR DI, DI
                XOR DX, DX       ; Y = 0..199
            y_loop:
                XOR CX, CX       ; X = 0..319
            x_loop:
                MOV AX, CX
                ADD AX, BX
                XOR AX, DX
                ADD AX, DX
                ADD AX, BX
                AND AL, 0FFh
                STOSB
                INC CX
                CMP CX, 320
                JNE x_loop
                INC DX
                CMP DX, 200
                JNE y_loop

                ADD BX, 2
                MOV AH, 01h
                INT 16h
                JZ frame_loop

                MOV AH, 00h
                INT 16h
                MOV AX, 0003h
                INT 10h
                INT 20h
            """.trimIndent()
        ),
        BuiltinAppSpec(
            baseName = "SNAKE",
            title = "DOS Snake",
            category = "Game",
            description = "Classic VGA 80x25 color text-mode Snake with PC Speaker SFX & score counter.",
            controlsHint = "D-Pad / Arrows or WASD to steer, ESC to quit",
            asmSource = """
                ORG 100h
                MOV AX, 0003h
                INT 10h
                ; Hide hardware cursor
                MOV AH, 01h
                MOV CH, 20h
                MOV CL, 07h
                INT 10h

                MOV AX, 0B800h
                MOV ES, AX
                CLD

                ; Draw playfield border (rows 1..23, cols 0..79)
                MOV WORD [score], 0
                MOV BYTE [dir], 4Dh      ; Start moving right
                MOV WORD [slen], 4
                MOV WORD [head_idx], 0

                ; Seed initial snake at row 12, cols 38..35
                MOV WORD [snake_x], 38
                MOV WORD [snake_y], 12
                MOV WORD [snake_x+2], 37
                MOV WORD [snake_y+2], 12
                MOV WORD [snake_x+4], 36
                MOV WORD [snake_y+4], 12
                MOV WORD [snake_x+6], 35
                MOV WORD [snake_y+6], 12

                CALL draw_border
                CALL spawn_food
                CALL draw_hud

            game_loop:
                ; Poll keyboard without blocking
                MOV AH, 01h
                INT 16h
                JNZ key_ready
                JMP no_key
            key_ready:
                MOV AH, 00h
                INT 16h
                CMP AL, 27
                JNE chk_arrows
                JMP do_exit
            chk_arrows:
                ; Check arrow scancodes or WASD
                CMP AH, 48h
                JE k_up
                CMP AL, 'w'
                JE k_up
                CMP AL, 'W'
                JE k_up
                CMP AH, 50h
                JE k_down
                CMP AL, 's'
                JE k_down
                CMP AL, 'S'
                JE k_down
                CMP AH, 4Bh
                JE k_left
                CMP AL, 'a'
                JE k_left
                CMP AL, 'A'
                JE k_left
                CMP AH, 4Dh
                JE k_right
                CMP AL, 'd'
                JE k_right
                CMP AL, 'D'
                JE k_right
                JMP SHORT no_key

            k_up:
                CMP BYTE [dir], 50h
                JE no_key
                MOV BYTE [dir], 48h
                JMP SHORT no_key
            k_down:
                CMP BYTE [dir], 48h
                JE no_key
                MOV BYTE [dir], 50h
                JMP SHORT no_key
            k_left:
                CMP BYTE [dir], 4Dh
                JE no_key
                MOV BYTE [dir], 4Bh
                JMP SHORT no_key
            k_right:
                CMP BYTE [dir], 4Bh
                JE no_key
                MOV BYTE [dir], 4Dh

            no_key:
                ; Compute new head from snake[0]
                MOV AX, [snake_x]
                MOV BX, [snake_y]
                CMP BYTE [dir], 48h
                JNE chk_dn
                DEC BX
                JMP SHORT moved
            chk_dn:
                CMP BYTE [dir], 50h
                JNE chk_lt
                INC BX
                JMP SHORT moved
            chk_lt:
                CMP BYTE [dir], 4Bh
                JNE chk_rt
                DEC AX
                JMP SHORT moved
            chk_rt:
                INC AX
            moved:
                ; Wall collision check (x: 1..78, y: 2..23)
                CMP AX, 1
                JL hit_wall
                CMP AX, 78
                JG hit_wall
                CMP BX, 2
                JL hit_wall
                CMP BX, 23
                JG hit_wall
                JMP SHORT wall_ok
            hit_wall:
                JMP game_over
            wall_ok:

                ; Save new head in SI, DX temporarily
                MOV SI, AX
                MOV DX, BX

                ; Check food collision
                CMP SI, [food_x]
                JNE not_food
                CMP DX, [food_y]
                JNE not_food
                ; Ate food!
                INC WORD [score]
                CMP WORD [slen], 120
                JGE skip_grow
                INC WORD [slen]
            skip_grow:
                CALL beep_eat
                CALL spawn_food
                CALL draw_hud
                JMP SHORT shift_body

            not_food:
                ; Erase tail cell
                MOV CX, [slen]
                DEC CX
                SHL CX, 1
                MOV BX, CX
                MOV AX, [snake_x + BX]
                MOV BX, [snake_y + BX]
                PUSH DX
                PUSH SI
                CALL calc_vram
                MOV WORD ES:[DI], 0720h
                POP SI
                POP DX

            shift_body:
                MOV CX, [slen]
                DEC CX
                CMP CX, 0
                JLE place_head
            shift_loop:
                MOV BX, CX
                SHL BX, 1
                MOV AX, [snake_x + BX - 2]
                MOV [snake_x + BX], AX
                MOV AX, [snake_y + BX - 2]
                MOV [snake_y + BX], AX
                LOOP shift_loop

            place_head:
                MOV [snake_x], SI
                MOV [snake_y], DX

                ; Draw head and body
                MOV AX, [snake_x]
                MOV BX, [snake_y]
                CALL calc_vram
                MOV WORD ES:[DI], 0A02h ; Bright green smiley head

                CMP WORD [slen], 1
                JLE skip_neck
                MOV AX, [snake_x+2]
                MOV BX, [snake_y+2]
                CALL calc_vram
                MOV WORD ES:[DI], 02DBh ; Green block body
            skip_neck:

                ; Frame pacing delay
                CALL delay_tick
                JMP game_loop

            do_exit:
                MOV AX, 0003h
                INT 10h
                INT 20h

            game_over:
                CALL beep_crash
                MOV AH, 02h
                MOV BH, 0
                MOV DH, 12
                MOV DL, 29
                INT 10h
                MOV DX, over_msg
                MOV AH, 09h
                INT 21h
                MOV AH, 00h
                INT 16h
                JMP SHORT do_exit

            ; AX=x, BX=y -> DI = (y*80 + x)*2
            calc_vram:
                PUSH AX
                PUSH DX
                MOV DI, BX
                MOV AX, 80
                MUL DI
                MOV DI, AX
                POP DX
                POP AX
                ADD DI, AX
                SHL DI, 1
                RET

            draw_border:
                ; Top border at row 1, bottom at row 24
                MOV CX, 80
                XOR AX, AX
            db_top:
                PUSH AX
                MOV BX, 1
                CALL calc_vram
                MOV WORD ES:[DI], 0B23h
                POP AX
                PUSH AX
                MOV BX, 24
                CALL calc_vram
                MOV WORD ES:[DI], 0B23h
                POP AX
                INC AX
                LOOP db_top
                ; Left & Right borders rows 1..24
                MOV BX, 1
            db_side:
                XOR AX, AX
                CALL calc_vram
                MOV WORD ES:[DI], 0B23h
                MOV AX, 79
                CALL calc_vram
                MOV WORD ES:[DI], 0B23h
                INC BX
                CMP BX, 25
                JL db_side
                RET

            spawn_food:
                IN AL, 40h
                XOR AH, AH
                AND AX, 63
                ADD AX, 8
                MOV [food_x], AX
                IN AL, 40h
                XOR AH, AH
                AND AX, 15
                ADD AX, 4
                MOV [food_y], AX
                MOV AX, [food_x]
                MOV BX, [food_y]
                CALL calc_vram
                MOV WORD ES:[DI], 0E0Fh ; Yellow star food
                RET

            draw_hud:
                MOV AH, 02h
                MOV BH, 0
                XOR DX, DX
                INT 10h
                MOV DX, hud_msg
                MOV AH, 09h
                INT 21h
                MOV AX, [score]
                CALL print_num
                RET

            print_num:
                PUSH BX
                PUSH CX
                PUSH DX
                MOV BX, 10
                XOR CX, CX
            pn_l:
                XOR DX, DX
                DIV BX
                PUSH DX
                INC CX
                CMP AX, 0
                JNE pn_l
            pn_o:
                POP DX
                ADD DL, '0'
                MOV AH, 02h
                INT 21h
                LOOP pn_o
                POP DX
                POP CX
                POP BX
                RET

            beep_eat:
                MOV AL, 0B6h
                OUT 43h, AL
                MOV AX, 1355     ; ~880 Hz
                OUT 42h, AL
                MOV AL, AH
                OUT 42h, AL
                IN AL, 61h
                OR AL, 03h
                OUT 61h, AL
                MOV CX, 4000
            be_d:
                LOOP be_d
                IN AL, 61h
                AND AL, 0FCh
                OUT 61h, AL
                RET

            beep_crash:
                MOV AL, 0B6h
                OUT 43h, AL
                MOV AX, 5423     ; ~220 Hz
                OUT 42h, AL
                MOV AL, AH
                OUT 42h, AL
                IN AL, 61h
                OR AL, 03h
                OUT 61h, AL
                MOV CX, 16000
            bc_d:
                LOOP bc_d
                IN AL, 61h
                AND AL, 0FCh
                OUT 61h, AL
                RET

            delay_tick:
                PUSH CX
                PUSH DX
                MOV DX, 4
            dt_outer:
                MOV CX, 18000
            dt_inner:
                LOOP dt_inner
                DEC DX
                JNZ dt_outer
                POP DX
                POP CX
                RET

            dir      DB 4Dh
            slen     DW 4
            score    DW 0
            head_idx DW 0
            food_x   DW 40
            food_y   DW 10
            hud_msg  DB ' SNAKE x86   [WASD/ARROWS | ESC]   SCORE: $'
            over_msg DB ' GAME OVER! Press any key $'
            snake_x  RESB 260
            snake_y  RESB 260
            """.trimIndent()
        ),
        BuiltinAppSpec(
            baseName = "PONG",
            title = "VGA Pong",
            category = "Game",
            description = "VGA Mode 13h (320x200) arcade Pong vs AI paddle with PC Speaker audio.",
            controlsHint = "Up/Down or W/S to move paddle, ESC to exit",
            asmSource = """
                ORG 100h
                MOV AX, 0013h
                INT 10h
                MOV AX, 0A000h
                MOV ES, AX

                MOV WORD [p1_y], 82
                MOV WORD [p2_y], 82
                MOV WORD [ball_x], 160
                MOV WORD [ball_y], 100
                MOV WORD [ball_vx], 2
                MOV WORD [ball_vy], 1
                MOV WORD [p1_score], 0
                MOV WORD [p2_score], 0

            main_loop:
                ; Clear screen fast with REP STOSW
                XOR DI, DI
                XOR AX, AX
                MOV CX, 32000
                REP STOSW

                ; Draw center dashed net
                MOV DX, 8
            net_loop:
                MOV BX, 159
                MOV CX, 2
                MOV AL, 8
                PUSH DX
                CALL fill_rect_4
                POP DX
                ADD DX, 10
                CMP DX, 194
                JL net_loop

                ; Poll keyboard
                MOV AH, 01h
                INT 16h
                JZ ai_move
                MOV AH, 00h
                INT 16h
                CMP AL, 27
                JNE p_keys
                JMP pong_exit
            p_keys:
                CMP AH, 48h
                JE p1_up
                CMP AL, 'w'
                JE p1_up
                CMP AL, 'W'
                JE p1_up
                CMP AH, 50h
                JE p1_dn
                CMP AL, 's'
                JE p1_dn
                CMP AL, 'S'
                JE p1_dn
                JMP SHORT ai_move

            p1_up:
                SUB WORD [p1_y], 8
                CMP WORD [p1_y], 4
                JGE ai_move
                MOV WORD [p1_y], 4
                JMP SHORT ai_move
            p1_dn:
                ADD WORD [p1_y], 8
                CMP WORD [p1_y], 164
                JLE ai_move
                MOV WORD [p1_y], 164

            ai_move:
                MOV AX, [p2_y]
                ADD AX, 16
                CMP AX, [ball_y]
                JG ai_up
                INC WORD [p2_y]
                JMP SHORT ai_clamp
            ai_up:
                DEC WORD [p2_y]
            ai_clamp:
                CMP WORD [p2_y], 4
                JGE ai_c2
                MOV WORD [p2_y], 4
            ai_c2:
                CMP WORD [p2_y], 164
                JLE move_ball
                MOV WORD [p2_y], 164

            move_ball:
                MOV AX, [ball_x]
                ADD AX, [ball_vx]
                MOV [ball_x], AX
                MOV AX, [ball_y]
                ADD AX, [ball_vy]
                MOV [ball_y], AX

                ; Top/bottom wall bounce
                CMP WORD [ball_y], 4
                JG chk_bot
                MOV WORD [ball_y], 4
                NEG WORD [ball_vy]
                CALL blip_wall
            chk_bot:
                CMP WORD [ball_y], 192
                JL chk_p1
                MOV WORD [ball_y], 192
                NEG WORD [ball_vy]
                CALL blip_wall

            chk_p1:
                CMP WORD [ball_x], 18
                JG chk_p2
                CMP WORD [ball_x], 10
                JL p1_miss
                MOV AX, [ball_y]
                ADD AX, 4
                CMP AX, [p1_y]
                JL chk_p2
                MOV BX, [p1_y]
                ADD BX, 34
                CMP [ball_y], BX
                JG chk_p2
                MOV WORD [ball_x], 19
                NEG WORD [ball_vx]
                CALL blip_pad
                JMP SHORT draw_all

            p1_miss:
                CMP WORD [ball_x], 2
                JG chk_p2
                INC WORD [p2_score]
                CALL reset_ball
                JMP SHORT draw_all

            chk_p2:
                CMP WORD [ball_x], 298
                JL draw_all
                CMP WORD [ball_x], 308
                JG p2_miss
                MOV AX, [ball_y]
                ADD AX, 4
                CMP AX, [p2_y]
                JL draw_all
                MOV BX, [p2_y]
                ADD BX, 34
                CMP [ball_y], BX
                JG draw_all
                MOV WORD [ball_x], 297
                NEG WORD [ball_vx]
                CALL blip_pad
                JMP SHORT draw_all

            p2_miss:
                CMP WORD [ball_x], 314
                JL draw_all
                INC WORD [p1_score]
                CALL reset_ball

            draw_all:
                ; Draw P1 paddle (green 10)
                MOV BX, 12
                MOV DX, [p1_y]
                MOV AL, 10
                CALL draw_paddle
                ; Draw P2 paddle (cyan 11)
                MOV BX, 302
                MOV DX, [p2_y]
                MOV AL, 11
                CALL draw_paddle
                ; Draw ball (yellow 14)
                MOV BX, [ball_x]
                MOV DX, [ball_y]
                MOV AL, 14
                CALL fill_rect_4
                ; Draw score pips at top
                CALL draw_scores
                CALL wait_frame
                JMP main_loop

            pong_exit:
                MOV AX, 0003h
                INT 10h
                INT 20h

            reset_ball:
                MOV WORD [ball_x], 160
                MOV WORD [ball_y], 100
                NEG WORD [ball_vx]
                RET

            ; BX=x, DX=y, AL=color (draws 6x32 paddle)
            draw_paddle:
                PUSH CX
                MOV SI, 32
            dp_y:
                PUSH DX
                PUSH AX
                MOV AX, DX
                MOV CX, 320
                MUL CX
                ADD AX, BX
                MOV DI, AX
                POP AX
                MOV CX, 6
                REP STOSB
                POP DX
                INC DX
                DEC SI
                JNZ dp_y
                POP CX
                RET

            ; BX=x, DX=y, AL=color (draws 5x5 block)
            fill_rect_4:
                PUSH CX
                MOV SI, 5
            fr_y:
                PUSH DX
                PUSH AX
                MOV AX, DX
                MOV CX, 320
                MUL CX
                ADD AX, BX
                MOV DI, AX
                POP AX
                MOV CX, 5
                REP STOSB
                POP DX
                INC DX
                DEC SI
                JNZ fr_y
                POP CX
                RET

            draw_scores:
                MOV CX, [p1_score]
                AND CX, 7
                CMP CX, 0
                JE ds_p2
                MOV BX, 110
            ds_1:
                PUSH CX
                MOV DX, 6
                MOV AL, 10
                CALL fill_rect_4
                SUB BX, 9
                POP CX
                LOOP ds_1
            ds_p2:
                MOV CX, [p2_score]
                AND CX, 7
                CMP CX, 0
                JE ds_done
                MOV BX, 205
            ds_2:
                PUSH CX
                MOV DX, 6
                MOV AL, 11
                CALL fill_rect_4
                ADD BX, 9
                POP CX
                LOOP ds_2
            ds_done:
                RET

            blip_pad:
                MOV AX, 1800
                CALL play_blip
                RET
            blip_wall:
                MOV AX, 2700
                CALL play_blip
                RET
            play_blip:
                PUSH AX
                MOV AL, 0B6h
                OUT 43h, AL
                POP AX
                OUT 42h, AL
                MOV AL, AH
                OUT 42h, AL
                IN AL, 61h
                OR AL, 03h
                OUT 61h, AL
                MOV CX, 2500
            pb_d:
                LOOP pb_d
                IN AL, 61h
                AND AL, 0FCh
                OUT 61h, AL
                RET

            wait_frame:
                MOV DX, 03DAh
            wf_1:
                IN AL, DX
                TEST AL, 8
                JZ wf_1
                MOV CX, 15000
            wf_2:
                LOOP wf_2
                RET

            p1_y     DW 82
            p2_y     DW 82
            ball_x   DW 160
            ball_y   DW 100
            ball_vx  DW 2
            ball_vy  DW 1
            p1_score DW 0
            p2_score DW 0
            """.trimIndent()
        ),
        BuiltinAppSpec(
            baseName = "BRICK",
            title = "BrickBreak",
            category = "Game",
            description = "VGA Mode 13h color Brick Breaker with 40 destructible bricks & bounce physics.",
            controlsHint = "Left/Right or A/D to slide paddle, ESC to exit",
            asmSource = """
                ORG 100h
                MOV AX, 0013h
                INT 10h
                MOV AX, 0A000h
                MOV ES, AX

            restart_game:
                ; Initialize 40 bricks (5 rows x 8 cols = 40 bytes = 1)
                MOV CX, 40
                XOR BX, BX
            init_b:
                MOV BYTE [bricks + BX], 1
                INC BX
                LOOP init_b

                MOV WORD [pad_x], 136
                MOV WORD [bx_pos], 160
                MOV WORD [by_pos], 150
                MOV WORD [bvx], 2
                MOV WORD [bvy], -2

            loop_game:
                ; Clear screen
                XOR DI, DI
                XOR AX, AX
                MOV CX, 32000
                REP STOSW

                ; Keyboard input
                MOV AH, 01h
                INT 16h
                JZ step_ball
                MOV AH, 00h
                INT 16h
                CMP AL, 27
                JNE b_keys
                JMP exit_brick
            b_keys:
                CMP AH, 4Bh
                JE pad_left
                CMP AL, 'a'
                JE pad_left
                CMP AL, 'A'
                JE pad_left
                CMP AH, 4Dh
                JE pad_right
                CMP AL, 'd'
                JE pad_right
                CMP AL, 'D'
                JE pad_right
                JMP SHORT step_ball

            pad_left:
                SUB WORD [pad_x], 12
                CMP WORD [pad_x], 4
                JGE step_ball
                MOV WORD [pad_x], 4
                JMP SHORT step_ball

            pad_right:
                ADD WORD [pad_x], 12
                CMP WORD [pad_x], 268
                JLE step_ball
                MOV WORD [pad_x], 268

            step_ball:
                MOV AX, [bx_pos]
                ADD AX, [bvx]
                MOV [bx_pos], AX
                MOV AX, [by_pos]
                ADD AX, [bvy]
                MOV [by_pos], AX

                ; Side walls
                CMP WORD [bx_pos], 4
                JG chk_rw
                MOV WORD [bx_pos], 4
                NEG WORD [bvx]
            chk_rw:
                CMP WORD [bx_pos], 311
                JL chk_tw
                MOV WORD [bx_pos], 311
                NEG WORD [bvx]
            chk_tw:
                CMP WORD [by_pos], 4
                JG chk_pad
                MOV WORD [by_pos], 4
                NEG WORD [bvy]

            chk_pad:
                CMP WORD [by_pos], 180
                JL chk_bricks
                CMP WORD [by_pos], 190
                JG chk_miss
                MOV AX, [bx_pos]
                ADD AX, 4
                CMP AX, [pad_x]
                JL chk_miss
                MOV BX, [pad_x]
                ADD BX, 48
                CMP [bx_pos], BX
                JG chk_miss
                MOV WORD [by_pos], 179
                NEG WORD [bvy]
                CALL sfx_ping
                JMP SHORT chk_bricks

            chk_miss:
                CMP WORD [by_pos], 195
                JL chk_bricks
                JMP restart_game

            chk_bricks:
                ; Check if ball is in brick zone Y = 20..79 (5 rows of 12px)
                MOV AX, [by_pos]
                CMP AX, 20
                JL draw_scene
                CMP AX, 79
                JGE draw_scene
                SUB AX, 20
                XOR DX, DX
                MOV CX, 12
                DIV CX           ; AX = row (0..4)
                MOV SI, AX
                MOV AX, [bx_pos]
                CMP AX, 16
                JL draw_scene
                SUB AX, 16
                XOR DX, DX
                MOV CX, 36
                DIV CX           ; AX = col (0..7)
                CMP AX, 8
                JGE draw_scene
                ; idx = row*8 + col
                MOV BX, SI
                SHL BX, 3
                ADD BX, AX
                CMP BYTE [bricks + BX], 0
                JE draw_scene
                MOV BYTE [bricks + BX], 0
                NEG WORD [bvy]
                CALL sfx_brick

            draw_scene:
                CALL render_bricks
                ; Draw paddle at (pad_x, 184) size 48x6 color 11
                MOV BX, [pad_x]
                MOV DX, 184
                MOV CX, 48
                MOV SI, 6
                MOV AL, 11
                CALL fill_box
                ; Draw ball 5x5 color 14
                MOV BX, [bx_pos]
                MOV DX, [by_pos]
                MOV CX, 5
                MOV SI, 5
                MOV AL, 14
                CALL fill_box

                CALL frame_delay
                JMP loop_game

            exit_brick:
                MOV AX, 0003h
                INT 10h
                INT 20h

            render_bricks:
                XOR BX, BX       ; brick index 0..39
                MOV WORD [tmp_r], 0
            rb_row:
                MOV WORD [tmp_c], 0
            rb_col:
                CMP BYTE [bricks + BX], 0
                JE rb_skip
                PUSH BX
                ; X = 16 + col*36
                MOV AX, [tmp_c]
                MOV CX, 36
                MUL CX
                ADD AX, 16
                MOV BX, AX
                ; Y = 20 + row*12
                MOV AX, [tmp_r]
                MOV CX, 12
                MUL CX
                ADD AX, 20
                MOV DX, AX
                MOV AL, [tmp_r]
                ADD AL, 12       ; Bright VGA colors 12..16 -> 12,13,14,15
                CMP AL, 15
                JLE rb_col_ok
                MOV AL, 10
            rb_col_ok:
                MOV CX, 32
                MOV SI, 9
                CALL fill_box
                POP BX
            rb_skip:
                INC BX
                INC WORD [tmp_c]
                CMP WORD [tmp_c], 8
                JL rb_col
                INC WORD [tmp_r]
                CMP WORD [tmp_r], 5
                JL rb_row
                RET

            ; BX=x, DX=y, CX=width, SI=height, AL=color
            fill_box:
                PUSH BX
                PUSH CX
                PUSH DX
            fb_y:
                PUSH CX
                PUSH DX
                PUSH AX
                MOV AX, DX
                MOV DI, 320
                MUL DI
                ADD AX, BX
                MOV DI, AX
                POP AX
                POP DX
                POP CX
                PUSH CX
                REP STOSB
                POP CX
                INC DX
                DEC SI
                JNZ fb_y
                POP DX
                POP CX
                POP BX
                RET

            sfx_ping:
                MOV AX, 1600
                JMP SHORT sfx_play
            sfx_brick:
                MOV AX, 1100
            sfx_play:
                PUSH AX
                MOV AL, 0B6h
                OUT 43h, AL
                POP AX
                OUT 42h, AL
                MOV AL, AH
                OUT 42h, AL
                IN AL, 61h
                OR AL, 03h
                OUT 61h, AL
                MOV CX, 2200
            sp_d:
                LOOP sp_d
                IN AL, 61h
                AND AL, 0FCh
                OUT 61h, AL
                RET

            frame_delay:
                MOV CX, 16000
            fd_l:
                LOOP fd_l
                RET

            pad_x   DW 136
            bx_pos  DW 160
            by_pos  DW 150
            bvx     DW 2
            bvy     DW -2
            tmp_r   DW 0
            tmp_c   DW 0
            bricks  RESB 40
            """.trimIndent()
        )
    )

    fun seedDiskIfNeeded(disk: VirtualDisk) {
        val assembler = X86Assembler()
        for (spec in specs) {
            val asmName = "${spec.baseName}.ASM"
            val comName = "${spec.baseName}.COM"
            if (!disk.exists(asmName)) {
                disk.writeText(asmName, spec.asmSource)
            }
            if (!disk.exists(comName)) {
                val res = assembler.assemble(spec.asmSource)
                if (res.ok) {
                    disk.writeBytes(comName, res.bytes)
                }
            }
        }
        if (!disk.exists("AUTOEXEC.BAT")) {
            disk.writeText(
                "AUTOEXEC.BAT",
                "@ECHO OFF\r\nVER\r\nECHO PocketPC x86 Virtual Machine Ready.\r\nECHO Type DIR to list programs, or HELP for commands.\r\n"
            )
        }
        if (!disk.exists("README.TXT")) {
            disk.writeText(
                "README.TXT",
                "PocketPC x86 Real-Mode System Environment\r\n" +
                    "-----------------------------------------\r\n" +
                    "CPU   : 8086/80186 Real-Mode Emulator (1 MB RAM)\r\n" +
                    "VIDEO : VGA Mode 03h (80x25 Text) & Mode 13h (320x200x256)\r\n" +
                    "AUDIO : PIT Channel 2 PC Speaker Synthesizer\r\n" +
                    "INPUT : AT Keyboard + Microsoft Mouse (INT 33h)\r\n" +
                    "DISK  : Persistent C:\\ Drive + .COM / MZ .EXE Loader\r\n\r\n" +
                    "Try running: SNAKE, PONG, BRICK, PLASMA, SYSINFO, HELLO\r\n" +
                    "Or import your own .COM / .EXE / .ASM files in Drive C:!\r\n"
            )
        }
    }
}
