package bg.smartsketcher.kids

import bg.smartsketcher.kids.drawing.ColorGuideMath
import bg.smartsketcher.kids.drawing.ColorGuideTheme
import bg.smartsketcher.kids.drawing.LetterTracingSpec
import bg.smartsketcher.kids.drawing.SurprisePicker
import bg.smartsketcher.kids.drawing.TracingBorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class V05FeaturesTest {

    @Test
    fun colorGuideParsesHexAndPreservesOutlinesAndWhite() {
        assertEquals(0xFFF6C945.toInt(), ColorGuideMath.parseSvgColor("#F6C945"))
        assertEquals(0xFFFFFFFF.toInt(), ColorGuideMath.parseSvgColor("#fff"))
        assertEquals(0xFF4B4453.toInt(), ColorGuideMath.parseSvgColor("#4B4453"))
        assertNull(ColorGuideMath.parseSvgColor("none"))
        assertNull(ColorGuideMath.parseSvgColor("transparent"))

        val outline = 0xFF4B4453.toInt()
        val white = 0xFFFFFFFF.toInt()
        val yellow = 0xFFF6C945.toInt()

        for (theme in ColorGuideTheme.entries) {
            assertEquals("Outline must remain crisp for $theme", outline, ColorGuideMath.applyTheme(outline, theme))
            assertEquals("White must remain pure for $theme", white, ColorGuideMath.applyTheme(white, theme))
        }

        // Chromatic colors should shift noticeably between distinct themes
        val oceanYellow = ColorGuideMath.applyTheme(yellow, ColorGuideTheme.OCEAN)
        val pinkYellow = ColorGuideMath.applyTheme(yellow, ColorGuideTheme.PINK_MAGIC)
        assertNotEquals(oceanYellow, pinkYellow)
        assertNotEquals(yellow, oceanYellow)
        assertEquals(0xFF, (oceanYellow ushr 24) and 0xFF)
    }

    @Test
    fun letterTracingSanitizesAndBuildsProgressiveStepsWithBorder() {
        assertEquals(30, LetterTracingSpec.CYRILLIC_ALPHABET.size)
        assertEquals(26, LetterTracingSpec.LATIN_ALPHABET.size)
        assertEquals(10, LetterTracingSpec.DIGITS.size)

        assertEquals("МАЯ", LetterTracingSpec.sanitizeText("  мая!!!  "))
        assertEquals("А Б", LetterTracingSpec.sanitizeText("а   б"))
        assertEquals("ABCDEFGHIJ", LetterTracingSpec.sanitizeText("abcdefghijklmno", maxChars = 10))

        val plan = LetterTracingSpec.buildStepPlan("МАЯ", TracingBorder.CROWN)
        assertEquals(4, plan.size)
        assertEquals(0, plan[0].highlightCharIndex)
        assertEquals(1, plan[1].highlightCharIndex)
        assertEquals(2, plan[2].highlightCharIndex)
        assertFalse(plan[2].includeBorder)
        assertEquals(-1, plan[3].highlightCharIndex)
        assertTrue(plan[3].includeBorder)
        assertTrue(plan[3].highlightBorder)
        assertTrue(plan[0].instructionBg.contains("М"))
        assertTrue(plan[0].instructionEn.contains("M") || plan[0].instructionEn.contains("М"))

        val withSpace = LetterTracingSpec.buildStepPlan("A B", TracingBorder.NONE)
        assertEquals(2, withSpace.size)
        assertEquals(0, withSpace[0].highlightCharIndex)
        assertEquals(2, withSpace[1].highlightCharIndex)
    }

    @Test
    fun surprisePickerAvoidsBackToBackRepeatsAndFallsBackToFullCatalog() {
        val all = listOf("a", "b", "c", "d")
        val cat = listOf("a", "b")
        val rng = Random(42)
        var last: String? = null

        repeat(40) {
            val next = SurprisePicker.pickNext(cat, all, last, idOf = { it }, random = rng)
            assertNotNull(next)
            assertTrue(next in cat)
            assertNotEquals(last, next)
            last = next
        }

        // Empty or 1-item category falls back to the full catalog
        val fallback = SurprisePicker.pickNext(listOf("only"), all, "only", idOf = { it }, random = Random(7))
        assertNotNull(fallback)
        assertTrue(fallback in all)
        assertNotEquals("only", fallback)
    }
}
