package bg.smartsketcher.kids.drawing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import bg.smartsketcher.kids.ble.SketcherProtocol
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class TracingBorder(
    val id: String,
    val emoji: String,
    val labelBg: String,
    val labelEn: String,
) {
    NONE("none", "⬜", "Без рамка", "None"),
    CROWN("crown", "👑", "Корона", "Crown"),
    STARS("stars", "⭐", "Звезди", "Stars"),
    HEARTS("hearts", "💖", "Сърца", "Hearts"),
    FLOWERS("flowers", "🌸", "Цветя", "Flowers"),
}

enum class LetterTraceStyle(
    val id: String,
    val labelBg: String,
    val labelEn: String,
) {
    DOTTED("dotted", "Пунктир", "Dotted"),
    SOLID("solid", "Контур", "Outline"),
}

data class LetterStepSpec(
    val stepNumber: Int,
    val visibleCharCount: Int,
    val highlightCharIndex: Int,
    val includeBorder: Boolean,
    val highlightBorder: Boolean,
    val instructionBg: String,
    val instructionEn: String,
)

/**
 * Pure-Kotlin letter-tracing step planner and Bulgarian/English alphabet catalog
 * (100% JVM unit-testable without Android Canvas).
 */
object LetterTracingSpec {
    val CYRILLIC_ALPHABET: List<String> = listOf(
        "А", "Б", "В", "Г", "Д", "Е", "Ж", "З", "И", "Й",
        "К", "Л", "М", "Н", "О", "П", "Р", "С", "Т", "У",
        "Ф", "Х", "Ц", "Ч", "Ш", "Щ", "Ъ", "Ь", "Ю", "Я",
    )

    val LATIN_ALPHABET: List<String> = ('A'..'Z').map { it.toString() }

    val DIGITS: List<String> = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")

    val PRESET_WORDS_BG: List<String> = listOf("МАМА", "ТАТИ", "ОБИЧАМ", "СЛЪНЦЕ", "ЗВЕЗДА")
    val PRESET_WORDS_EN: List<String> = listOf("MOM", "DAD", "LOVE", "STAR", "SUN")

    /**
     * Normalizes user input into an uppercase printable tracing string (max [maxChars] chars),
     * keeping Bulgarian Cyrillic, Latin letters, digits, hyphens, and single spaces.
     */
    fun sanitizeText(raw: String, maxChars: Int = 10): String {
        val sb = StringBuilder()
        var lastWasSpace = true
        for (ch in raw.trim().uppercase(Locale("bg", "BG"))) {
            val allowed = ch.isLetterOrDigit() || ch == '-' || ch == ' '
            if (!allowed) continue
            if (ch == ' ') {
                if (!lastWasSpace && sb.length < maxChars) {
                    sb.append(' ')
                    lastWasSpace = true
                }
            } else {
                if (sb.length < maxChars) {
                    sb.append(ch)
                    lastWasSpace = false
                }
            }
        }
        return sb.toString().trim()
    }

    /**
     * Builds progressive one-character-per-step tracing plan plus optional decorative border step.
     */
    fun buildStepPlan(rawText: String, border: TracingBorder): List<LetterStepSpec> {
        val text = sanitizeText(rawText)
        if (text.isEmpty()) return emptyList()

        val steps = ArrayList<LetterStepSpec>()
        val nonSpaceIndices = text.indices.filter { !text[it].isWhitespace() }
        val totalChars = nonSpaceIndices.size

        for ((ordinal, charIdx) in nonSpaceIndices.withIndex()) {
            val ch = text[charIdx]
            val kindBg = if (ch.isDigit()) "цифрата" else "буквата"
            val kindEn = if (ch.isDigit()) "number" else "letter"
            val stepNum = steps.size + 1
            val instrBg = if (totalChars == 1) {
                "Повтори $kindBg „$ch“ по пунктира!"
            } else {
                "Напиши $kindBg „$ch“ (${ordinal + 1}/$totalChars)!"
            }
            val instrEn = if (totalChars == 1) {
                "Trace the $kindEn '$ch' carefully!"
            } else {
                "Trace the $kindEn '$ch' (${ordinal + 1}/$totalChars)!"
            }
            steps.add(
                LetterStepSpec(
                    stepNumber = stepNum,
                    visibleCharCount = charIdx + 1,
                    highlightCharIndex = charIdx,
                    includeBorder = false,
                    highlightBorder = false,
                    instructionBg = instrBg,
                    instructionEn = instrEn,
                )
            )
        }

        if (border != TracingBorder.NONE) {
            steps.add(
                LetterStepSpec(
                    stepNumber = steps.size + 1,
                    visibleCharCount = text.length,
                    highlightCharIndex = -1,
                    includeBorder = true,
                    highlightBorder = true,
                    instructionBg = "Украси с ${border.labelBg.lowercase(Locale("bg", "BG"))} ${border.emoji}!",
                    instructionEn = "Decorate with ${border.labelEn.lowercase(Locale.US)} ${border.emoji}!",
                )
            )
        }

        return steps
    }
}

/**
 * Pure-Android-Canvas 4x supersampled renderer for "Write My Name" and АБВ / ABC / 123 tracing sheets.
 * Produces aligned 160x128 two-tone steps (black prior letters + red active letter + preschool lines)
 * plus a vibrant rainbow full-color guide for decorating & coloring!
 */
object LetterTracingRenderer {
    private const val SCALE = 4f
    private const val PRIOR_COLOR = Color.BLACK
    private val NEW_COLOR = Color.rgb(225, 20, 20)
    private val GUIDE_LINE_COLOR = Color.rgb(198, 202, 214)

    fun createTracingActivity(
        rawText: String,
        border: TracingBorder = TracingBorder.STARS,
        style: LetterTraceStyle = LetterTraceStyle.DOTTED,
    ): DrawingActivity? {
        val text = LetterTracingSpec.sanitizeText(rawText)
        val plan = LetterTracingSpec.buildStepPlan(text, border)
        if (text.isEmpty() || plan.isEmpty()) return null

        val hiW = (SketcherProtocol.WIDTH * SCALE).toInt()
        val hiH = (SketcherProtocol.HEIGHT * SCALE).toInt()
        val layout = computeTextLayout(text, border, hiW.toFloat(), hiH.toFloat())

        val steps = ArrayList<RenderedStep>(plan.size)
        for (spec in plan) {
            val hiBmp = Bitmap.createBitmap(hiW, hiH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(hiBmp)
            canvas.drawColor(Color.WHITE)

            drawPreschoolGuidelines(canvas, layout)

            for (i in 0 until spec.visibleCharCount) {
                if (text[i].isWhitespace()) continue
                val isHighlighted = i == spec.highlightCharIndex
                val strokeColor = if (isHighlighted) NEW_COLOR else PRIOR_COLOR
                drawGlyph(canvas, text, i, layout, strokeColor, style, drawStartDot = isHighlighted)
            }

            if (spec.includeBorder) {
                val borderColor = if (spec.highlightBorder) NEW_COLOR else PRIOR_COLOR
                drawBorderDecoration(canvas, border, borderColor, hiW.toFloat(), hiH.toFloat(), filledColorMode = false)
            }

            val bmp = Bitmap.createScaledBitmap(hiBmp, SketcherProtocol.WIDTH, SketcherProtocol.HEIGHT, true)
            hiBmp.recycle()
            steps.add(
                RenderedStep(
                    stepNumber = spec.stepNumber,
                    instructionBg = spec.instructionBg,
                    instructionEn = spec.instructionEn,
                    bitmap = bmp,
                )
            )
        }

        val colorGuide = renderColorGuide(text, border, layout, hiW, hiH)

        return DrawingActivity(
            id = "letters_${text.lowercase(Locale.US).replace(" ", "_")}_${border.id}",
            titleBg = "🔤 $text",
            titleEn = "🔤 $text",
            steps = steps,
            source = "letters",
            colorGuideBitmap = colorGuide,
        )
    }

    private data class TextLayout(
        val textPaint: Paint,
        val startX: Float,
        val baselineY: Float,
        val topLineY: Float,
        val midLineY: Float,
        val leftRuleX: Float,
        val rightRuleX: Float,
    )

    private fun computeTextLayout(text: String, border: TracingBorder, hiW: Float, hiH: Float): TextLayout {
        val typeface = runCatching {
            Typeface.create("sans-serif-rounded", Typeface.BOLD)
        }.getOrElse { Typeface.DEFAULT_BOLD }

        val targetBaseSize = when {
            text.length == 1 -> 74f
            text.length == 2 -> 60f
            text.length <= 4 -> 46f
            text.length <= 6 -> 36f
            else -> 28f
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            textSize = targetBaseSize * SCALE
            letterSpacing = 0.08f
        }

        val horizPad = if (border != TracingBorder.NONE) 22f * SCALE else 12f * SCALE
        val maxTextW = hiW - horizPad * 2f
        val measured = paint.measureText(text).coerceAtLeast(1f)
        if (measured > maxTextW) {
            paint.textSize = (paint.textSize * (maxTextW / measured)).coerceAtLeast(16f * SCALE)
        }

        val finalW = paint.measureText(text)
        val startX = (hiW - finalW) / 2f

        val capBounds = android.graphics.Rect()
        paint.getTextBounds("Н", 0, 1, capBounds)
        val capHeight = capBounds.height().toFloat().coerceAtLeast(paint.textSize * 0.68f)

        // Shift baseline slightly down if a crown sits above the name
        val centerOffsetY = when (border) {
            TracingBorder.CROWN -> 12f * SCALE
            TracingBorder.NONE -> 0f
            else -> 3f * SCALE
        }
        val baselineY = (hiH / 2f) + (capHeight / 2f) + centerOffsetY
        val topLineY = baselineY - capHeight
        val midLineY = baselineY - capHeight * 0.5f

        return TextLayout(
            textPaint = paint,
            startX = startX,
            baselineY = baselineY,
            topLineY = topLineY,
            midLineY = midLineY,
            leftRuleX = 14f * SCALE,
            rightRuleX = hiW - 14f * SCALE,
        )
    }

    private fun drawPreschoolGuidelines(canvas: Canvas, layout: TextLayout) {
        val solidGuide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = GUIDE_LINE_COLOR
            style = Paint.Style.STROKE
            strokeWidth = 1.1f * SCALE
        }
        val dashedGuide = Paint(solidGuide).apply {
            pathEffect = DashPathEffect(floatArrayOf(8f * SCALE, 6f * SCALE), 0f)
        }
        canvas.drawLine(layout.leftRuleX, layout.topLineY, layout.rightRuleX, layout.topLineY, solidGuide)
        canvas.drawLine(layout.leftRuleX, layout.midLineY, layout.rightRuleX, layout.midLineY, dashedGuide)
        canvas.drawLine(layout.leftRuleX, layout.baselineY, layout.rightRuleX, layout.baselineY, solidGuide)
    }

    private fun drawGlyph(
        canvas: Canvas,
        fullText: String,
        charIdx: Int,
        layout: TextLayout,
        color: Int,
        style: LetterTraceStyle,
        drawStartDot: Boolean,
    ) {
        val prefixW = if (charIdx == 0) 0f else layout.textPaint.measureText(fullText, 0, charIdx)
        val charX = layout.startX + prefixW
        val glyphPath = Path()
        layout.textPaint.getTextPath(fullText, charIdx, charIdx + 1, charX, layout.baselineY, glyphPath)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.style = Paint.Style.STROKE
            strokeWidth = (if (drawStartDot) 2.2f else 1.8f) * SCALE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            if (style == LetterTraceStyle.DOTTED) {
                pathEffect = DashPathEffect(floatArrayOf(5.2f * SCALE, 3.6f * SCALE), 0f)
            }
        }
        canvas.drawPath(glyphPath, strokePaint)

        // Subtle red starting dot at the top-left of the active letter so kids know where to start
        if (drawStartDot) {
            val bounds = RectF()
            glyphPath.computeBounds(bounds, true)
            if (!bounds.isEmpty) {
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = NEW_COLOR
                    this.style = Paint.Style.FILL
                }
                canvas.drawCircle(bounds.left + 2.5f * SCALE, bounds.top + 2.5f * SCALE, 2.3f * SCALE, dotPaint)
            }
        }
    }

    private fun renderColorGuide(
        text: String,
        border: TracingBorder,
        layout: TextLayout,
        hiW: Int,
        hiH: Int,
    ): Bitmap {
        val hiBmp = Bitmap.createBitmap(hiW, hiH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(hiBmp)
        canvas.drawColor(Color.WHITE)

        val palette = ColorGuideMath.VECTOR_PASTEL_PALETTE
        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF3A3542.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2.0f * SCALE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        var colorIdx = 0
        for (i in text.indices) {
            if (text[i].isWhitespace()) continue
            val prefixW = if (i == 0) 0f else layout.textPaint.measureText(text, 0, i)
            val glyphPath = Path()
            layout.textPaint.getTextPath(text, i, i + 1, layout.startX + prefixW, layout.baselineY, glyphPath)
            fillPaint.color = palette[colorIdx % palette.size]
            canvas.drawPath(glyphPath, fillPaint)
            canvas.drawPath(glyphPath, outlinePaint)
            colorIdx++
        }

        if (border != TracingBorder.NONE) {
            drawBorderDecoration(canvas, border, 0xFF3A3542.toInt(), hiW.toFloat(), hiH.toFloat(), filledColorMode = true)
        }

        val bmp = Bitmap.createScaledBitmap(hiBmp, SketcherProtocol.WIDTH, SketcherProtocol.HEIGHT, true)
        hiBmp.recycle()
        return bmp
    }

    private fun drawBorderDecoration(
        canvas: Canvas,
        border: TracingBorder,
        strokeColor: Int,
        hiW: Float,
        hiH: Float,
        filledColorMode: Boolean,
    ) {
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.STROKE
            strokeWidth = 2.1f * SCALE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = if (filledColorMode) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        } else {
            null
        }

        when (border) {
            TracingBorder.NONE -> Unit
            TracingBorder.CROWN -> {
                val cx = hiW / 2f
                val topY = 8f * SCALE
                val baseY = 30f * SCALE
                val halfW = 24f * SCALE
                val path = Path().apply {
                    moveTo(cx - halfW, baseY)
                    lineTo(cx - halfW - 4f * SCALE, topY + 6f * SCALE)
                    lineTo(cx - halfW * 0.45f, baseY - 9f * SCALE)
                    lineTo(cx, topY)
                    lineTo(cx + halfW * 0.45f, baseY - 9f * SCALE)
                    lineTo(cx + halfW + 4f * SCALE, topY + 6f * SCALE)
                    lineTo(cx + halfW, baseY)
                    close()
                }
                fillPaint?.let {
                    it.color = 0xFFF6C945.toInt()
                    canvas.drawPath(path, it)
                }
                canvas.drawPath(path, strokePaint)
                // Decorative swooping underline beneath the name
                val underY = hiH - 13f * SCALE
                val under = Path().apply {
                    moveTo(24f * SCALE, underY)
                    quadTo(hiW / 2f, underY + 7f * SCALE, hiW - 24f * SCALE, underY)
                }
                canvas.drawPath(under, strokePaint)
            }
            TracingBorder.STARS -> {
                val spots = listOf(
                    Triple(15f, 16f, 8.5f),
                    Triple(145f, 16f, 8.5f),
                    Triple(15f, 112f, 8.5f),
                    Triple(145f, 112f, 8.5f),
                    Triple(80f, 13f, 7.0f),
                    Triple(80f, 115f, 7.0f),
                )
                for ((x, y, r) in spots) {
                    val star = buildStarPath(x * SCALE, y * SCALE, r * SCALE, r * 0.44f * SCALE)
                    fillPaint?.let {
                        it.color = 0xFFF6C945.toInt()
                        canvas.drawPath(star, it)
                    }
                    canvas.drawPath(star, strokePaint)
                }
            }
            TracingBorder.HEARTS -> {
                val spots = listOf(
                    Triple(15f, 17f, 8.5f),
                    Triple(145f, 17f, 8.5f),
                    Triple(15f, 111f, 8.5f),
                    Triple(145f, 111f, 8.5f),
                    Triple(80f, 14f, 7.2f),
                    Triple(80f, 114f, 7.2f),
                )
                for ((x, y, r) in spots) {
                    val heart = buildHeartPath(x * SCALE, y * SCALE, r * SCALE)
                    fillPaint?.let {
                        it.color = 0xFFF48FB1.toInt()
                        canvas.drawPath(heart, it)
                    }
                    canvas.drawPath(heart, strokePaint)
                }
            }
            TracingBorder.FLOWERS -> {
                val spots = listOf(
                    Triple(16f, 17f, 7.5f),
                    Triple(144f, 17f, 7.5f),
                    Triple(16f, 111f, 7.5f),
                    Triple(144f, 111f, 7.5f),
                )
                for ((x, y, r) in spots) {
                    drawFlower(canvas, x * SCALE, y * SCALE, r * SCALE, strokePaint, fillPaint)
                }
            }
        }
    }

    private fun buildStarPath(cx: Float, cy: Float, outerR: Float, innerR: Float): Path {
        val path = Path()
        for (i in 0 until 10) {
            val angle = -PI / 2.0 + i * (PI / 5.0)
            val rad = if (i % 2 == 0) outerR else innerR
            val px = cx + (cos(angle) * rad).toFloat()
            val py = cy + (sin(angle) * rad).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        return path
    }

    private fun buildHeartPath(cx: Float, cy: Float, size: Float): Path {
        val path = Path()
        path.moveTo(cx, cy + size * 0.72f)
        path.cubicTo(
            cx - size * 1.15f, cy + size * 0.05f,
            cx - size * 0.95f, cy - size * 0.95f,
            cx, cy - size * 0.25f,
        )
        path.cubicTo(
            cx + size * 0.95f, cy - size * 0.95f,
            cx + size * 1.15f, cy + size * 0.05f,
            cx, cy + size * 0.72f,
        )
        path.close()
        return path
    }

    private fun drawFlower(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        strokePaint: Paint,
        fillPaint: Paint?,
    ) {
        val petalR = radius * 0.52f
        val orbitR = radius * 0.68f
        for (i in 0 until 5) {
            val a = -PI / 2.0 + i * (2.0 * PI / 5.0)
            val px = cx + (cos(a) * orbitR).toFloat()
            val py = cy + (sin(a) * orbitR).toFloat()
            fillPaint?.let {
                it.color = 0xFFF4A3B4.toInt()
                canvas.drawCircle(px, py, petalR, it)
            }
            canvas.drawCircle(px, py, petalR, strokePaint)
        }
        fillPaint?.let {
            it.color = 0xFFF6C945.toInt()
            canvas.drawCircle(cx, cy, radius * 0.38f, it)
        }
        canvas.drawCircle(cx, cy, radius * 0.38f, strokePaint)
    }
}
