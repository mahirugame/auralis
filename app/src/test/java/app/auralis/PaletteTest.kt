package app.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class PaletteTest {
    private fun lum(c: Long): Double {
        fun ch(s: Int): Double { val v = ((c shr s) and 255) / 255.0; return if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }
    private fun ok(fg: Long, bg: Long) = (maxOf(lum(fg), lum(bg)) + 0.05) / (minOf(lum(fg), lum(bg)) + 0.05) >= 4.5

    @Test fun textIsReadableOnEveryLayer() {
        for (bg in listOf(Palette.BG, Palette.LOW, Palette.CONTAINER, Palette.HIGH, Palette.HIGHEST))
            for (fg in listOf(Palette.TEXT, Palette.SUBTEXT, Palette.PRIMARY, Palette.SUCCESS, Palette.WARNING, Palette.ERROR))
                assertEquals(true, ok(fg, bg))
    }
    @Test fun selectionAndButtonsAreReadable() {
        assertEquals(true, ok(Palette.ON_SELECTED, Palette.SELECTED)); assertEquals(true, ok(Palette.ON_PRIMARY, Palette.PRIMARY))
    }
}
