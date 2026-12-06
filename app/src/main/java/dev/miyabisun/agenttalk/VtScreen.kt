package dev.miyabisun.agenttalk

import java.util.Base64

data class VtStyle(
    val fg: Int? = null,
    val bg: Int? = null,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val inverse: Boolean = false,
)

data class AnsiSegment(
    val text: String,
    val fg: Int? = null,
    val bg: Int? = null,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val inverse: Boolean = false,
)

data class VtFrame(
    val full: Boolean = false,
    val width: Int? = null,
    val height: Int? = null,
    val bytesBase64: String? = null,
)

/** Lightweight VT100/ANSI screen grid for rendering Herdr `terminal.frame` updates natively. */
class VtScreen(width: Int = 80, height: Int = 24) {
    private data class Cell(
        val ch: String = " ",
        val style: VtStyle = VtStyle(),
        val wideTail: Boolean = false,
    )

    var width: Int = width.coerceIn(1, 500)
        private set
    var height: Int = height.coerceIn(1, 500)
        private set
    var cursorRow: Int = 0
        private set
    var cursorCol: Int = 0
        private set
    var cursorVisible: Boolean = true
        private set

    private var style: VtStyle = VtStyle()
    private var grid: MutableList<Array<Cell>> = mutableListOf()

    init {
        clearAll()
    }

    private fun makeRow(): Array<Cell> = Array(width) { Cell() }

    fun clearAll() {
        grid = MutableList(height) { makeRow() }
        cursorRow = 0
        cursorCol = 0
    }

    fun resize(newWidth: Int, newHeight: Int) {
        val nextW = newWidth.coerceIn(1, 500)
        val nextH = newHeight.coerceIn(1, 500)
        if (nextW == width && nextH == height) return
        width = nextW
        height = nextH
        clearAll()
    }

    fun applyFrame(frame: VtFrame) {
        if (frame.width != null && frame.height != null && frame.width > 0 && frame.height > 0) {
            resize(frame.width, frame.height)
        }
        if (frame.full) {
            clearAll()
            style = VtStyle()
        }
        val b64 = frame.bytesBase64 ?: return
        if (b64.isEmpty()) return
        val decoded = runCatching {
            String(Base64.getDecoder().decode(b64), Charsets.UTF_8)
        }.getOrNull() ?: return
        feed(decoded)
    }

    fun feed(input: String) {
        var i = 0
        while (i < input.length) {
            val code = input[i].code
            if (code == 0x1b) {
                val next = input.getOrNull(i + 1)
                if (next == '[') {
                    var end = i + 2
                    while (end < input.length) {
                        val chCode = input[end].code
                        if (chCode in 0x40..0x7e) break
                        end++
                    }
                    if (end < input.length) {
                        handleCsi(input.substring(i + 2, end), input[end])
                        i = end + 1
                        continue
                    }
                    break
                }
                if (next == ']') {
                    var end = i + 2
                    while (end < input.length) {
                        if (input[end] == '\u0007') {
                            end += 1
                            break
                        }
                        if (input[end] == '\u001b' && input.getOrNull(end + 1) == '\\') {
                            end += 2
                            break
                        }
                        end++
                    }
                    i = end
                    continue
                }
                i += 2
                continue
            }
            if (code == 0x0d) {
                cursorCol = 0
                i++
                continue
            }
            if (code == 0x0a) {
                cursorCol = 0
                if (cursorRow + 1 < height) {
                    cursorRow++
                } else if (grid.isNotEmpty()) {
                    grid.removeAt(0)
                    grid.add(makeRow())
                }
                i++
                continue
            }
            if (code == 0x08) {
                cursorCol = (cursorCol - 1).coerceAtLeast(0)
                i++
                continue
            }
            if (code == 0x09) {
                cursorCol = (((cursorCol / 8) + 1) * 8).coerceAtMost(width - 1)
                i++
                continue
            }
            if (code < 0x20) {
                i++
                continue
            }
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            val ch = input.substring(i, i + charCount)
            i += charCount

            val w = charWidth(cp)
            if (cursorCol >= width) {
                cursorCol = 0
                if (cursorRow + 1 < height) cursorRow++
            }
            val row = grid.getOrNull(cursorRow) ?: continue
            if (w == 2 && cursorCol + 1 >= width) {
                row[cursorCol] = Cell()
                cursorCol = 0
                if (cursorRow + 1 < height) cursorRow++
            }
            val activeRow = grid.getOrNull(cursorRow) ?: continue
            activeRow[cursorCol] = Cell(ch = ch, style = style)
            if (w == 2 && cursorCol + 1 < width) {
                activeRow[cursorCol + 1] = Cell(ch = "", style = style, wideTail = true)
            }
            cursorCol += w
        }
    }

    private fun handleCsi(rawParams: String, finalChar: Char) {
        if (rawParams.startsWith("?")) {
            val code = rawParams.substring(1).toIntOrNull()
            if (code == 25) {
                if (finalChar == 'h') cursorVisible = true
                else if (finalChar == 'l') cursorVisible = false
            }
            return
        }
        val parts = if (rawParams.isEmpty()) {
            emptyList()
        } else {
            rawParams.split(';', ':').map { if (it.isEmpty()) 0 else it.toIntOrNull() ?: 0 }
        }
        val p0 = parts.getOrElse(0) { 0 }
        val p1 = parts.getOrElse(1) { 0 }

        when (finalChar) {
            'm' -> style = applySgr(style, if (parts.isEmpty()) listOf(0) else parts)
            'H', 'f' -> {
                cursorRow = ((if (p0 == 0) 1 else p0) - 1).coerceIn(0, height - 1)
                cursorCol = ((if (p1 == 0) 1 else p1) - 1).coerceIn(0, width - 1)
            }
            'A' -> cursorRow = (cursorRow - if (p0 == 0) 1 else p0).coerceAtLeast(0)
            'B' -> cursorRow = (cursorRow + if (p0 == 0) 1 else p0).coerceAtMost(height - 1)
            'C' -> cursorCol = (cursorCol + if (p0 == 0) 1 else p0).coerceAtMost(width - 1)
            'D' -> cursorCol = (cursorCol - if (p0 == 0) 1 else p0).coerceAtLeast(0)
            'G' -> cursorCol = ((if (p0 == 0) 1 else p0) - 1).coerceIn(0, width - 1)
            'd' -> cursorRow = ((if (p0 == 0) 1 else p0) - 1).coerceIn(0, height - 1)
            'J' -> when (p0) {
                2, 3 -> grid = MutableList(height) { makeRow() }
                0 -> {
                    eraseLine(cursorRow, cursorCol, width)
                    for (r in (cursorRow + 1) until height) grid[r] = makeRow()
                }
                1 -> {
                    for (r in 0 until cursorRow) grid[r] = makeRow()
                    eraseLine(cursorRow, 0, cursorCol + 1)
                }
            }
            'K' -> when (p0) {
                2 -> eraseLine(cursorRow, 0, width)
                1 -> eraseLine(cursorRow, 0, cursorCol + 1)
                else -> eraseLine(cursorRow, cursorCol, width)
            }
        }
    }

    private fun eraseLine(rowIdx: Int, from: Int, to: Int) {
        val row = grid.getOrNull(rowIdx) ?: return
        val start = from.coerceAtLeast(0)
        val end = to.coerceAtMost(width)
        for (c in start until end) row[c] = Cell()
    }

    fun toLines(): List<List<AnsiSegment>> = grid.map { row ->
        val segments = mutableListOf<AnsiSegment>()
        var currentStyle = VtStyle()
        val buffer = StringBuilder()
        fun flush() {
            if (buffer.isEmpty()) return
            segments += AnsiSegment(
                text = buffer.toString(),
                fg = currentStyle.fg,
                bg = currentStyle.bg,
                bold = currentStyle.bold,
                dim = currentStyle.dim,
                italic = currentStyle.italic,
                underline = currentStyle.underline,
                inverse = currentStyle.inverse,
            )
            buffer.setLength(0)
        }
        for (cell in row) {
            if (cell.wideTail) continue
            if (cell.style != currentStyle) {
                flush()
                currentStyle = cell.style
            }
            buffer.append(cell.ch)
        }
        flush()
        segments
    }

    companion object {
        // Readable ANSI 16-color palette on the fixed dark terminal background (#0d0e0c).
        val PALETTE: IntArray = intArrayOf(
            0xFF3F4451.toInt(),
            0xFFE06C75.toInt(),
            0xFF98C379.toInt(),
            0xFFE5C07B.toInt(),
            0xFF61AFEF.toInt(),
            0xFFC678DD.toInt(),
            0xFF56B6C2.toInt(),
            0xFFD7DAE0.toInt(),
            0xFF808080.toInt(),
            0xFFFF7B86.toInt(),
            0xFFB5E890.toInt(),
            0xFFFFD68A.toInt(),
            0xFF5C8FFF.toInt(),
            0xFFE299FF.toInt(),
            0xFF6FE0EC.toInt(),
            0xFFFFFFFF.toInt(),
        )

        fun argb(r: Int, g: Int, b: Int): Int =
            (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

        fun indexedColor(n: Int): Int? = when {
            n < 0 -> null
            n < 16 -> PALETTE[n]
            n < 232 -> {
                fun level(v: Int) = if (v == 0) 0 else 55 + v * 40
                val i = n - 16
                argb(level(i / 36), level((i / 6) % 6), level(i % 6))
            }
            n < 256 -> {
                val v = 8 + (n - 232) * 10
                argb(v, v, v)
            }
            else -> null
        }

        fun applySgr(style: VtStyle, params: List<Int>): VtStyle {
            var next = style
            var i = 0
            while (i < params.size) {
                val p = params[i]
                when {
                    p == 0 -> next = VtStyle()
                    p == 1 -> next = next.copy(bold = true)
                    p == 2 -> next = next.copy(dim = true)
                    p == 3 -> next = next.copy(italic = true)
                    p == 4 -> next = next.copy(underline = true)
                    p == 7 -> next = next.copy(inverse = true)
                    p == 22 -> next = next.copy(bold = false, dim = false)
                    p == 23 -> next = next.copy(italic = false)
                    p == 24 -> next = next.copy(underline = false)
                    p == 27 -> next = next.copy(inverse = false)
                    p == 39 -> next = next.copy(fg = null)
                    p == 49 -> next = next.copy(bg = null)
                    p in 30..37 -> next = next.copy(fg = PALETTE[p - 30])
                    p in 40..47 -> next = next.copy(bg = PALETTE[p - 40])
                    p in 90..97 -> next = next.copy(fg = PALETTE[p - 82])
                    p in 100..107 -> next = next.copy(bg = PALETTE[p - 92])
                    p == 38 || p == 48 -> {
                        val isFg = p == 38
                        val color = when (params.getOrNull(i + 1)) {
                            5 -> {
                                val c = indexedColor(params.getOrElse(i + 2) { -1 })
                                i += 2
                                c
                            }
                            2 -> {
                                val r = params.getOrNull(i + 2)
                                val g = params.getOrNull(i + 3)
                                val b = params.getOrNull(i + 4)
                                i += 4
                                if (r != null && g != null && b != null) argb(r, g, b) else null
                            }
                            else -> null
                        }
                        if (color != null) {
                            next = if (isFg) next.copy(fg = color) else next.copy(bg = color)
                        }
                    }
                }
                i++
            }
            return next
        }

        fun parseAnsi(input: String): List<List<AnsiSegment>> {
            val lines = mutableListOf(mutableListOf<AnsiSegment>())
            var style = VtStyle()
            val text = StringBuilder()
            fun flush() {
                if (text.isEmpty()) return
                val line = lines.last()
                val seg = AnsiSegment(
                    text = text.toString(),
                    fg = style.fg,
                    bg = style.bg,
                    bold = style.bold,
                    dim = style.dim,
                    italic = style.italic,
                    underline = style.underline,
                    inverse = style.inverse,
                )
                line += seg
                text.setLength(0)
            }
            var i = 0
            while (i < input.length) {
                val c = input[i]
                if (c == '\u001b') {
                    val kind = input.getOrNull(i + 1)
                    if (kind == '[') {
                        var end = i + 2
                        while (end < input.length && input[end].code !in 0x40..0x7e) end++
                        if (end < input.length && input[end] == 'm') {
                            flush()
                            val body = input.substring(i + 2, end)
                            val params = if (body.isEmpty()) listOf(0)
                            else body.split(';', ':').map { it.toIntOrNull() ?: 0 }
                            style = applySgr(style, params)
                        }
                        i = end + 1
                    } else if (kind == ']') {
                        var end = i + 2
                        while (end < input.length && input[end] != '\u0007' &&
                            !(input[end] == '\u001b' && input.getOrNull(end + 1) == '\\')
                        ) {
                            end++
                        }
                        i = if (end < input.length && input[end] == '\u0007') end + 1 else end + 2
                    } else {
                        i += 2
                    }
                } else if (c == '\n') {
                    flush()
                    lines += mutableListOf<AnsiSegment>()
                    i++
                } else if (c == '\t' || c >= ' ') {
                    text.append(c)
                    i++
                } else {
                    i++
                }
            }
            flush()
            if (lines.size > 1 && lines.last().isEmpty()) {
                lines.removeAt(lines.lastIndex)
            }
            return lines
        }

        private fun charWidth(cp: Int): Int = when {
            cp in 0x1100..0x115f ||
                cp in 0x2e80..0x303e ||
                cp in 0x3041..0x33ff ||
                cp in 0x3400..0x4dbf ||
                cp in 0x4e00..0xa4cf ||
                cp in 0xac00..0xd7a3 ||
                cp in 0xf900..0xfaff ||
                cp in 0xfe10..0xfe6f ||
                cp in 0xff01..0xff60 ||
                cp in 0xffe0..0xffe6 ||
                cp in 0x1f300..0x1faff -> 2
            else -> 1
        }
    }
}
