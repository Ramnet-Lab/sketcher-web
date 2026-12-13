package bg.smartsketcher.kids

import bg.smartsketcher.kids.drawing.VectorShapeParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class VectorShapeParserTest {

    @Test
    fun parsesNestedTwoPointBoxWithoutIndexOutOfRange() {
        // Reproduces Gemini 2.5 Flash returning [[x1,y1],[x2,y2]] instead of [x1,y1,x2,y2]
        val shape = JSONObject("""{"type":"ellipse","box":[[40,30],[120,100]]}""")
        val box = VectorShapeParser.parseBox(shape)
        assertNotNull(box)
        assertEquals(40f, box!!.left, 0.01f)
        assertEquals(30f, box.top, 0.01f)
        assertEquals(120f, box.right, 0.01f)
        assertEquals(100f, box.bottom, 0.01f)
    }

    @Test
    fun parsesFlatBoxAndNormalizesInvertedCoordinates() {
        val shape = JSONObject("""{"type":"arc","box":[120,100,40,30]}""")
        val box = VectorShapeParser.parseBox(shape)
        assertNotNull(box)
        assertEquals(40f, box!!.left, 0.01f)
        assertEquals(30f, box.top, 0.01f)
        assertEquals(120f, box.right, 0.01f)
        assertEquals(100f, box.bottom, 0.01f)
    }

    @Test
    fun parsesCenterRadiusFallbackForCircle() {
        val shape = JSONObject("""{"type":"circle","cx":80,"cy":64,"r":20}""")
        val box = VectorShapeParser.parseBox(shape)
        assertNotNull(box)
        assertEquals(60f, box!!.left, 0.01f)
        assertEquals(44f, box.top, 0.01f)
        assertEquals(100f, box.right, 0.01f)
        assertEquals(84f, box.bottom, 0.01f)
    }

    @Test
    fun parsesNestedFlatAndObjectPoints() {
        val nested = VectorShapeParser.parsePoints(JSONArray("[[10,20],[30,40],[50,60]]"))
        assertEquals(3, nested.size)
        assertEquals(30f, nested[1].x, 0.01f)

        val flat = VectorShapeParser.parsePoints(JSONArray("[10,20,30,40]"))
        assertEquals(2, flat.size)
        assertEquals(40f, flat[1].y, 0.01f)

        val objs = VectorShapeParser.parsePoints(JSONArray("""[{"x":5,"y":15},{"x":25,"y":35}]"""))
        assertEquals(2, objs.size)
        assertEquals(25f, objs[1].x, 0.01f)
    }

    @Test
    fun stripsMarkdownCodeFencesAroundJson() {
        val fenced = "```json\n{\"title\":\"Тест\",\"steps\":[]}\n```"
        val extracted = VectorShapeParser.extractJsonObject(fenced)
        val obj = JSONObject(extracted)
        assertEquals("Тест", obj.getString("title"))
    }
}
