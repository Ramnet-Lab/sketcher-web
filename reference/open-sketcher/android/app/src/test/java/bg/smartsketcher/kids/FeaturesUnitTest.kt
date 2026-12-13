package bg.smartsketcher.kids

import bg.smartsketcher.kids.drawing.FrameTransform
import bg.smartsketcher.kids.drawing.WorksheetGridMath
import bg.smartsketcher.kids.ui.AppLanguage
import bg.smartsketcher.kids.ui.AppStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeaturesUnitTest {

    @Test
    fun frameTransformClampsZoomAndWrapsRotation() {
        var t = FrameTransform()
        assertTrue(t.isIdentity)

        repeat(10) { t = t.zoomedIn() }
        assertEquals(FrameTransform.MAX_SCALE, t.scale, 0.001f)
        assertFalse(t.isIdentity)

        repeat(20) { t = t.zoomedOut() }
        assertEquals(FrameTransform.MIN_SCALE, t.scale, 0.001f)

        t = t.rotatedCw().rotatedCw().rotatedCw().rotatedCw()
        assertEquals(0, t.rotationDeg)
        assertTrue(t.reset().isIdentity)
    }

    @Test
    fun worksheetGridMathSplitsBordered2x3Grid() {
        val w = 400
        val h = 600
        val rowDark = FloatArray(h)
        val colDark = FloatArray(w)
        // Horizontal borders at y=60, 230, 400, 570
        for (y in listOf(60, 230, 400, 570)) rowDark[y] = 0.85f
        // Vertical borders at x=20, 200, 380
        for (x in listOf(20, 200, 380)) colDark[x] = 0.85f

        val panels = WorksheetGridMath.computePanelsFromLineDensity(w, h, rowDark, colDark)
        assertEquals(6, panels.size)
        assertEquals(21, panels[0].left)
        assertEquals(61, panels[0].top)
        assertEquals(200, panels[0].right)
        assertEquals(230, panels[0].bottom)
    }

    @Test
    fun bilingualStringsProvideDistinctEnglishAndBulgarianLabels() {
        val bg = AppStrings.forLang(AppLanguage.BG)
        val en = AppStrings.forLang(AppLanguage.EN)
        assertEquals("Рисувай с мен", bg.appTitle)
        assertEquals("Open Sketcher", en.appTitle)
        assertEquals("🐾 Animals", AppStrings.pastelkiCategoryEn("zwierzeta", "🐾 Животни"))
        assertEquals("bg-BG", AppLanguage.BG.localeTag)
        assertEquals("en-US", AppLanguage.EN.localeTag)
    }
}
