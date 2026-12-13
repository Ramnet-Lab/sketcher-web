package bg.smartsketcher.kids.drawing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import bg.smartsketcher.kids.ble.SketcherProtocol
import bg.smartsketcher.kids.ui.AppLanguage
import bg.smartsketcher.kids.ui.AppStrings
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader

data class CatalogItem(
    val id: String,
    val titleBg: String,
    val categoryBg: String,
    val kind: Kind,
    val assetPath: String? = null,
    val customDirId: String? = null,
    val titleEn: String = titleBg,
    val categoryEn: String = categoryBg,
) {
    enum class Kind { BUNDLED_VECTOR, PASTELKI_SVG, CUSTOM_LOCAL }

    fun displayTitle(lang: AppLanguage): String = if (lang == AppLanguage.BG) titleBg else titleEn
    fun displayCategory(lang: AppLanguage): String = if (lang == AppLanguage.BG) categoryBg else categoryEn
}

/**
 * Pure-Kotlin renderer for MIT-licensed Pastelki SVGs (viewBox="0 0 100 100") with
 * semantic pk-* group IDs, white-fill occlusion in original painter's order, and
 * 4-step two-tone Bulgarian tracing generation.
 */
object PastelkiSvgRenderer {
    private const val SCALE = 4f
    private const val BOX_SIZE = 116f
    private const val OFFSET_X = (SketcherProtocol.WIDTH - BOX_SIZE) / 2f
    private const val OFFSET_Y = (SketcherProtocol.HEIGHT - BOX_SIZE) / 2f
    private const val PRIOR_COLOR = Color.BLACK
    private val NEW_COLOR = Color.rgb(225, 20, 20)

    private val TOKEN_REGEX = Regex("""[MmLlHhVvCcQqSsTtAaZz]|[-+]?(?:\d*\.\d+|\d+)(?:[eE][-+]?\d+)?""")
    private val NUM_REGEX = Regex("""[-+]?(?:\d*\.\d+|\d+)""")

    private val thumbCache = LruCache<String, Bitmap>(160)

    private data class SvgNode(
        val tag: String,
        val attrs: Map<String, String>,
        val bucket: String,
    )

    fun loadCatalog(context: Context): List<CatalogItem> {
        val raw = runCatching {
            context.assets.open("pastelki/catalog_bg.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return emptyList()

        val root = JSONObject(raw)
        val arr = root.getJSONArray("items")
        val out = ArrayList<CatalogItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val catId = o.optString("category_id", "")
            val catBg = o.getString("category_bg")
            val rawEn = o.optString("en", "").trim()
            val titleEn = if (rawEn.isNotEmpty()) {
                rawEn.replaceFirstChar { it.uppercase() }
            } else {
                o.getString("title_bg")
            }
            out.add(
                CatalogItem(
                    id = o.getString("id"),
                    titleBg = o.getString("title_bg"),
                    titleEn = titleEn,
                    categoryBg = catBg,
                    categoryEn = AppStrings.pastelkiCategoryEn(catId, catBg),
                    kind = CatalogItem.Kind.PASTELKI_SVG,
                    assetPath = "pastelki/${o.getString("svg")}",
                )
            )
        }
        return out
    }

    fun getOrRenderThumbnail(context: Context, item: CatalogItem): Bitmap? {
        thumbCache.get(item.id)?.let { return it }
        val path = item.assetPath ?: return null
        val svgText = runCatching {
            context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return null
        val bmp = renderFinalThumbnailFromSvg(svgText)
        thumbCache.put(item.id, bmp)
        return bmp
    }

    fun renderThumbnailFromSvgString(cacheKey: String, svgText: String): Bitmap {
        thumbCache.get(cacheKey)?.let { return it }
        val bmp = renderFinalThumbnailFromSvg(svgText)
        thumbCache.put(cacheKey, bmp)
        return bmp
    }

    fun renderActivityFromAsset(context: Context, item: CatalogItem, highlightNew: Boolean = true): DrawingActivity {
        val path = requireNotNull(item.assetPath) { "Missing SVG asset path" }
        val svgText = context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return renderActivityFromSvg(
            id = item.id,
            titleBg = item.titleBg,
            svgText = svgText,
            highlightNew = highlightNew,
            source = "pastelki",
            titleEn = item.titleEn,
        )
    }

    fun renderActivityFromSvg(
        id: String,
        titleBg: String,
        svgText: String,
        highlightNew: Boolean = true,
        source: String = "pastelki",
        titleEn: String = titleBg,
    ): DrawingActivity {
        val nodes = parseSvgNodes(svgText)
        val bucketOrder = listOf(
            Triple("base", "Нарисувай основната форма.", "Draw the main shape."),
            Triple("head", "Добави главичката.", "Add the head."),
            Triple("parts", "Добави крилцата, лапичките или частите.", "Add the wings, paws, or extra parts."),
            Triple("face", "Нарисувай очичките, усмивката и детайлите!", "Draw the eyes, smile, and details!"),
        )
        val activeBuckets = bucketOrder.filter { (b, _, _) -> nodes.any { it.bucket == b } }
        val effectiveSteps = if (activeBuckets.isEmpty()) {
            listOf(Triple("base", "Прерисувай картинката.", "Trace the picture."))
        } else {
            activeBuckets
        }

        val hiW = (SketcherProtocol.WIDTH * SCALE).toInt()
        val hiH = (SketcherProtocol.HEIGHT * SCALE).toInt()
        val steps = ArrayList<RenderedStep>(effectiveSteps.size)

        for (idx in effectiveSteps.indices) {
            val included = effectiveSteps.take(idx + 1).map { it.first }.toSet()
            val curBucket = effectiveSteps[idx].first
            val hiBmp = Bitmap.createBitmap(hiW, hiH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(hiBmp)
            canvas.drawColor(Color.WHITE)

            for (node in nodes) {
                if (node.bucket !in included) continue
                val color = if (highlightNew && idx > 0 && node.bucket == curBucket) NEW_COLOR else PRIOR_COLOR
                drawNode(canvas, node, color)
            }

            val bmp = Bitmap.createScaledBitmap(hiBmp, SketcherProtocol.WIDTH, SketcherProtocol.HEIGHT, true)
            hiBmp.recycle()
            steps.add(
                RenderedStep(
                    stepNumber = idx + 1,
                    instructionBg = effectiveSteps[idx].second,
                    instructionEn = effectiveSteps[idx].third,
                    bitmap = bmp,
                )
            )
        }

        val colorGuide = runCatching {
            renderColorGuideFromSvg(svgText, ColorGuideTheme.ORIGINAL)
        }.getOrNull()

        return DrawingActivity(
            id = id,
            titleBg = titleBg,
            titleEn = titleEn,
            steps = steps,
            source = source,
            colorGuideBitmap = colorGuide,
            sourceSvg = svgText,
        )
    }

    /**
     * Renders the authentic full-color "Magic Coloring Guide" for a Pastelki / custom SVG
     * (all original fills, rosy cheeks, shines, white highlights, and dark outlines) transformed
     * with the selected [theme] for vivid projection onto paper.
     */
    fun renderColorGuideFromSvg(
        svgText: String,
        theme: ColorGuideTheme = ColorGuideTheme.ORIGINAL,
    ): Bitmap {
        val nodes = parseSvgNodes(svgText, includeDecorativeForColor = true)
        val hiW = (SketcherProtocol.WIDTH * SCALE).toInt()
        val hiH = (SketcherProtocol.HEIGHT * SCALE).toInt()
        val hiBmp = Bitmap.createBitmap(hiW, hiH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(hiBmp)
        canvas.drawColor(Color.WHITE)

        for (node in nodes) {
            drawColorNode(canvas, node, theme, renderScale = SCALE)
        }

        val bmp = Bitmap.createScaledBitmap(hiBmp, SketcherProtocol.WIDTH, SketcherProtocol.HEIGHT, true)
        hiBmp.recycle()
        return bmp
    }

    private fun renderFinalThumbnailFromSvg(svgText: String): Bitmap {
        val nodes = parseSvgNodes(svgText)
        val scale = 2f
        val hiW = (SketcherProtocol.WIDTH * scale).toInt()
        val hiH = (SketcherProtocol.HEIGHT * scale).toInt()
        val hiBmp = Bitmap.createBitmap(hiW, hiH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(hiBmp)
        canvas.drawColor(Color.WHITE)
        for (node in nodes) {
            drawNode(canvas, node, PRIOR_COLOR, renderScale = scale)
        }
        val bmp = Bitmap.createScaledBitmap(hiBmp, SketcherProtocol.WIDTH, SketcherProtocol.HEIGHT, true)
        hiBmp.recycle()
        return bmp
    }

    private fun parseSvgNodes(svgText: String, includeDecorativeForColor: Boolean = false): List<SvgNode> {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(StringReader(svgText))

        val primitiveTags = setOf("path", "circle", "ellipse", "rect", "line", "polygon", "polyline")
        val idStack = ArrayDeque<String>()
        val result = ArrayList<SvgNode>()
        var nonRenderDepth = 0

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.lowercase().substringAfter(':')
                    if (tag in setOf("defs", "clippath", "mask", "symbol")) {
                        nonRenderDepth++
                    }
                    val attrs = HashMap<String, String>(parser.attributeCount)
                    for (i in 0 until parser.attributeCount) {
                        attrs[parser.getAttributeName(i).lowercase()] = parser.getAttributeValue(i)
                    }
                    val id = attrs["id"].orEmpty()
                    idStack.addLast(id)
                    if (nonRenderDepth == 0 && tag in primitiveTags) {
                        if (includeDecorativeForColor) {
                            result.add(SvgNode(tag, attrs, "color"))
                        } else {
                            val bucket = classifyBucket(idStack, attrs)
                            if (bucket != "skip") {
                                result.add(SvgNode(tag, attrs, bucket))
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name.lowercase().substringAfter(':')
                    if (tag in setOf("defs", "clippath", "mask", "symbol") && nonRenderDepth > 0) {
                        nonRenderDepth--
                    }
                    if (idStack.isNotEmpty()) idStack.removeLast()
                }
            }
            event = parser.next()
        }
        return result
    }

    private fun classifyBucket(idStack: Collection<String>, attrs: Map<String, String>): String {
        val joined = idStack.filter { it.isNotEmpty() }.joinToString(" ").lowercase()
        val opacity = attrs["opacity"]?.toFloatOrNull() ?: 1f
        val fill = attrs["fill"]?.trim()?.lowercase().orEmpty()
        val stroke = attrs["stroke"]?.trim()?.lowercase().orEmpty()

        if (opacity < 0.85f && stroke.isEmpty()) return "skip"
        if (fill in setOf("#ffffff", "#fff", "white", "#faf7f0") && stroke.isEmpty()) {
            if ("eye" in joined) {
                val r = attrs["r"]?.toFloatOrNull() ?: 0f
                return if (r < 1.8f) "skip" else "face"
            }
            return "skip"
        }

        if (listOf("eye", "mouth", "nose", "cheek", "brow").any { it in joined }) return "face"
        if (listOf("arm", "wing", "leg", "tail", "fin", "wheel", "horn").any { it in joined }) return "parts"
        if (listOf("head", "ear", "hair", "hat", "crown").any { it in joined }) return "head"
        return "base"
    }

    private fun toPxX(x: Float, renderScale: Float): Float = (OFFSET_X + (x / 100f) * BOX_SIZE) * renderScale
    private fun toPxY(y: Float, renderScale: Float): Float = (OFFSET_Y + (y / 100f) * BOX_SIZE) * renderScale

    private fun drawColorNode(
        canvas: Canvas,
        node: SvgNode,
        theme: ColorGuideTheme,
        renderScale: Float = SCALE,
    ) {
        val attrs = node.attrs
        val opacity = attrs["opacity"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
        val fillOpacity = (attrs["fill-opacity"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f) * opacity
        val strokeOpacity = (attrs["stroke-opacity"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f) * opacity

        val parsedFill = ColorGuideMath.parseSvgColor(attrs["fill"])
        val parsedStroke = ColorGuideMath.parseSvgColor(attrs["stroke"])
        val swRaw = attrs["stroke-width"]?.toFloatOrNull() ?: 3f
        val strokeWidth = (swRaw * 0.65f).coerceIn(1.2f, 3.8f) * renderScale

        val fillPaint = parsedFill?.let { base ->
            val themed = ColorGuideMath.applyTheme(base, theme)
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ColorGuideMath.withOpacity(themed, fillOpacity)
                style = Paint.Style.FILL
            }
        }
        val strokePaint = parsedStroke?.let { base ->
            val themed = ColorGuideMath.applyTheme(base, theme)
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ColorGuideMath.withOpacity(themed, strokeOpacity)
                style = Paint.Style.STROKE
                this.strokeWidth = strokeWidth
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
        }
        if (fillPaint == null && strokePaint == null) return

        when (node.tag) {
            "circle" -> {
                val cx = attrs["cx"]?.toFloatOrNull() ?: 0f
                val cy = attrs["cy"]?.toFloatOrNull() ?: 0f
                val r = attrs["r"]?.toFloatOrNull() ?: return
                if (r <= 0f) return
                val rect = RectF(
                    toPxX(cx - r, renderScale),
                    toPxY(cy - r, renderScale),
                    toPxX(cx + r, renderScale),
                    toPxY(cy + r, renderScale),
                )
                fillPaint?.let { canvas.drawOval(rect, it) }
                strokePaint?.let { canvas.drawOval(rect, it) }
            }
            "ellipse" -> {
                val cx = attrs["cx"]?.toFloatOrNull() ?: 0f
                val cy = attrs["cy"]?.toFloatOrNull() ?: 0f
                val rx = attrs["rx"]?.toFloatOrNull() ?: return
                val ry = attrs["ry"]?.toFloatOrNull() ?: return
                if (rx <= 0f || ry <= 0f) return
                val rect = RectF(
                    toPxX(cx - rx, renderScale),
                    toPxY(cy - ry, renderScale),
                    toPxX(cx + rx, renderScale),
                    toPxY(cy + ry, renderScale),
                )
                fillPaint?.let { canvas.drawOval(rect, it) }
                strokePaint?.let { canvas.drawOval(rect, it) }
            }
            "rect" -> {
                val x = attrs["x"]?.toFloatOrNull() ?: 0f
                val y = attrs["y"]?.toFloatOrNull() ?: 0f
                val w = attrs["width"]?.toFloatOrNull() ?: return
                val h = attrs["height"]?.toFloatOrNull() ?: return
                val rx = attrs["rx"]?.toFloatOrNull() ?: 0f
                val rect = RectF(
                    toPxX(x, renderScale),
                    toPxY(y, renderScale),
                    toPxX(x + w, renderScale),
                    toPxY(y + h, renderScale),
                )
                val rPx = (rx / 100f) * BOX_SIZE * renderScale
                fillPaint?.let { canvas.drawRoundRect(rect, rPx, rPx, it) }
                strokePaint?.let { canvas.drawRoundRect(rect, rPx, rPx, it) }
            }
            "line" -> {
                val x1 = attrs["x1"]?.toFloatOrNull() ?: 0f
                val y1 = attrs["y1"]?.toFloatOrNull() ?: 0f
                val x2 = attrs["x2"]?.toFloatOrNull() ?: 0f
                val y2 = attrs["y2"]?.toFloatOrNull() ?: 0f
                strokePaint?.let {
                    canvas.drawLine(
                        toPxX(x1, renderScale),
                        toPxY(y1, renderScale),
                        toPxX(x2, renderScale),
                        toPxY(y2, renderScale),
                        it,
                    )
                }
            }
            "polygon", "polyline" -> {
                val nums = NUM_REGEX.findAll(attrs["points"].orEmpty()).map { it.value.toFloat() }.toList()
                if (nums.size >= 4) {
                    val path = Path()
                    path.moveTo(toPxX(nums[0], renderScale), toPxY(nums[1], renderScale))
                    var i = 2
                    while (i + 1 < nums.size) {
                        path.lineTo(toPxX(nums[i], renderScale), toPxY(nums[i + 1], renderScale))
                        i += 2
                    }
                    if (node.tag == "polygon") path.close()
                    fillPaint?.let { canvas.drawPath(path, it) }
                    strokePaint?.let { canvas.drawPath(path, it) }
                }
            }
            "path" -> {
                val d = attrs["d"].orEmpty()
                val path = buildAndroidPath(d, renderScale)
                fillPaint?.let { canvas.drawPath(path, it) }
                strokePaint?.let { canvas.drawPath(path, it) }
            }
        }
    }

    private fun drawNode(canvas: Canvas, node: SvgNode, color: Int, renderScale: Float = SCALE) {
        val attrs = node.attrs
        val fillAttr = attrs["fill"]?.trim()?.lowercase().orEmpty()
        val strokeAttr = attrs["stroke"]?.trim()?.lowercase().orEmpty()
        val swRaw = attrs["stroke-width"]?.toFloatOrNull() ?: 3f
        val strokeWidth = (swRaw * 0.55f).coerceIn(1.2f, 3f) * renderScale
        val hasOpaqueFill = fillAttr.isNotEmpty() && fillAttr != "none" && fillAttr != "transparent"

        val whiteFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Color.WHITE
            style = Paint.Style.FILL
        }
        val colorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        when (node.tag) {
            "circle" -> {
                val cx = attrs["cx"]?.toFloatOrNull() ?: 0f
                val cy = attrs["cy"]?.toFloatOrNull() ?: 0f
                val r = attrs["r"]?.toFloatOrNull() ?: return
                if (r <= 0f) return
                val rect = RectF(
                    toPxX(cx - r, renderScale),
                    toPxY(cy - r, renderScale),
                    toPxX(cx + r, renderScale),
                    toPxY(cy + r, renderScale),
                )
                val isPupil = r <= 3.1f && strokeAttr.isEmpty() &&
                    fillAttr !in setOf("", "none", "#ffffff", "#fff", "#faf7f0")
                if (isPupil) {
                    canvas.drawOval(rect, colorFillPaint)
                } else {
                    if (hasOpaqueFill) canvas.drawOval(rect, whiteFillPaint)
                    canvas.drawOval(rect, strokePaint)
                }
            }
            "ellipse" -> {
                val cx = attrs["cx"]?.toFloatOrNull() ?: 0f
                val cy = attrs["cy"]?.toFloatOrNull() ?: 0f
                val rx = attrs["rx"]?.toFloatOrNull() ?: return
                val ry = attrs["ry"]?.toFloatOrNull() ?: return
                if (rx <= 0f || ry <= 0f) return
                val rect = RectF(
                    toPxX(cx - rx, renderScale),
                    toPxY(cy - ry, renderScale),
                    toPxX(cx + rx, renderScale),
                    toPxY(cy + ry, renderScale),
                )
                if (hasOpaqueFill) canvas.drawOval(rect, whiteFillPaint)
                canvas.drawOval(rect, strokePaint)
            }
            "rect" -> {
                val x = attrs["x"]?.toFloatOrNull() ?: 0f
                val y = attrs["y"]?.toFloatOrNull() ?: 0f
                val w = attrs["width"]?.toFloatOrNull() ?: return
                val h = attrs["height"]?.toFloatOrNull() ?: return
                val rx = attrs["rx"]?.toFloatOrNull() ?: 0f
                val rect = RectF(
                    toPxX(x, renderScale),
                    toPxY(y, renderScale),
                    toPxX(x + w, renderScale),
                    toPxY(y + h, renderScale),
                )
                val rPx = (rx / 100f) * BOX_SIZE * renderScale
                if (hasOpaqueFill) canvas.drawRoundRect(rect, rPx, rPx, whiteFillPaint)
                canvas.drawRoundRect(rect, rPx, rPx, strokePaint)
            }
            "line" -> {
                val x1 = attrs["x1"]?.toFloatOrNull() ?: 0f
                val y1 = attrs["y1"]?.toFloatOrNull() ?: 0f
                val x2 = attrs["x2"]?.toFloatOrNull() ?: 0f
                val y2 = attrs["y2"]?.toFloatOrNull() ?: 0f
                canvas.drawLine(
                    toPxX(x1, renderScale),
                    toPxY(y1, renderScale),
                    toPxX(x2, renderScale),
                    toPxY(y2, renderScale),
                    strokePaint,
                )
            }
            "polygon", "polyline" -> {
                val nums = NUM_REGEX.findAll(attrs["points"].orEmpty()).map { it.value.toFloat() }.toList()
                if (nums.size >= 4) {
                    val path = Path()
                    path.moveTo(toPxX(nums[0], renderScale), toPxY(nums[1], renderScale))
                    var i = 2
                    while (i + 1 < nums.size) {
                        path.lineTo(toPxX(nums[i], renderScale), toPxY(nums[i + 1], renderScale))
                        i += 2
                    }
                    if (node.tag == "polygon") {
                        path.close()
                        if (hasOpaqueFill) canvas.drawPath(path, whiteFillPaint)
                    }
                    canvas.drawPath(path, strokePaint)
                }
            }
            "path" -> {
                val d = attrs["d"].orEmpty()
                val path = buildAndroidPath(d, renderScale)
                if (hasOpaqueFill && ("z" in d.lowercase())) {
                    canvas.drawPath(path, whiteFillPaint)
                }
                canvas.drawPath(path, strokePaint)
            }
        }
    }

    private fun buildAndroidPath(d: String, renderScale: Float): Path {
        val tokens = TOKEN_REGEX.findAll(d).map { it.value }.toList()
        val path = Path()
        var i = 0
        var cmd = ""
        var cx = 0f
        var cy = 0f
        var sx = 0f
        var sy = 0f
        var lastCtrlX = 0f
        var lastCtrlY = 0f
        var hasLastCtrl = false

        fun isCmd(s: String) = s.length == 1 && s[0].isLetter()
        fun nextF(): Float = tokens[i++].toFloat()

        while (i < tokens.size) {
            if (isCmd(tokens[i])) {
                cmd = tokens[i++]
            }
            try {
                when (cmd) {
                    "M", "m" -> {
                        var x = nextF()
                        var y = nextF()
                        if (cmd == "m") { x += cx; y += cy }
                        cx = x; cy = y; sx = x; sy = y
                        path.moveTo(toPxX(cx, renderScale), toPxY(cy, renderScale))
                        hasLastCtrl = false
                        cmd = if (cmd == "M") "L" else "l"
                    }
                    "L", "l" -> {
                        var x = nextF()
                        var y = nextF()
                        if (cmd == "l") { x += cx; y += cy }
                        cx = x; cy = y
                        path.lineTo(toPxX(cx, renderScale), toPxY(cy, renderScale))
                        hasLastCtrl = false
                    }
                    "H", "h" -> {
                        val x = nextF()
                        cx = if (cmd == "h") cx + x else x
                        path.lineTo(toPxX(cx, renderScale), toPxY(cy, renderScale))
                        hasLastCtrl = false
                    }
                    "V", "v" -> {
                        val y = nextF()
                        cy = if (cmd == "v") cy + y else y
                        path.lineTo(toPxX(cx, renderScale), toPxY(cy, renderScale))
                        hasLastCtrl = false
                    }
                    "C", "c" -> {
                        var x1 = nextF(); var y1 = nextF()
                        var x2 = nextF(); var y2 = nextF()
                        var x = nextF(); var y = nextF()
                        if (cmd == "c") { x1 += cx; y1 += cy; x2 += cx; y2 += cy; x += cx; y += cy }
                        path.cubicTo(
                            toPxX(x1, renderScale), toPxY(y1, renderScale),
                            toPxX(x2, renderScale), toPxY(y2, renderScale),
                            toPxX(x, renderScale), toPxY(y, renderScale),
                        )
                        lastCtrlX = x2; lastCtrlY = y2; hasLastCtrl = true
                        cx = x; cy = y
                    }
                    "S", "s" -> {
                        var x2 = nextF(); var y2 = nextF()
                        var x = nextF(); var y = nextF()
                        if (cmd == "s") { x2 += cx; y2 += cy; x += cx; y += cy }
                        val x1 = if (hasLastCtrl) 2 * cx - lastCtrlX else cx
                        val y1 = if (hasLastCtrl) 2 * cy - lastCtrlY else cy
                        path.cubicTo(
                            toPxX(x1, renderScale), toPxY(y1, renderScale),
                            toPxX(x2, renderScale), toPxY(y2, renderScale),
                            toPxX(x, renderScale), toPxY(y, renderScale),
                        )
                        lastCtrlX = x2; lastCtrlY = y2; hasLastCtrl = true
                        cx = x; cy = y
                    }
                    "Q", "q" -> {
                        var x1 = nextF(); var y1 = nextF()
                        var x = nextF(); var y = nextF()
                        if (cmd == "q") { x1 += cx; y1 += cy; x += cx; y += cy }
                        path.quadTo(
                            toPxX(x1, renderScale), toPxY(y1, renderScale),
                            toPxX(x, renderScale), toPxY(y, renderScale),
                        )
                        lastCtrlX = x1; lastCtrlY = y1; hasLastCtrl = true
                        cx = x; cy = y
                    }
                    "T", "t" -> {
                        var x = nextF(); var y = nextF()
                        if (cmd == "t") { x += cx; y += cy }
                        val x1 = if (hasLastCtrl) 2 * cx - lastCtrlX else cx
                        val y1 = if (hasLastCtrl) 2 * cy - lastCtrlY else cy
                        path.quadTo(
                            toPxX(x1, renderScale), toPxY(y1, renderScale),
                            toPxX(x, renderScale), toPxY(y, renderScale),
                        )
                        lastCtrlX = x1; lastCtrlY = y1; hasLastCtrl = true
                        cx = x; cy = y
                    }
                    "A", "a" -> {
                        nextF(); nextF(); nextF(); nextF(); nextF()
                        var x = nextF(); var y = nextF()
                        if (cmd == "a") { x += cx; y += cy }
                        cx = x; cy = y
                        path.lineTo(toPxX(cx, renderScale), toPxY(cy, renderScale))
                        hasLastCtrl = false
                    }
                    "Z", "z" -> {
                        path.close()
                        cx = sx; cy = sy
                        hasLastCtrl = false
                    }
                    else -> break
                }
            } catch (_: Exception) {
                break
            }
        }
        return path
    }
}
