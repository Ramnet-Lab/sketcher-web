package bg.smartsketcher.kids.drawing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import bg.smartsketcher.kids.ble.SketcherProtocol
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

data class RenderedStep(
    val stepNumber: Int,
    val instructionBg: String,
    val bitmap: Bitmap,
    val instructionEn: String = instructionBg,
)

data class DrawingActivity(
    val id: String,
    val titleBg: String,
    val steps: List<RenderedStep>,
    val source: String = "offline",
    val titleEn: String = titleBg,
    val colorGuideBitmap: Bitmap? = null,
    val sourceSvg: String? = null,
    val sourceVectorJson: String? = null,
) {
    val thumbnail: Bitmap get() = steps.last().bitmap
    val hasColorGuide: Boolean
        get() = colorGuideBitmap != null || sourceSvg != null || sourceVectorJson != null
}

/**
 * Pure-Kotlin defensive parser for vector step JSON shapes (tolerates Gemini 2.5 Flash
 * schema quirks such as nested box [[x1,y1],[x2,y2]], flat points [x1,y1,x2,y2],
 * circle/rect aliases, cx/cy/r fields, and markdown code fences).
 */
object VectorShapeParser {
    data class BoxCoords(val left: Float, val top: Float, val right: Float, val bottom: Float)
    data class Point2D(val x: Float, val y: Float)

    fun extractJsonObject(raw: String): String {
        var cleaned = raw.removePrefix("\uFEFF").trim()
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (cleaned.endsWith("```")) {
                cleaned = cleaned.removeSuffix("```").trim()
            }
        }
        val firstBrace = cleaned.indexOf('{')
        val lastBrace = cleaned.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            cleaned = cleaned.substring(firstBrace, lastBrace + 1)
        }
        return cleaned
    }

    fun parseBox(sh: JSONObject): BoxCoords? {
        val boxArr = sh.optJSONArray("box")
        if (boxArr != null) {
            parseBoxArray(boxArr)?.let { return it }
        }
        // Fallback: cx, cy, rx/ry or r
        if (sh.has("cx") && sh.has("cy")) {
            val cx = sh.optDouble("cx", Double.NaN)
            val cy = sh.optDouble("cy", Double.NaN)
            val rx = sh.optDouble("rx", sh.optDouble("r", sh.optDouble("radius", Double.NaN)))
            val ry = sh.optDouble("ry", rx)
            if (!cx.isNaN() && !cy.isNaN() && !rx.isNaN() && !ry.isNaN()) {
                return normalizeBox(
                    (cx - rx).toFloat(),
                    (cy - ry).toFloat(),
                    (cx + rx).toFloat(),
                    (cy + ry).toFloat(),
                )
            }
        }
        // Fallback: center: [cx, cy], r / radius
        val centerArr = sh.optJSONArray("center")
        if (centerArr != null && centerArr.length() >= 2) {
            val cx = centerArr.optDouble(0, Double.NaN)
            val cy = centerArr.optDouble(1, Double.NaN)
            val rx = sh.optDouble("rx", sh.optDouble("r", sh.optDouble("radius", Double.NaN)))
            val ry = sh.optDouble("ry", rx)
            if (!cx.isNaN() && !cy.isNaN() && !rx.isNaN() && !ry.isNaN()) {
                return normalizeBox(
                    (cx - rx).toFloat(),
                    (cy - ry).toFloat(),
                    (cx + rx).toFloat(),
                    (cy + ry).toFloat(),
                )
            }
        }
        // Fallback: x, y, w/width, h/height
        if (sh.has("x") && sh.has("y")) {
            val x = sh.optDouble("x", Double.NaN)
            val y = sh.optDouble("y", Double.NaN)
            val w = sh.optDouble("w", sh.optDouble("width_px", Double.NaN))
            val h = sh.optDouble("h", sh.optDouble("height", Double.NaN))
            if (!x.isNaN() && !y.isNaN() && !w.isNaN() && !h.isNaN()) {
                return normalizeBox(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
            }
        }
        return null
    }

    fun parseBoxArray(arr: JSONArray): BoxCoords? {
        // Case 1: Standard flat [x1, y1, x2, y2]
        if (arr.length() >= 4) {
            val x1 = arr.optDouble(0, Double.NaN)
            val y1 = arr.optDouble(1, Double.NaN)
            val x2 = arr.optDouble(2, Double.NaN)
            val y2 = arr.optDouble(3, Double.NaN)
            if (!x1.isNaN() && !y1.isNaN() && !x2.isNaN() && !y2.isNaN()) {
                return normalizeBox(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
            }
        }
        // Case 2: Gemini nested pair [[x1, y1], [x2, y2]] (length 2 -> previously threw Index 2 out of range [0..2))
        if (arr.length() == 2) {
            val p1 = arr.optJSONArray(0)
            val p2 = arr.optJSONArray(1)
            if (p1 != null && p2 != null && p1.length() >= 2 && p2.length() >= 2) {
                val x1 = p1.optDouble(0, Double.NaN)
                val y1 = p1.optDouble(1, Double.NaN)
                val x2 = p2.optDouble(0, Double.NaN)
                val y2 = p2.optDouble(1, Double.NaN)
                if (!x1.isNaN() && !y1.isNaN() && !x2.isNaN() && !y2.isNaN()) {
                    return normalizeBox(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
                }
            }
            val o1 = arr.optJSONObject(0)
            val o2 = arr.optJSONObject(1)
            if (o1 != null && o2 != null) {
                val x1 = o1.optDouble("x", Double.NaN)
                val y1 = o1.optDouble("y", Double.NaN)
                val x2 = o2.optDouble("x", Double.NaN)
                val y2 = o2.optDouble("y", Double.NaN)
                if (!x1.isNaN() && !y1.isNaN() && !x2.isNaN() && !y2.isNaN()) {
                    return normalizeBox(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
                }
            }
        }
        return null
    }

    fun parsePoints(arr: JSONArray?): List<Point2D> {
        if (arr == null || arr.length() == 0) return emptyList()
        val first = arr.opt(0)
        // Case 1: Array of [x, y] arrays
        if (first is JSONArray) {
            val out = ArrayList<Point2D>(arr.length())
            for (i in 0 until arr.length()) {
                val pair = arr.optJSONArray(i) ?: continue
                if (pair.length() < 2) continue
                val x = pair.optDouble(0, Double.NaN)
                val y = pair.optDouble(1, Double.NaN)
                if (!x.isNaN() && !y.isNaN()) {
                    out.add(Point2D(x.toFloat(), y.toFloat()))
                }
            }
            return out
        }
        // Case 2: Array of {"x": ..., "y": ...} objects
        if (first is JSONObject) {
            val out = ArrayList<Point2D>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val x = obj.optDouble("x", Double.NaN)
                val y = obj.optDouble("y", Double.NaN)
                if (!x.isNaN() && !y.isNaN()) {
                    out.add(Point2D(x.toFloat(), y.toFloat()))
                }
            }
            return out
        }
        // Case 3: Flat numeric array [x1, y1, x2, y2, ...]
        if (first is Number && arr.length() >= 4) {
            val out = ArrayList<Point2D>(arr.length() / 2)
            var i = 0
            while (i + 1 < arr.length()) {
                val x = arr.optDouble(i, Double.NaN)
                val y = arr.optDouble(i + 1, Double.NaN)
                if (!x.isNaN() && !y.isNaN()) {
                    out.add(Point2D(x.toFloat(), y.toFloat()))
                }
                i += 2
            }
            return out
        }
        return emptyList()
    }

    private fun normalizeBox(x1: Float, y1: Float, x2: Float, y2: Float): BoxCoords {
        val left = min(x1, x2)
        val right = max(x1, x2)
        val top = min(y1, y2)
        val bottom = max(y1, y2)
        return BoxCoords(
            left = left,
            top = top,
            right = if (right - left < 0.5f) left + 1f else right,
            bottom = if (bottom - top < 0.5f) top + 1f else bottom,
        )
    }
}

/**
 * Renders our verified 160x128 vector step JSON format (ellipse, circle, arc, line, polygon, cubic, rect)
 * with 4x supersampling and two-tone step highlighting (black prior lines, bright red new step).
 */
object VectorStepRenderer {
    private const val SCALE = 4f
    private const val PRIOR_COLOR = Color.BLACK
    private val NEW_COLOR = Color.rgb(225, 20, 20)

    fun loadBundledDrawings(context: Context): List<DrawingActivity> {
        val assetDir = "drawings"
        val files = context.assets.list(assetDir)?.filter { it.endsWith(".json") }?.sorted() ?: return emptyList()
        val preferredOrder = listOf(
            "unicorn.json",
            "butterfly.json",
            "princess.json",
            "bunny.json",
            "flower.json",
            "cake.json",
            "rainbow.json",
            "cat.json",
            "house.json",
            "rocket.json",
        )
        val sorted = files.sortedWith(
            compareBy(
                { idx -> preferredOrder.indexOf(idx).let { if (it == -1) 999 else it } },
                { it },
            )
        )
        return sorted.mapNotNull { fileName ->
            runCatching {
                val raw = context.assets.open("$assetDir/$fileName").bufferedReader(Charsets.UTF_8).use { it.readText() }
                renderFromJson(
                    id = fileName.removeSuffix(".json"),
                    jsonText = raw,
                    highlightNew = true,
                    source = "bundled",
                )
            }.getOrNull()
        }
    }

    fun renderFromJson(
        id: String,
        jsonText: String,
        highlightNew: Boolean = true,
        source: String = "vector",
    ): DrawingActivity {
        val root = JSONObject(VectorShapeParser.extractJsonObject(jsonText))
        val title = root.optString("title", id).ifBlank { id }
        val titleEn = root.optString("title_en", title).ifBlank { title }
        val stepsArr = root.optJSONArray("steps") ?: throw IllegalArgumentException("Missing steps array")
        require(stepsArr.length() in 1..12) { "Expected 1..12 steps" }

        val parsedSteps = ArrayList<Triple<String, String, JSONArray>>(stepsArr.length())
        for (i in 0 until stepsArr.length()) {
            val st = stepsArr.optJSONObject(i) ?: continue
            val instrBg = st.optString("instruction", "Стъпка ${i + 1}").ifBlank { "Стъпка ${i + 1}" }
            val instrEn = st.optString("instruction_en", instrBg).ifBlank { instrBg }
            val shapes = st.optJSONArray("shapes") ?: JSONArray()
            if (shapes.length() > 0) {
                parsedSteps.add(Triple(instrBg, instrEn, shapes))
            }
        }
        require(parsedSteps.isNotEmpty()) { "No drawable steps found" }

        val rendered = ArrayList<RenderedStep>(parsedSteps.size)
        val hiW = (SketcherProtocol.WIDTH * SCALE).toInt()
        val hiH = (SketcherProtocol.HEIGHT * SCALE).toInt()

        for (stepIdx in parsedSteps.indices) {
            val hiBmp = Bitmap.createBitmap(hiW, hiH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(hiBmp)
            canvas.drawColor(Color.WHITE)

            for (prevIdx in 0 until stepIdx) {
                drawShapes(canvas, parsedSteps[prevIdx].third, PRIOR_COLOR)
            }
            val activeColor = if (highlightNew && stepIdx > 0) NEW_COLOR else PRIOR_COLOR
            drawShapes(canvas, parsedSteps[stepIdx].third, activeColor)

            val finalBmp = Bitmap.createScaledBitmap(
                hiBmp,
                SketcherProtocol.WIDTH,
                SketcherProtocol.HEIGHT,
                true,
            )
            hiBmp.recycle()

            rendered.add(
                RenderedStep(
                    stepNumber = stepIdx + 1,
                    instructionBg = parsedSteps[stepIdx].first,
                    instructionEn = parsedSteps[stepIdx].second,
                    bitmap = finalBmp,
                )
            )
        }

        val colorGuide = runCatching {
            renderColorGuideFromParsed(parsedSteps, ColorGuideTheme.ORIGINAL)
        }.getOrNull()

        return DrawingActivity(
            id = id,
            titleBg = title,
            titleEn = titleEn,
            steps = rendered,
            source = source,
            colorGuideBitmap = colorGuide,
            sourceVectorJson = jsonText,
        )
    }

    /**
     * Renders a cheerful full-color coloring guide for a vector JSON drawing using the chosen [theme].
     * Closed shapes receive soft pastel fills beneath crisp dark outlines so kids can color over paper!
     */
    fun renderColorGuideFromJson(
        jsonText: String,
        theme: ColorGuideTheme = ColorGuideTheme.ORIGINAL,
    ): Bitmap? {
        val root = runCatching { JSONObject(VectorShapeParser.extractJsonObject(jsonText)) }.getOrNull() ?: return null
        val stepsArr = root.optJSONArray("steps") ?: return null
        val parsedSteps = ArrayList<Triple<String, String, JSONArray>>(stepsArr.length())
        for (i in 0 until stepsArr.length()) {
            val st = stepsArr.optJSONObject(i) ?: continue
            val shapes = st.optJSONArray("shapes") ?: JSONArray()
            if (shapes.length() > 0) {
                parsedSteps.add(Triple("", "", shapes))
            }
        }
        if (parsedSteps.isEmpty()) return null
        return renderColorGuideFromParsed(parsedSteps, theme)
    }

    private fun renderColorGuideFromParsed(
        parsedSteps: List<Triple<String, String, JSONArray>>,
        theme: ColorGuideTheme,
    ): Bitmap {
        val hiW = (SketcherProtocol.WIDTH * SCALE).toInt()
        val hiH = (SketcherProtocol.HEIGHT * SCALE).toInt()
        val hiBmp = Bitmap.createBitmap(hiW, hiH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(hiBmp)
        canvas.drawColor(Color.WHITE)

        val outlineColor = 0xFF3A3542.toInt()
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = outlineColor
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        // Pass 1: Soft pastel fills for closed shapes (skipping tiny dots like eyes)
        var colorIdx = 0
        for ((stepIdx, entry) in parsedSteps.withIndex()) {
            val shapes = entry.third
            for (i in 0 until shapes.length()) {
                val sh = shapes.optJSONObject(i) ?: continue
                runCatching {
                    val kind = sh.optString("type", "").trim().lowercase()
                    val isExplicitFill = sh.optBoolean("fill", false)
                    val baseFill = ColorGuideMath.VECTOR_PASTEL_PALETTE[(stepIdx * 2 + colorIdx) % ColorGuideMath.VECTOR_PASTEL_PALETTE.size]
                    val themedFill = ColorGuideMath.applyTheme(baseFill, theme)

                    when (kind) {
                        "ellipse", "circle", "oval" -> {
                            val box = VectorShapeParser.parseBox(sh) ?: return@runCatching
                            val w = box.right - box.left
                            val h = box.bottom - box.top
                            if (!isExplicitFill && w >= 7f && h >= 7f) {
                                fillPaint.color = ColorGuideMath.withOpacity(themedFill, 0.78f)
                                canvas.drawOval(toRectF(box), fillPaint)
                                colorIdx++
                            }
                        }
                        "rect", "rectangle" -> {
                            val box = VectorShapeParser.parseBox(sh) ?: return@runCatching
                            val w = box.right - box.left
                            val h = box.bottom - box.top
                            val r = sh.optDouble("rx", 0.0).toFloat() * SCALE
                            if (!isExplicitFill && w >= 6f && h >= 6f) {
                                fillPaint.color = ColorGuideMath.withOpacity(themedFill, 0.78f)
                                canvas.drawRoundRect(toRectF(box), r, r, fillPaint)
                                colorIdx++
                            }
                        }
                        "polygon" -> {
                            val pts = VectorShapeParser.parsePoints(sh.optJSONArray("points"))
                            if (!isExplicitFill && pts.size >= 3) {
                                val path = Path()
                                path.moveTo(pts[0].x * SCALE, pts[0].y * SCALE)
                                for (k in 1 until pts.size) path.lineTo(pts[k].x * SCALE, pts[k].y * SCALE)
                                path.close()
                                fillPaint.color = ColorGuideMath.withOpacity(themedFill, 0.78f)
                                canvas.drawPath(path, fillPaint)
                                colorIdx++
                            }
                        }
                    }
                }
            }
        }

        // Pass 2: Crisp dark outlines (and explicit solid dots like eyes) on top
        for (entry in parsedSteps) {
            drawShapes(canvas, entry.third, outlineColor)
        }

        val finalBmp = Bitmap.createScaledBitmap(hiBmp, SketcherProtocol.WIDTH, SketcherProtocol.HEIGHT, true)
        hiBmp.recycle()
        return finalBmp
    }

    private fun drawShapes(canvas: Canvas, shapes: JSONArray, color: Int) {
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }

        for (i in 0 until shapes.length()) {
            val sh = shapes.optJSONObject(i) ?: continue
            runCatching {
                val kind = sh.optString("type", "").trim().lowercase()
                val widthPx = sh.optInt("width", 2).coerceIn(1, 5) * SCALE
                strokePaint.strokeWidth = widthPx

                when (kind) {
                    "ellipse", "circle", "oval" -> {
                        val box = VectorShapeParser.parseBox(sh) ?: return@runCatching
                        val rect = toRectF(box)
                        if (sh.optBoolean("fill", false)) {
                            canvas.drawOval(rect, fillPaint)
                        } else {
                            canvas.drawOval(rect, strokePaint)
                        }
                    }
                    "rect", "rectangle" -> {
                        val box = VectorShapeParser.parseBox(sh) ?: return@runCatching
                        val rect = toRectF(box)
                        val r = sh.optDouble("rx", 0.0).toFloat() * SCALE
                        if (sh.optBoolean("fill", false)) {
                            canvas.drawRoundRect(rect, r, r, fillPaint)
                        } else {
                            canvas.drawRoundRect(rect, r, r, strokePaint)
                        }
                    }
                    "arc" -> {
                        val box = VectorShapeParser.parseBox(sh) ?: return@runCatching
                        val rect = toRectF(box)
                        val start = sh.optDouble("start", sh.optDouble("startAngle", 0.0)).toFloat()
                        val end = sh.optDouble("end", sh.optDouble("endAngle", 180.0)).toFloat()
                        var sweep = end - start
                        if (sweep <= 0f) sweep += 360f
                        canvas.drawArc(rect, start, sweep, false, strokePaint)
                    }
                    "line", "polyline", "polygon" -> {
                        val pts = VectorShapeParser.parsePoints(sh.optJSONArray("points"))
                        if (pts.size >= 2) {
                            val path = Path()
                            path.moveTo(pts[0].x * SCALE, pts[0].y * SCALE)
                            for (k in 1 until pts.size) {
                                path.lineTo(pts[k].x * SCALE, pts[k].y * SCALE)
                            }
                            if (kind == "polygon") {
                                path.close()
                                if (sh.optBoolean("fill", false)) {
                                    canvas.drawPath(path, fillPaint)
                                    return@runCatching
                                }
                            }
                            canvas.drawPath(path, strokePaint)
                        }
                    }
                    "cubic", "bezier", "curve", "quadratic", "quad" -> {
                        val pts = VectorShapeParser.parsePoints(sh.optJSONArray("points"))
                        when {
                            pts.size >= 4 -> {
                                val path = Path()
                                path.moveTo(pts[0].x * SCALE, pts[0].y * SCALE)
                                var idx = 1
                                while (idx + 2 < pts.size) {
                                    path.cubicTo(
                                        pts[idx].x * SCALE, pts[idx].y * SCALE,
                                        pts[idx + 1].x * SCALE, pts[idx + 1].y * SCALE,
                                        pts[idx + 2].x * SCALE, pts[idx + 2].y * SCALE,
                                    )
                                    idx += 3
                                }
                                canvas.drawPath(path, strokePaint)
                            }
                            pts.size == 3 -> {
                                val path = Path()
                                path.moveTo(pts[0].x * SCALE, pts[0].y * SCALE)
                                path.quadTo(
                                    pts[1].x * SCALE, pts[1].y * SCALE,
                                    pts[2].x * SCALE, pts[2].y * SCALE,
                                )
                                canvas.drawPath(path, strokePaint)
                            }
                            pts.size == 2 -> {
                                canvas.drawLine(
                                    pts[0].x * SCALE, pts[0].y * SCALE,
                                    pts[1].x * SCALE, pts[1].y * SCALE,
                                    strokePaint,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun toRectF(box: VectorShapeParser.BoxCoords): RectF = RectF(
        box.left * SCALE,
        box.top * SCALE,
        box.right * SCALE,
        box.bottom * SCALE,
    )
}
