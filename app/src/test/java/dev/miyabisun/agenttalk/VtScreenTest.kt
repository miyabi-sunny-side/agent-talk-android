package dev.miyabisun.agenttalk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class VtScreenTest {
    @Test
    fun appliesBase64FullFrameWithSgrColorsAndCursorMoves() {
        val screen = VtScreen(20, 4)
        val raw = "\u001b[1;32mOK\u001b[0m\u001b[2;3H日本語"
        val b64 = Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
        screen.applyFrame(VtFrame(full = true, width = 20, height = 4, bytesBase64 = b64))

        val lines = screen.toLines()
        assertEquals(4, lines.size)
        assertEquals("OK", lines[0][0].text)
        assertTrue(lines[0][0].bold)
        assertEquals(VtScreen.PALETTE[2], lines[0][0].fg)

        val row2 = lines[1].joinToString("") { it.text }
        assertTrue(row2.startsWith("  日本語"))
    }

    @Test
    fun handlesTrueColorAnd256ColorSgrAndEraseLine() {
        val screen = VtScreen(16, 2)
        screen.feed("\u001b[38;2;10;20;30mABC\u001b[48;5;196mDE\u001b[0m")
        val firstLine = screen.toLines()[0]
        assertEquals("ABC", firstLine[0].text)
        assertEquals((0xFF shl 24) or (10 shl 16) or (20 shl 8) or 30, firstLine[0].fg)
        assertEquals("DE", firstLine[1].text)
        assertTrue(firstLine[1].bg != null)

        screen.feed("\u001b[1;2H\u001b[K")
        val afterErase = screen.toLines()[0].joinToString("") { it.text }.trimEnd()
        assertEquals("A", afterErase)
    }

    @Test
    fun parseAnsiSplitsStyledLines() {
        val lines = VtScreen.parseAnsi("\u001b[31mERR\u001b[0m\nline2\n")
        assertEquals(2, lines.size)
        assertEquals("ERR", lines[0][0].text)
        assertEquals(VtScreen.PALETTE[1], lines[0][0].fg)
        assertEquals("line2", lines[1][0].text)
    }
}
